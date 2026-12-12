package io.einvoice.platform.formats.entity;

import io.einvoice.platform.documents.entity.BusinessDocument;
import io.einvoice.platform.conversion.entity.DetectionResult;
import io.einvoice.platform.conversion.entity.ParseResult;
import io.einvoice.platform.conversion.entity.SerializeResult;
import io.einvoice.platform.documents.entity.DocumentType;

/**
 * Core plugin SPI for any e-business document format (e.g., Yellowbill 2/3, UBL 2.1, ZUGFeRD CII,
 * SAP IDoc, UN/EDIFACT, Swiss QR-bill, or future Order formats like UBL Order / IDoc ORDERS05 / EDIFACT ORDERS).
 *
 * Implementations exposed as CDI beans (@ApplicationScoped) are automatically discovered by FormatRegistry.
 */
public interface FormatCodec {

    FormatDescriptor descriptor();

    /**
     * Inspect raw bytes (and optional filename hint) to determine whether this codec recognizes the document.
     * Confidence ranges from 0.0 (no match) to 1.0 (definitive match).
     */
    DetectionResult detect(byte[] rawContent, String fileNameHint);

    /**
     * Parse raw bytes into the canonical BusinessDocument for the given DocumentType.
     */
    ParseResult<? extends BusinessDocument> parse(byte[] rawContent, DocumentType documentType);

    /**
     * Serialize a canonical BusinessDocument into this format's wire representation.
     */
    SerializeResult serialize(BusinessDocument document);
}
