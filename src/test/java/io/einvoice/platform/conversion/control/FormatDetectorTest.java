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

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Auto-detection must surface structured security/limit rejections
 * (XML_LIMIT_EXCEEDED, XML_DOCTYPE_NOT_ALLOWED) instead of masking them as
 * UNRECOGNIZED_FORMAT, while a codec blowing up with an unstructured error
 * still just counts as "no match". Plain unit test with stub codecs.
 */
class FormatDetectorTest {

    private static FormatCodec stubCodec(Function<byte[], DetectionResult> detectFn) {
        FormatDescriptor descriptor = new FormatDescriptor(
                FormatId.UBL_21, "stub", "1", "stub", "application/xml",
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
}
