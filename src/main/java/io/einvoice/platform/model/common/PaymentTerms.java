package io.einvoice.platform.model.common;

import java.math.BigDecimal;
import java.time.LocalDate;

public record PaymentTerms(
        String description,
        LocalDate dueDate,
        Integer netDays,
        BigDecimal discountPercent,
        Integer discountDays
) {
}
