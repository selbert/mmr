package io.einvoice.platform.documents.entity;

import java.time.LocalDate;

public record BillingPeriod(
        LocalDate startDate,
        LocalDate endDate
) {
}
