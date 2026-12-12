/// Business-rule validation of canonical documents: EN 16931 arithmetic,
/// IBAN Mod-97, QRR Mod-10 recursive and ISO 11649 SCOR checks for invoices,
/// and the corresponding order rules. Validation reports structured
/// diagnostics and never mutates the document, so the same rules apply no
/// matter which format a document arrived in or is converted to.
package io.einvoice.platform.validation;
