package io.einvoice.platform.formats.entity;

import java.util.Objects;

/**
 * Strongly-typed identifier for a document format registered in the platform.
 * Using a value record (rather than a closed enum) lets external plugins register new formats without touching core code.
 */
public record FormatId(String value) {

    public static final FormatId YELLOWBILL_2 = new FormatId("YELLOWBILL_2");
    public static final FormatId YELLOWBILL_3 = new FormatId("YELLOWBILL_3");
    public static final FormatId UBL_21 = new FormatId("UBL_21");
    public static final FormatId UBL_ORDER = new FormatId("UBL_ORDER");
    public static final FormatId ZUGFERD_CII = new FormatId("ZUGFERD_CII");
    public static final FormatId SAP_IDOC_INVOIC = new FormatId("SAP_IDOC_INVOIC");
    public static final FormatId UNEDIFACT_INVOIC = new FormatId("UNEDIFACT_INVOIC");
    public static final FormatId SWISS_QR_BILL = new FormatId("SWISS_QR_BILL");

    public FormatId {
        Objects.requireNonNull(value, "FormatId value must not be null");
        value = value.trim().toUpperCase().replace('-', '_').replace(' ', '_');
        if (value.isEmpty()) {
            throw new IllegalArgumentException("FormatId value must not be blank");
        }
    }

    public static FormatId parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Format identifier must not be blank");
        }
        String norm = raw.trim().toUpperCase().replace('-', '_').replace(' ', '_');
        return switch (norm) {
            case "YB2", "YELLOWBILL2", "YELLOWBILL_2", "YBINVOICE_2", "YELLOWBILL_2_0" -> YELLOWBILL_2;
            case "YB3", "YELLOWBILL3", "YELLOWBILL_3", "YBINVOICE_3", "YELLOWBILL_3_0" -> YELLOWBILL_3;
            case "UBL", "UBI", "UBL2", "UBL21", "UBL_2", "UBL_21", "UBL_2_1", "PEPPOL", "PEPPOL_BIS_3" -> UBL_21;
            case "UBL_ORDER", "UBL_2_1_ORDER", "UBL_ORDER_2_1", "ORDER_UBL", "UBL_ORDER_2", "PEPPOL_ORDER" -> UBL_ORDER;
            case "ZUGFERD", "FACTURX", "FACTUR_X", "CII", "ZUGFERD_CII", "XRECHNUNG_CII" -> ZUGFERD_CII;
            case "IDOC", "SAP_IDOC", "INVOIC02", "INVOIC01", "SAP_IDOC_INVOIC" -> SAP_IDOC_INVOIC;
            case "UNEDI", "EDIFACT", "UNEDIFACT", "UN_EDIFACT", "EDIFACT_INVOIC", "UNEDIFACT_INVOIC" -> UNEDIFACT_INVOIC;
            case "SWISS_QR", "QRBILL", "QR_BILL", "SWISS_QRBILL", "SWISS_QR_BILL", "SPC" -> SWISS_QR_BILL;
            default -> new FormatId(norm);
        };
    }

    @Override
    public String toString() {
        return value;
    }
}
