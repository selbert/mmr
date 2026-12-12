/// Everything that knows a concrete wire format: the codec contract and
/// format identity that other components program against, and one codec per
/// supported format (UBL, ZUGFeRD/CII, Yellowbill, SAP IDoc, UN/EDIFACT,
/// Swiss QR-bill). Codecs translate between wire syntax and the canonical
/// documents model and report what a format cannot express as diagnostics;
/// they never invent payment data such as IBANs or QR references.
package io.einvoice.platform.formats;
