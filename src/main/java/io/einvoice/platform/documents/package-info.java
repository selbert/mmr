/// The canonical document model shared by every format: invoices and orders
/// as sealed business documents with their parties, line items, tax
/// breakdowns, totals and payment terms. It is the hub of the hub-and-spoke
/// conversion model, so it depends on nothing else in the system; every
/// other component maps to and from these entities. Missing numeric values
/// stay null here rather than being defaulted, so absence is never confused
/// with a genuine zero.
package io.einvoice.platform.documents;
