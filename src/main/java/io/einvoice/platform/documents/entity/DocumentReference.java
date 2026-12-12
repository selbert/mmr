package io.einvoice.platform.documents.entity;

import java.time.LocalDate;

public record DocumentReference(
        String id,
        LocalDate issueDate,
        String typeCode,
        String description
) {
}
