package io.einvoice.platform.model.common;

import java.time.LocalDate;

public record DocumentReference(
        String id,
        LocalDate issueDate,
        String typeCode,
        String description
) {
}
