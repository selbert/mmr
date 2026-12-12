package io.einvoice.platform.conversion.control;

import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.conversion.entity.ConversionException;
import io.einvoice.platform.formats.entity.DocumentValidator;
import io.einvoice.platform.formats.entity.FormatCodec;
import io.einvoice.platform.formats.entity.FormatDescriptor;
import io.einvoice.platform.formats.entity.FormatId;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * CDI-backed plugin registry automatically discovering all FormatCodec and DocumentValidator beans.
 * Adding a new invoice or order format only requires implementing FormatCodec with @ApplicationScoped.
 */
@ApplicationScoped
public class FormatRegistry {

    private static final Logger LOG = Logger.getLogger(FormatRegistry.class);

    @Inject
    Instance<FormatCodec> codecInstances;

    @Inject
    Instance<DocumentValidator> validatorInstances;

    private final Map<FormatId, FormatCodec> codecs = new LinkedHashMap<>();
    private final Map<DocumentType, List<DocumentValidator>> validators = new LinkedHashMap<>();

    @PostConstruct
    void init() {
        codecInstances.stream()
                .sorted(Comparator.comparing(c -> c.descriptor().id().value()))
                .forEach(codec -> {
                    FormatId id = codec.descriptor().id();
                    if (codecs.containsKey(id)) {
                        throw new IllegalStateException("Duplicate FormatCodec registered for format: " + id);
                    }
                    codecs.put(id, codec);
                    LOG.infof("Registered format codec: %s (%s) supporting %s",
                            id, codec.descriptor().displayName(), codec.descriptor().supportedDocumentTypes());
                });

        validatorInstances.stream().forEach(validator ->
                validators.computeIfAbsent(validator.supportedDocumentType(), k -> new java.util.ArrayList<>())
                        .add(validator)
        );
    }

    public Collection<FormatCodec> allCodecs() {
        return List.copyOf(codecs.values());
    }

    public List<FormatDescriptor> allDescriptors() {
        return codecs.values().stream().map(FormatCodec::descriptor).toList();
    }

    public Optional<FormatCodec> findCodec(FormatId id) {
        return Optional.ofNullable(codecs.get(id));
    }

    public FormatCodec requireCodec(FormatId id) {
        return findCodec(id).orElseThrow(() ->
                new ConversionException(400, "UNSUPPORTED_FORMAT",
                        "Format '" + id + "' is not registered. Supported formats: " + codecs.keySet()));
    }

    public List<FormatCodec> codecsFor(DocumentType documentType) {
        return codecs.values().stream()
                .filter(c -> c.descriptor().supports(documentType))
                .toList();
    }

    public List<DocumentValidator> validatorsFor(DocumentType documentType) {
        return validators.getOrDefault(documentType, List.of());
    }
}
