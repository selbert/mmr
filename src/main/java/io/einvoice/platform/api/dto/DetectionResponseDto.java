package io.einvoice.platform.api.dto;

import io.einvoice.platform.model.DocumentType;
import io.einvoice.platform.spi.DetectionResult;

import java.util.List;

public record DetectionResponseDto(
        boolean detected,
        String format,
        DocumentType documentType,
        double confidence,
        String detectedVersion,
        String reason,
        List<CandidateDto> candidates
) {
    public record CandidateDto(
            String format,
            DocumentType documentType,
            double confidence,
            String detectedVersion,
            String reason
    ) {
        public static CandidateDto from(DetectionResult r) {
            return new CandidateDto(r.formatId().value(), r.documentType(), r.confidence(), r.detectedVersion(), r.reason());
        }
    }
}
