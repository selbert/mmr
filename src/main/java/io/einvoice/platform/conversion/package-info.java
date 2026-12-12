/// The conversion business component: the system's only entry point from
/// outside. It owns the use cases of detecting, parsing, validating and
/// converting business documents between formats, and the diagnostics that
/// make every loss of fidelity explicit instead of silent. Format-specific
/// knowledge does not live here; it is delegated to the formats component,
/// and document shape to the documents component.
package io.einvoice.platform.conversion;
