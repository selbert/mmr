package io.einvoice.platform.documents.entity;

import java.util.List;
import java.util.Optional;

/**
 * Business party (seller, buyer, payee, delivery party, etc.).
 */
public record Party(
        String name,
        String tradingName,
        String partyId,
        ElectronicAddress electronicAddress,
        List<TaxRegistration> taxRegistrations,
        PostalAddress address,
        Contact contact
) {
    public Party {
        taxRegistrations = taxRegistrations == null ? List.of() : List.copyOf(taxRegistrations);
    }

    public Optional<String> vatId() {
        return taxRegistrations.stream()
                .filter(tr -> tr != null && tr.id() != null && !tr.id().isBlank())
                .filter(tr -> tr.scheme() == null || tr.scheme().equalsIgnoreCase("VAT") || tr.scheme().equalsIgnoreCase("VA"))
                .map(TaxRegistration::id)
                .findFirst()
                .or(() -> taxRegistrations.stream()
                        .filter(tr -> tr != null && tr.id() != null && !tr.id().isBlank())
                        .map(TaxRegistration::id)
                        .findFirst());
    }
}
