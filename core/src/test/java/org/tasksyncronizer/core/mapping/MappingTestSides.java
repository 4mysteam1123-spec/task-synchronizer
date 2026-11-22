package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.tasksyncronizer.core.flowconfig.SideLabel;

/**
 * Builds one side's mapping from the JSON a test writes, and picks the field it
 * is about out of what that side selects for a record.
 *
 * <p>A field is looked up <em>through</em> {@link SideMapping} rather than
 * constructed directly, because which entry applies is the side's answer, not a
 * test's (MAP-19) — a helper that assembled a {@link MappedField} by hand would
 * quietly stop exercising the selection every case here depends on.
 */
final class MappingTestSides {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    static final ResolutionContext NO_REGISTRIES = ResolutionContext.of(
            EnumMappings.empty(), UserIdentityResolver.empty(), CrossFlowValueSource.noSubscriptions());

    private MappingTestSides() {
    }

    /** @param sideJson the {@code A} or {@code B} subtree of a {@code mappings} section */
    static SideMapping side(String sideJson) {
        return SideMapping.of(json(sideJson), SideLabel.A);
    }

    /**
     * The field {@code canonField} as this side reads it out of {@code record},
     * or {@code null} when no read entry applied (MAP-19.3).
     */
    static MappedField reading(SideMapping side, String canonField, JsonNode record, ResolutionContext context) {
        return side.fieldsToRead(record, context).stream()
                .filter(field -> field.canonField().equals(canonField))
                .findFirst()
                .orElse(null);
    }

    /**
     * The field {@code canonField} as this side writes it for {@code canonRecord},
     * or {@code null} when no write entry applied.
     */
    static MappedField writing(
            SideMapping side, String canonField, JsonNode canonRecord, ResolutionContext context) {
        return side.fieldsToWrite(canonRecord, context).stream()
                .filter(field -> field.canonField().equals(canonField))
                .findFirst()
                .orElse(null);
    }

    static JsonNode json(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(json, e);
        }
    }
}
