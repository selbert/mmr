package io.einvoice.platform.conversion.control;

import io.einvoice.platform.conversion.entity.ConversionException;
import io.einvoice.platform.conversion.entity.DetectionResult;
import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.formats.control.XmlLimits;
import io.einvoice.platform.formats.entity.FormatCodec;
import io.einvoice.platform.formats.entity.FormatId;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.xml.XMLConstants;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Identifies an incoming file's format and document type by sniffing the
 * payload <em>once</em> instead of letting every codec parse it.
 *
 * <p>Previously each of the six XML codecs ran a StAX pre-scan plus a full
 * DOM parse just to check the root element (~13 full parses of a 10 MiB
 * payload per request), the text codecs decoded and split the whole
 * payload, and the winner was picked with no ambiguity margin. Now:
 *
 * <ul>
 *   <li>XML payloads get a single streaming StAX pass that enforces the
 *       same structural {@link XmlLimits} and DOCTYPE rejection as parsing
 *       (so {@code XML_LIMIT_EXCEEDED} / {@code XML_DOCTYPE_NOT_ALLOWED}
 *       still surface from auto-detection, never masked as
 *       {@code UNRECOGNIZED_FORMAT}) while collecting only the markers
 *       detection needs: root element/namespace, a few child paths and
 *       short text values (versions, SAP control record). No DOM is built.</li>
 *   <li>Text payloads (Swiss QR-bill, UN/EDIFACT) are sniffed from a
 *       bounded prefix. EDIFACT requires a real {@code UNH} segment naming
 *       the message type, not an {@code INVOIC:} substring anywhere.</li>
 *   <li>A declared Yellowbill version vetoes the other major version's
 *       codec instead of merely lowering confidence.</li>
 *   <li>If the two best candidates are within {@value #TIE_MARGIN}
 *       confidence of each other the payload is ambiguous:
 *       {@link DetectionOutcome#detected()} is false and
 *       {@link #detectOrThrow} fails with {@code AMBIGUOUS_FORMAT} rather
 *       than silently picking registration order.</li>
 *   <li>The file name hint is a weak signal only: it can nudge an existing
 *       candidate by {@value #FILE_NAME_BOOST}, never create one.</li>
 *   <li>Plugin codecs whose format id is not one of the built-in formats
 *       are still consulted through {@link FormatCodec#detect}, but only
 *       when sniffing found no accepted candidate, so the common path
 *       stays single-pass.</li>
 * </ul>
 */
@ApplicationScoped
public class FormatDetector {

    private static final double MIN_ACCEPTANCE_CONFIDENCE = 0.50;
    private static final double TIE_MARGIN = 0.02;
    private static final double FILE_NAME_BOOST = 0.01;
    private static final int TEXT_SNIFF_BYTES = 64 * 1024;
    private static final int MAX_CAPTURED_TEXT = 256;

    private static final String NS_UBL_INVOICE = "urn:oasis:names:specification:ubl:schema:xsd:Invoice-2";
    private static final String NS_UBL_CREDIT_NOTE = "urn:oasis:names:specification:ubl:schema:xsd:CreditNote-2";
    private static final String NS_UBL_ORDER = "urn:oasis:names:specification:ubl:schema:xsd:Order-2";
    private static final String NS_CII = "urn:un:uncefact:uncefact:data:standard:CrossIndustryInvoice:100";

    private static final Set<FormatId> BUILT_IN_FORMATS = Set.of(
            FormatId.YELLOWBILL_2, FormatId.YELLOWBILL_3, FormatId.UBL_21, FormatId.UBL_ORDER,
            FormatId.ZUGFERD_CII, FormatId.SAP_IDOC_INVOIC, FormatId.UNEDIFACT_INVOIC,
            FormatId.SWISS_QR_BILL);

    @Inject
    FormatRegistry registry;

    public record DetectionOutcome(
            DetectionResult bestMatch,
            List<DetectionResult> candidates
    ) {
        /** Two different formats scored too closely to pick one safely. */
        public boolean ambiguous() {
            return candidates.size() >= 2
                    && candidates.get(0).confidence() >= MIN_ACCEPTANCE_CONFIDENCE
                    && !candidates.get(0).formatId().equals(candidates.get(1).formatId())
                    && candidates.get(0).confidence() - candidates.get(1).confidence() <= TIE_MARGIN;
        }

        public boolean detected() {
            return bestMatch != null && bestMatch.confidence() >= MIN_ACCEPTANCE_CONFIDENCE
                    && !ambiguous();
        }
    }

    public DetectionOutcome detect(byte[] rawContent, String fileNameHint) {
        if (rawContent == null || rawContent.length == 0) {
            throw new ConversionException(400, "EMPTY_PAYLOAD", "Input document payload is empty");
        }
        List<DetectionResult> matches = new ArrayList<>(sniff(rawContent));

        boolean sniffAccepted = matches.stream()
                .anyMatch(m -> m.confidence() >= MIN_ACCEPTANCE_CONFIDENCE);
        if (!sniffAccepted && registry != null) {
            // Unknown/plugin formats keep their own detect(); built-in
            // codecs are not re-asked, sniffing already covered them.
            for (FormatCodec codec : registry.allCodecs()) {
                if (BUILT_IN_FORMATS.contains(codec.descriptor().id())) {
                    continue;
                }
                DetectionResult result = safeDetect(codec, rawContent, fileNameHint);
                if (result.matched()) {
                    matches.add(result);
                }
            }
        }

        matches = applyFileNameBoost(matches, fileNameHint).stream()
                .sorted()
                .toList();
        DetectionResult best = matches.isEmpty() ? null : matches.getFirst();
        return new DetectionOutcome(best, matches);
    }

    public DetectionResult detectOrThrow(byte[] rawContent, String fileNameHint) {
        DetectionOutcome outcome = detect(rawContent, fileNameHint);
        if (outcome.ambiguous()) {
            throw new ConversionException(422, "AMBIGUOUS_FORMAT",
                    "Payload matches multiple formats with similar confidence ("
                            + outcome.candidates().get(0).formatId() + " "
                            + outcome.candidates().get(0).confidence() + ", "
                            + outcome.candidates().get(1).formatId() + " "
                            + outcome.candidates().get(1).confidence()
                            + "). Provide an explicit sourceFormat.");
        }
        if (!outcome.detected()) {
            throw new ConversionException(422, "UNRECOGNIZED_FORMAT",
                    "Could not automatically recognize document format. Provide an explicit sourceFormat or check the input file.");
        }
        return outcome.bestMatch();
    }

    private DetectionResult safeDetect(FormatCodec codec, byte[] rawContent, String fileNameHint) {
        try {
            DetectionResult result = codec.detect(rawContent, fileNameHint);
            return result != null ? result : DetectionResult.noMatch(codec.descriptor().id());
        } catch (ConversionException e) {
            // Structured rejections (XML limits, DOCTYPE/XXE) must surface
            // with their own status/code, not as UNRECOGNIZED_FORMAT.
            throw e;
        } catch (Exception e) {
            return DetectionResult.noMatch(codec.descriptor().id());
        }
    }

    // ------------------------------------------------------------------
    // File name hint: weak signal, boosts an existing candidate only.
    // ------------------------------------------------------------------

    private List<DetectionResult> applyFileNameBoost(List<DetectionResult> matches, String fileNameHint) {
        FormatId hinted = hintedFormat(fileNameHint);
        if (hinted == null) {
            return matches;
        }
        return matches.stream()
                .map(m -> m.formatId().equals(hinted)
                        ? new DetectionResult(m.formatId(), m.documentType(),
                                Math.min(0.99, m.confidence() + FILE_NAME_BOOST),
                                m.detectedVersion(),
                                m.reason() + " (file name hint agrees)")
                        : m)
                .toList();
    }

    private static FormatId hintedFormat(String fileNameHint) {
        if (fileNameHint == null || fileNameHint.isBlank()) {
            return null;
        }
        String name = fileNameHint.toLowerCase(Locale.ROOT);
        if (name.contains("yellowbill") || name.contains("yb3") || name.contains("yb-3")) {
            return FormatId.YELLOWBILL_3;
        }
        if (name.contains("yb2") || name.contains("yb-2")) {
            return FormatId.YELLOWBILL_2;
        }
        if (name.contains("zugferd") || name.contains("factur") || name.contains("cii")) {
            return FormatId.ZUGFERD_CII;
        }
        if (name.contains("idoc") || name.contains("sap")) {
            return FormatId.SAP_IDOC_INVOIC;
        }
        if (name.endsWith(".edi") || name.contains("edifact") || name.contains("invoic")) {
            return FormatId.UNEDIFACT_INVOIC;
        }
        if (name.contains("qr") || name.contains("spc")) {
            return FormatId.SWISS_QR_BILL;
        }
        if (name.contains("order")) {
            return FormatId.UBL_ORDER;
        }
        if (name.contains("ubl") || name.contains("peppol")) {
            return FormatId.UBL_21;
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Single-pass sniffing
    // ------------------------------------------------------------------

    private List<DetectionResult> sniff(byte[] rawContent) {
        return looksLikeXml(rawContent) ? sniffXml(rawContent) : sniffText(rawContent);
    }

    private static boolean looksLikeXml(byte[] content) {
        int i = 0;
        if (content.length >= 3
                && (content[0] & 0xFF) == 0xEF
                && (content[1] & 0xFF) == 0xBB
                && (content[2] & 0xFF) == 0xBF) {
            i = 3;
        }
        while (i < content.length && Character.isWhitespace(content[i])) {
            i++;
        }
        return i < content.length && content[i] == '<';
    }

    /** Markers collected during the single XML pass. */
    private static final class XmlMarkers {
        String rootLocal;
        String rootNamespace;
        String rootTypeAttr;
        final Set<String> rootChildren = new HashSet<>();
        boolean envelopeBill;
        boolean envelopeInvoice;
        boolean invoiceSenderParty;
        boolean idocPresent;
        String yellowbillVersion;
        String ublVersion;
        String guideline;
        String sapMessageType;
        String sapIdocType;
    }

    private List<DetectionResult> sniffXml(byte[] rawContent) {
        XmlMarkers markers = new XmlMarkers();
        XmlLimits limits = XmlLimits.fromConfig();
        XMLInputFactory factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, true);
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, false);
        factory.setProperty(XMLInputFactory.IS_COALESCING, false);
        try {
            factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        } catch (IllegalArgumentException ignored) {
            // Some JAXP implementations do not support these properties
        }

        XMLStreamReader reader = null;
        try {
            reader = factory.createXMLStreamReader(new ByteArrayInputStream(rawContent));
            Deque<String> path = new ArrayDeque<>();
            int depth = 0;
            long elements = 0;
            long textRun = 0;
            String capturePath = null;
            StringBuilder captured = null;

            while (reader.hasNext()) {
                int event = reader.next();
                switch (event) {
                    case XMLStreamConstants.START_ELEMENT -> {
                        depth++;
                        elements++;
                        textRun = 0;
                        if (depth > limits.maxDepth()) {
                            throw limitExceeded("element depth", limits.maxDepth(), "app.xml.max-depth");
                        }
                        if (elements > limits.maxElements()) {
                            throw limitExceeded("element count", limits.maxElements(), "app.xml.max-elements");
                        }
                        for (int i = 0; i < reader.getAttributeCount(); i++) {
                            String value = reader.getAttributeValue(i);
                            if (value != null && value.length() > limits.maxTextLength()) {
                                throw limitExceeded("attribute value length",
                                        limits.maxTextLength(), "app.xml.max-text-length");
                            }
                        }
                        String local = reader.getLocalName();
                        if (depth == 1) {
                            markers.rootLocal = local;
                            markers.rootNamespace = reader.getNamespaceURI();
                            markers.rootTypeAttr = reader.getAttributeValue(null, "type");
                            markers.idocPresent = "IDOC".equals(local);
                        } else if (depth == 2) {
                            markers.rootChildren.add(local);
                            if ("IDOC".equals(local)) {
                                markers.idocPresent = true;
                            }
                        }
                        path.addLast(local);
                        String joined = String.join("/", path);
                        switch (joined) {
                            case "Envelope/Body/Bill" -> markers.envelopeBill = true;
                            case "Envelope/Body/Invoice" -> markers.envelopeInvoice = true;
                            case "Envelope/Body/Invoice/Header/SenderParty" ->
                                    markers.invoiceSenderParty = true;
                            default -> {
                                // Only the marker paths above matter.
                            }
                        }
                        if (isCapturePath(joined, path)) {
                            capturePath = joined;
                            captured = new StringBuilder();
                        }
                    }
                    case XMLStreamConstants.END_ELEMENT -> {
                        textRun = 0;
                        String joined = String.join("/", path);
                        if (capturePath != null && capturePath.equals(joined)) {
                            assignCaptured(markers, joined, captured.toString().trim());
                            capturePath = null;
                            captured = null;
                        }
                        path.pollLast();
                        depth--;
                    }
                    case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA,
                            XMLStreamConstants.SPACE -> {
                        textRun += reader.getTextLength();
                        if (textRun > limits.maxTextLength()) {
                            throw limitExceeded("text node length",
                                    limits.maxTextLength(), "app.xml.max-text-length");
                        }
                        if (captured != null && captured.length() < MAX_CAPTURED_TEXT) {
                            captured.append(reader.getText());
                        }
                    }
                    case XMLStreamConstants.DTD, XMLStreamConstants.ENTITY_REFERENCE ->
                            throw new ConversionException(422, "XML_DOCTYPE_NOT_ALLOWED",
                                    "DOCTYPE declarations are not allowed in XML payloads");
                    default -> {
                        // Start/end document, comments, PIs: nothing to bound.
                    }
                }
            }
        } catch (ConversionException e) {
            throw e;
        } catch (XMLStreamException e) {
            // Malformed XML is simply unrecognized, as before; structured
            // limit/DOCTYPE rejections above already propagated.
            return List.of();
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (XMLStreamException ignored) {
                    // Nothing to release beyond the in-memory stream
                }
            }
        }
        return xmlCandidates(markers);
    }

    private static boolean isCapturePath(String joined, Deque<String> path) {
        return switch (joined) {
            case "Envelope/Header/Version",
                    "CrossIndustryInvoice/ExchangedDocumentContext/GuidelineSpecifiedDocumentContextParameter/ID" -> true;
            default -> {
                // UBLVersionID as a direct child of the root, and the SAP
                // control record fields under IDOC/EDI_DC40 at any root.
                if (path.size() == 2 && "UBLVersionID".equals(path.peekLast())) {
                    yield true;
                }
                List<String> parts = List.copyOf(path);
                int n = parts.size();
                yield n >= 3
                        && "EDI_DC40".equals(parts.get(n - 2))
                        && ("MESTYP".equals(parts.get(n - 1)) || "IDOCTYP".equals(parts.get(n - 1)));
            }
        };
    }

    private static void assignCaptured(XmlMarkers markers, String joined, String text) {
        if (text.isEmpty()) {
            return;
        }
        if (joined.equals("Envelope/Header/Version")) {
            markers.yellowbillVersion = text;
        } else if (joined.endsWith("GuidelineSpecifiedDocumentContextParameter/ID")) {
            markers.guideline = text;
        } else if (joined.endsWith("/UBLVersionID")) {
            markers.ublVersion = text;
        } else if (joined.endsWith("/MESTYP")) {
            markers.sapMessageType = text;
        } else if (joined.endsWith("/IDOCTYP")) {
            markers.sapIdocType = text;
        }
    }

    private List<DetectionResult> xmlCandidates(XmlMarkers m) {
        List<DetectionResult> candidates = new ArrayList<>();
        String root = m.rootLocal == null ? "" : m.rootLocal;
        String ns = m.rootNamespace;

        if (NS_UBL_INVOICE.equals(ns) && "Invoice".equals(root)
                || NS_UBL_CREDIT_NOTE.equals(ns) && "CreditNote".equals(root)) {
            candidates.add(new DetectionResult(FormatId.UBL_21, DocumentType.INVOICE, 0.99,
                    orDefault(m.ublVersion, "2.1"),
                    "Matched UBL 2.x " + root + " namespace and root element"));
        } else if (("Invoice".equals(root) || "CreditNote".equals(root))
                && m.rootChildren.contains("AccountingSupplierParty")) {
            candidates.add(new DetectionResult(FormatId.UBL_21, DocumentType.INVOICE, 0.88, "2.1",
                    "Matched UBL structure via AccountingSupplierParty element"));
        }

        if (NS_UBL_ORDER.equals(ns) && "Order".equals(root)) {
            candidates.add(new DetectionResult(FormatId.UBL_ORDER, DocumentType.ORDER, 0.99,
                    orDefault(m.ublVersion, "2.1"),
                    "Matched UBL 2.x Order namespace and root element"));
        } else if ("Order".equals(root) && m.rootChildren.contains("BuyerCustomerParty")) {
            candidates.add(new DetectionResult(FormatId.UBL_ORDER, DocumentType.ORDER, 0.88, "2.1",
                    "Matched UBL structure via BuyerCustomerParty element"));
        }

        if (NS_CII.equals(ns) && "CrossIndustryInvoice".equals(root)) {
            candidates.add(new DetectionResult(FormatId.ZUGFERD_CII, DocumentType.INVOICE, 0.99,
                    orDefault(m.guideline, "CII-D16B"),
                    "Matched UN/CEFACT CrossIndustryInvoice namespace and root element"));
        } else if ("CrossIndustryInvoice".equals(root)
                && m.rootChildren.contains("SupplyChainTradeTransaction")) {
            candidates.add(new DetectionResult(FormatId.ZUGFERD_CII, DocumentType.INVOICE, 0.90,
                    "CII-D16B", "Matched CrossIndustryInvoice root element"));
        }

        if ("Envelope".equals(root) && m.envelopeBill
                && !startsWith(m.yellowbillVersion, "3")) {
            String version = orDefault(m.yellowbillVersion, "2.0");
            double conf = "ybInvoice".equalsIgnoreCase(m.rootTypeAttr)
                    || version.startsWith("2") ? 0.99 : 0.95;
            candidates.add(new DetectionResult(FormatId.YELLOWBILL_2, DocumentType.INVOICE, conf,
                    version, "Matched Yellowbill 2 XML structure (/Envelope/Body/Bill)"));
        }
        if ("Envelope".equals(root) && m.envelopeInvoice
                && !startsWith(m.yellowbillVersion, "2")) {
            String version = orDefault(m.yellowbillVersion, "3.0");
            double conf = version.startsWith("3") || m.invoiceSenderParty ? 0.99 : 0.95;
            candidates.add(new DetectionResult(FormatId.YELLOWBILL_3, DocumentType.INVOICE, conf,
                    version, "Matched Yellowbill 3 XML structure (/Envelope/Body/Invoice)"));
        }

        if (m.idocPresent && ("INVOIC02".equalsIgnoreCase(root) || "INVOIC01".equalsIgnoreCase(root)
                || "INVOIC".equalsIgnoreCase(m.sapMessageType)
                || startsWithIgnoreCase(m.sapIdocType, "INVOIC"))) {
            String version = orDefault(m.sapIdocType, root);
            candidates.add(new DetectionResult(FormatId.SAP_IDOC_INVOIC, DocumentType.INVOICE, 0.98,
                    version, "Matched SAP IDoc INVOIC XML (IDOCTYP=" + version
                            + ", MESTYP=" + m.sapMessageType + ")"));
        }
        return candidates;
    }

    private List<DetectionResult> sniffText(byte[] rawContent) {
        int length = Math.min(rawContent.length, TEXT_SNIFF_BYTES);
        String text = new String(rawContent, 0, length, StandardCharsets.UTF_8);
        List<DetectionResult> candidates = new ArrayList<>();

        String[] lines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        if (lines.length >= 30
                && "SPC".equals(lines[0].trim())
                && "0200".equals(lines[1].trim())
                && "1".equals(lines[2].trim())) {
            boolean hasEpd = lines.length > 30 && "EPD".equals(lines[30].trim());
            candidates.add(new DetectionResult(FormatId.SWISS_QR_BILL, DocumentType.INVOICE,
                    hasEpd ? 0.99 : 0.92, lines[1].trim(),
                    "Matched Swiss QR-bill SPC 0200 header" + (hasEpd ? " and EPD trailer" : "")));
            return candidates;
        }

        String stripped = text.stripLeading();
        if (stripped.startsWith("UNA") || stripped.startsWith("UNB+") || stripped.startsWith("UNH+")) {
            DetectionResult edifact = sniffEdifact(stripped);
            if (edifact != null) {
                candidates.add(edifact);
            }
        }
        return candidates;
    }

    /**
     * EDIFACT detection from actual segments: a {@code UNH} segment whose
     * message type is {@code INVOIC} (0.98), or an invoice {@code BGM}
     * segment (0.85). An {@code INVOIC:} substring inside free text no
     * longer matches.
     */
    private DetectionResult sniffEdifact(String text) {
        char segmentTerminator = '\'';
        char elementSeparator = '+';
        char componentSeparator = ':';
        if (text.startsWith("UNA") && text.length() >= 9) {
            componentSeparator = text.charAt(3);
            elementSeparator = text.charAt(4);
            segmentTerminator = text.charAt(8);
        }
        boolean invoiceBgm = false;
        for (String segment : text.split(java.util.regex.Pattern.quote(
                String.valueOf(segmentTerminator)), -1)) {
            String seg = segment.stripLeading();
            if (seg.startsWith("UNH" + elementSeparator)) {
                String[] elements = seg.split(
                        java.util.regex.Pattern.quote(String.valueOf(elementSeparator)), -1);
                if (elements.length >= 3) {
                    String messageType = elements[2];
                    if (messageType.startsWith("INVOIC" + componentSeparator)
                            || messageType.equals("INVOIC")) {
                        String version = messageType.length() > 7
                                ? messageType.substring(7).replace(componentSeparator, ':')
                                : "D:96A:UN";
                        return new DetectionResult(FormatId.UNEDIFACT_INVOIC,
                                DocumentType.INVOICE, 0.98, version,
                                "Matched UN/EDIFACT UNH segment with INVOIC message ("
                                        + version + ")");
                    }
                }
            } else if (seg.startsWith("BGM" + elementSeparator)) {
                String[] elements = seg.split(
                        java.util.regex.Pattern.quote(String.valueOf(elementSeparator)), -1);
                if (elements.length >= 2
                        && ("380".equals(elements[1]) || "381".equals(elements[1])
                                || elements[1].startsWith("380" + componentSeparator)
                                || elements[1].startsWith("381" + componentSeparator))) {
                    invoiceBgm = true;
                }
            }
        }
        if (invoiceBgm) {
            return new DetectionResult(FormatId.UNEDIFACT_INVOIC, DocumentType.INVOICE, 0.85,
                    "D:96A:UN", "Matched UN/EDIFACT interchange with invoice BGM segment");
        }
        return null;
    }

    private static ConversionException limitExceeded(String what, long limit, String property) {
        return new ConversionException(422, "XML_LIMIT_EXCEEDED",
                "XML " + what + " exceeds the maximum allowed value of " + limit
                        + " (" + property + ")");
    }

    private static String orDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static boolean startsWith(String value, String prefix) {
        return value != null && value.startsWith(prefix);
    }

    private static boolean startsWithIgnoreCase(String value, String prefix) {
        return value != null && value.toUpperCase(Locale.ROOT).startsWith(prefix);
    }
}
