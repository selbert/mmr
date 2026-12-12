# Vendored OASIS UBL 2.1 XML Schemas

Provenance: downloaded 2026-12-12 from the official OASIS distribution
https://docs.oasis-open.org/ubl/os-UBL-2.1/UBL-2.1.zip
(UBL 2.1 OS, release date 04 November 2013).

Only the transitive import closure needed to validate Invoice, CreditNote
and Order documents is vendored here (16 files, ~2.9 MB): the three
`maindoc/` schemas plus the `common/` modules they import. Files are
unmodified; each carries its own OASIS copyright header
("Copyright (c) OASIS Open 2013. All Rights Reserved."). OASIS permits
redistribution of its specifications; see the OASIS IPR policy for terms.

Used by `SchemaValidationTest` as an external oracle for UBL output.
Do not edit these files; replace them wholesale from a newer official
distribution if the project ever moves to a newer UBL version.
