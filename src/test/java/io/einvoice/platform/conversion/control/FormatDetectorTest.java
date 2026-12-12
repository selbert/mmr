package io.einvoice.platform.conversion.control;

import io.einvoice.platform.conversion.entity.ConversionException;
import io.einvoice.platform.conversion.entity.DetectionResult;
import io.einvoice.platform.documents.entity.BusinessDocument;
import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.conversion.entity.ParseResult;
import io.einvoice.platform.conversion.entity.SerializeResult;
import io.einvoice.platform.formats.entity.FormatCodec;
import io.einvoice.platform.formats.entity.FormatDescriptor;
import io.einvoice.platform.formats.entity.FormatId;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Auto-detection must surface structured security/limit rejections
 * (XML_LIMIT_EXCEEDED, XML_DOCTYPE_NOT_ALLOWED) instead of masking them as
 * UNRECOGNIZED_FORMAT, while a codec blowing up with an unstructured error
 * still just counts as "no match". Built-in formats are sniffed in a single
 * pass; the stub codec therefore uses a plugin format id, which is the only
 * kind still consulted through {@code FormatCodec.detect}.
 */
class FormatDetectorTest {

    private static FormatCodec stubCodec(Function<byte[], DetectionResult> detectFn) {
        FormatDescriptor descriptor = new FormatDescriptor(
                new FormatId("PLUGIN_FORMAT"), "stub", "1", "stub", "application/xml",
                List.of(), "xml", Set.of(DocumentType.INVOICE), Set.of());
        return new FormatCodec() {
            @Override
            public FormatDescriptor descriptor() {
                return descriptor;
            }

            @Override
            public DetectionResult detect(byte[] rawContent, String fileNameHint) {
                return detectFn.apply(rawContent);
            }

            @Override
            public ParseResult<? extends BusinessDocument> parse(byte[] rawContent,
                                                                 DocumentType documentType) {
                throw new UnsupportedOperationException();
            }

            @Override
            public SerializeResult serialize(BusinessDocument document) {
                throw new UnsupportedOperationException();
            }
        };
    }

    private static FormatDetector detectorWith(FormatCodec codec) {
        FormatDetector detector = new FormatDetector();
        detector.registry = new FormatRegistry() {
            @Override
            public Collection<FormatCodec> allCodecs() {
                return List.of(codec);
            }
        };
        return detector;
    }

    @Test
    void propagatesXmlLimitRejectionInsteadOfUnrecognizedFormat() {
        FormatDetector detector = detectorWith(stubCodec(raw -> {
            throw new ConversionException(422, "XML_LIMIT_EXCEEDED", "too deep");
        }));
        ConversionException ex = assertThrows(ConversionException.class,
                () -> detector.detectOrThrow("<a/>".getBytes(StandardCharsets.UTF_8), null));
        assertEquals(422, ex.httpStatus());
        assertEquals("XML_LIMIT_EXCEEDED", ex.errorCode());
    }

    @Test
    void propagatesDoctypeRejectionFromDetect() {
        FormatDetector detector = detectorWith(stubCodec(raw -> {
            throw new ConversionException(422, "XML_DOCTYPE_NOT_ALLOWED", "no doctype");
        }));
        ConversionException ex = assertThrows(ConversionException.class,
                () -> detector.detect("<a/>".getBytes(StandardCharsets.UTF_8), null));
        assertEquals("XML_DOCTYPE_NOT_ALLOWED", ex.errorCode());
    }

    @Test
    void unstructuredCodecFailureStillCountsAsNoMatch() {
        FormatDetector detector = detectorWith(stubCodec(raw -> {
            throw new IllegalStateException("codec bug");
        }));
        assertFalse(detector.detect("<a/>".getBytes(StandardCharsets.UTF_8), null).detected());
        ConversionException ex = assertThrows(ConversionException.class,
                () -> detector.detectOrThrow("<a/>".getBytes(StandardCharsets.UTF_8), null));
        assertEquals("UNRECOGNIZED_FORMAT", ex.errorCode());
    }

    // ------------------------------------------------------------------
    // Single-pass sniffing of the built-in formats
    // ------------------------------------------------------------------

    private static FormatDetector sniffingDetector() {
        FormatDetector detector = new FormatDetector();
        detector.registry = new FormatRegistry() {
            @Override
            public Collection<FormatCodec> allCodecs() {
                return List.of();
            }
        };
        return detector;
    }

    private byte[] readSample(String resourcePath) throws IOException {
        try (InputStream is = getClass().getResourceAsStream(resourcePath)) {
            if (is == null) {
                throw new IOException("Missing sample resource: " + resourcePath);
            }
            return is.readAllBytes();
        }
    }

    @Test
    void sniffsEveryBuiltInSampleFormat() throws IOException {
        FormatDetector detector = sniffingDetector();
        assertEquals(FormatId.UBL_21,
                detector.detectOrThrow(readSample("/samples/sample-ubl-21.xml"), null).formatId());
        assertEquals(FormatId.UBL_21,
                detector.detectOrThrow(readSample("/samples/sample-ubl-credit-note.xml"), null).formatId());
        DetectionResult order = detector.detectOrThrow(readSample("/samples/sample-ubl-order.xml"), null);
        assertEquals(FormatId.UBL_ORDER, order.formatId());
        assertEquals(DocumentType.ORDER, order.documentType());
        assertEquals(FormatId.ZUGFERD_CII,
                detector.detectOrThrow(readSample("/samples/sample-zugferd-cii.xml"), null).formatId());
        assertEquals(FormatId.YELLOWBILL_2,
                detector.detectOrThrow(readSample("/samples/sample-yellowbill-2.xml"), null).formatId());
        assertEquals(FormatId.YELLOWBILL_3,
                detector.detectOrThrow(readSample("/samples/sample-yellowbill-3.xml"), null).formatId());
        assertEquals(FormatId.SAP_IDOC_INVOIC,
                detector.detectOrThrow(readSample("/samples/sample-sap-idoc.xml"), null).formatId());
        assertEquals(FormatId.UNEDIFACT_INVOIC,
                detector.detectOrThrow(readSample("/samples/sample-unedifact-invoic.edi"), null).formatId());
        assertEquals(FormatId.SWISS_QR_BILL,
                detector.detectOrThrow(readSample("/samples/sample-swiss-qr-bill.txt"), null).formatId());
    }

    @Test
    void yellowbillDeclaredVersionVetoesOtherMajorVersion() {
        FormatDetector detector = sniffingDetector();
        String billV3 = "<Envelope type=\"ybInvoice\"><Header><Version>3.0.1</Version></Header>"
                + "<Body><Bill/></Body></Envelope>";
        assertFalse(detector.detect(billV3.getBytes(StandardCharsets.UTF_8), null).detected());
        String invoiceV2 = "<Envelope type=\"ybInvoice\"><Header><Version>2.0.5</Version></Header>"
                + "<Body><Invoice><Header><SenderParty/></Header></Invoice></Body></Envelope>";
        assertFalse(detector.detect(invoiceV2.getBytes(StandardCharsets.UTF_8), null).detected());
    }

    @Test
    void ambiguousYellowbillEnvelopeIsNotSilentlyPicked() {
        FormatDetector detector = sniffingDetector();
        String both = "<Envelope type=\"ybInvoice\"><Header><Version>3.0.1</Version></Header>"
                + "<Body><Bill/><Invoice><Header><SenderParty/></Header></Invoice></Body></Envelope>";
        // Version 3 vetoes Yellowbill 2, leaving an unambiguous match.
        assertEquals(FormatId.YELLOWBILL_3,
                detector.detectOrThrow(both.getBytes(StandardCharsets.UTF_8), null).formatId());

        String noVersion = "<Envelope><Body><Bill/>"
                + "<Invoice><Header><SenderParty/></Header></Invoice></Body></Envelope>";
        FormatDetector.DetectionOutcome outcome =
                detector.detect(noVersion.getBytes(StandardCharsets.UTF_8), null);
        assertTrue(outcome.ambiguous());
        assertFalse(outcome.detected());
        ConversionException ex = assertThrows(ConversionException.class,
                () -> detector.detectOrThrow(noVersion.getBytes(StandardCharsets.UTF_8), null));
        assertEquals("AMBIGUOUS_FORMAT", ex.errorCode());
    }

    @Test
    void edifactSubstringInFreeTextDoesNotMatch() {
        FormatDetector detector = sniffingDetector();
        String fake = "UNB+UNOC:3+sender+receiver+261125:1030+1'FTX+AAI+++see INVOIC:D:96A:UN docs'";
        assertFalse(detector.detect(fake.getBytes(StandardCharsets.UTF_8), null).detected());
        String real = "UNB+UNOC:3+sender+receiver+261125:1030+1'UNH+1+INVOIC:D:96A:UN'BGM+380+X+9'";
        DetectionResult result = detector.detectOrThrow(real.getBytes(StandardCharsets.UTF_8), null);
        assertEquals(FormatId.UNEDIFACT_INVOIC, result.formatId());
        assertEquals("D:96A:UN", result.detectedVersion());
    }

    @Test
    void fileNameHintIsWeakSignalOnly() throws IOException {
        FormatDetector detector = sniffingDetector();
        // Hint alone never creates a candidate.
        assertFalse(detector.detect("hello".getBytes(StandardCharsets.UTF_8),
                "invoice.edi").detected());
        // Hint nudges an existing candidate.
        byte[] edi = readSample("/samples/sample-unedifact-invoic.edi");
        double plain = detector.detect(edi, null).bestMatch().confidence();
        double hinted = detector.detect(edi, "invoice.edi").bestMatch().confidence();
        assertTrue(hinted > plain, "expected hint boost, plain=" + plain + " hinted=" + hinted);
    }

    @Test
    void malformedXmlIsUnrecognizedNotAnError() {
        FormatDetector detector = sniffingDetector();
        assertFalse(detector.detect("<Invoice><unclosed>".getBytes(StandardCharsets.UTF_8),
                null).detected());
        ConversionException ex = assertThrows(ConversionException.class,
                () -> detector.detectOrThrow("not a document".getBytes(StandardCharsets.UTF_8), null));
        assertEquals("UNRECOGNIZED_FORMAT", ex.errorCode());
    }

    @Test
    void sniffingPropagatesDoctypeAndLimitRejections() {
        FormatDetector detector = sniffingDetector();
        String xxe = "<?xml version=\"1.0\"?><!DOCTYPE Invoice [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>"
                + "<Invoice>&xxe;</Invoice>";
        ConversionException doctype = assertThrows(ConversionException.class,
                () -> detector.detect(xxe.getBytes(StandardCharsets.UTF_8), null));
        assertEquals("XML_DOCTYPE_NOT_ALLOWED", doctype.errorCode());

        String deep = "<a>".repeat(150) + "</a>".repeat(150);
        ConversionException limit = assertThrows(ConversionException.class,
                () -> detector.detect(deep.getBytes(StandardCharsets.UTF_8), null));
        assertEquals("XML_LIMIT_EXCEEDED", limit.errorCode());
    }
}
