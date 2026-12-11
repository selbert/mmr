package io.einvoice.platform.api.dto;

import io.einvoice.platform.model.DocumentType;
import io.einvoice.platform.spi.FormatCapability;
import io.einvoice.platform.spi.FormatDescriptor;

import java.util.List;
import java.util.Set;

public record FormatInfoDto(
        String id,
        String displayName,
        String standardVersion,
        String description,
        String primaryMediaType,
        List<String> acceptedMediaTypes,
        String defaultFileExtension,
        Set<DocumentType> supportedDocumentTypes,
        Set<FormatCapability> capabilities
) {
    public static FormatInfoDto from(FormatDescriptor d) {
        return new FormatInfoDto(
                d.id().value(),
                d.displayName(),
                d.standardVersion(),
                d.description(),
                d.primaryMediaType(),
                d.acceptedMediaTypes(),
                d.defaultFileExtension(),
                d.supportedDocumentTypes(),
                d.capabilities()
        );
    }
}
