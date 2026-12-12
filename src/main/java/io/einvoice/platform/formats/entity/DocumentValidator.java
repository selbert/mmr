package io.einvoice.platform.formats.entity;

import io.einvoice.platform.documents.entity.BusinessDocument;
import io.einvoice.platform.conversion.entity.ConversionDiagnostic;
import io.einvoice.platform.documents.entity.DocumentType;

import java.util.List;

/**
 * Semantic validator SPI per DocumentType (auto-discovered via CDI).
 */
public interface DocumentValidator {

    DocumentType supportedDocumentType();

    List<ConversionDiagnostic> validate(BusinessDocument document);
}
