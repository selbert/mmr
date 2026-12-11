package io.einvoice.platform.model.common;

import java.time.LocalDate;

public record BillingPeriod(
        LocalDate startDate,
        LocalDate endDate
) {
}
