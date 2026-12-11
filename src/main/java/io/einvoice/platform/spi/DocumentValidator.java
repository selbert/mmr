package io.einvoice.platform.spi;

import io.einvoice.platform.model.BusinessDocument;
import io.einvoice.platform.model.DocumentType;

import java.util.List;

/**
 * Semantic validator SPI per DocumentType (auto-discovered via CDI).
 */
public interface DocumentValidator {

    DocumentType supportedDocumentType();

    List<ConversionDiagnostic> validate(BusinessDocument document);
}
