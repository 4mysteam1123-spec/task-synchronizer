package org.tasksyncronizer.core.flowconfig;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Every section of the configuration document that some capability owns,
 * assembled once at startup.
 *
 * <p>The registry is what lets seven capabilities configure one document
 * without any of them editing an artifact another one owns. The envelope never
 * changes as capabilities land; each capability ships its section's schema next
 * to the code that reads it.
 *
 * <p>A key is claimed globally, not per level: the same word meaning one thing
 * for the flow and another inside a selection would be indistinguishable in
 * a violation message, and impossible to search for.
 */
public final class SectionSchemaRegistry {

    private final Map<String, SectionDescriptor> byKey;

    private SectionSchemaRegistry(Map<String, SectionDescriptor> byKey) {
        this.byKey = byKey;
    }

    public static SectionSchemaRegistry of(SectionDescriptor... descriptors) {
        return of(List.of(descriptors));
    }

    /**
     * @throws IllegalStateException if two capabilities claim the same key —
     * fail fast at assembly, because the alternative is one capability's rules
     * silently validating the other's section
     */
    public static SectionSchemaRegistry of(Collection<SectionDescriptor> descriptors) {
        Objects.requireNonNull(descriptors, "descriptors");
        Map<String, SectionDescriptor> byKey = new LinkedHashMap<>();
        for (SectionDescriptor descriptor : descriptors) {
            SectionDescriptor existing = byKey.putIfAbsent(descriptor.key(), descriptor);
            if (existing != null) {
                throw new IllegalStateException(
                        "Two capabilities claim configuration section '" + descriptor.key() + "': "
                                + existing + " and " + descriptor);
            }
        }
        return new SectionSchemaRegistry(Map.copyOf(byKey));
    }

    /** Nothing registered — the envelope alone, as a service with no section-owning capability sees it. */
    public static SectionSchemaRegistry empty() {
        return new SectionSchemaRegistry(Map.of());
    }

    public Optional<SectionDescriptor> find(String key) {
        return Optional.ofNullable(byKey.get(key));
    }

    public Collection<SectionDescriptor> descriptors() {
        return byKey.values();
    }
}
