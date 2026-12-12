package io.einvoice.platform.conversion.boundary;

import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.formats.entity.FormatCapability;
import io.einvoice.platform.formats.entity.FormatDescriptor;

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
