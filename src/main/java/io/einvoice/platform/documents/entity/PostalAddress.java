package io.einvoice.platform.documents.entity;

/**
 * Postal address structured to satisfy EN 16931 and Swiss QR-bill (structured & combined) requirements.
 */
public record PostalAddress(
        String streetName,
        String buildingNumber,
        String additionalStreetName,
        String postalCode,
        String city,
        String countrySubdivision,
        String countryCode
) {
    /**
     * Combines streetName and buildingNumber cleanly when a target format expects a single street line.
     */
    public String fullStreetLine() {
        if (streetName == null || streetName.isBlank()) {
            return buildingNumber != null ? buildingNumber.trim() : "";
        }
        if (buildingNumber == null || buildingNumber.isBlank()) {
            return streetName.trim();
        }
        String street = streetName.trim();
        String num = buildingNumber.trim();
        if (street.endsWith(" " + num)) {
            return street;
        }
        return street + " " + num;
    }

    public boolean isEmpty() {
        return isBlank(streetName) && isBlank(buildingNumber) && isBlank(postalCode)
                && isBlank(city) && isBlank(countryCode);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
