package io.einvoice.platform.formats.entity;

import io.einvoice.platform.documents.entity.DocumentType;

import java.util.List;
import java.util.Set;

/**
 * Metadata describing a registered format plugin and its capabilities.
 */
public record FormatDescriptor(
        FormatId id,
        String displayName,
        String standardVersion,
        String description,
        String primaryMediaType,
        List<String> acceptedMediaTypes,
        String defaultFileExtension,
        Set<DocumentType> supportedDocumentTypes,
        Set<FormatCapability> capabilities
) {
    public FormatDescriptor {
        acceptedMediaTypes = acceptedMediaTypes == null ? List.of() : List.copyOf(acceptedMediaTypes);
        supportedDocumentTypes = supportedDocumentTypes == null ? Set.of() : Set.copyOf(supportedDocumentTypes);
        capabilities = capabilities == null ? Set.of() : Set.copyOf(capabilities);
    }

    public boolean supports(DocumentType documentType) {
        return supportedDocumentTypes.contains(documentType);
    }

    public boolean supports(FormatCapability capability) {
        return capabilities.contains(capability);
    }
}
