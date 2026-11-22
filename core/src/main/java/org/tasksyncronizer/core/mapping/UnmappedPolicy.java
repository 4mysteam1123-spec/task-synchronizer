package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Objects;

/**
 * What a field does with a value neither its table nor the identity registry
 * could resolve (D26, D70).
 *
 * <p>Always declared, never inferred: silently defaulting an unmapped status
 * writes a wrong value into the other system, and silently dropping it makes
 * two systems disagree with nothing to show for it. Which of the two answers is
 * right is the analyst's call per field — an incident that waits for a person,
 * or a default the flow accepts as normal.
 */
public record UnmappedPolicy(Kind kind, String code, JsonNode defaultValue) {

    public enum Kind {

        /** Raise an incident and let the entity wait for the analyst (D70). */
        INCIDENT,

        /** Take the declared value and carry on — quieter, by deliberate choice (§8.3). */
        DEFAULT_VALUE
    }

    public UnmappedPolicy {
        Objects.requireNonNull(kind, "kind");
    }

    static UnmappedPolicy of(JsonNode onUnmapped, String defaultCode) {
        if (onUnmapped == null || onUnmapped.isMissingNode()) {
            // Only kinds whose schema requires the policy resolve a value at
            // all, so this is the "nothing to be unmapped" case.
            return new UnmappedPolicy(Kind.INCIDENT, defaultCode, null);
        }
        if ("defaultValue".equals(onUnmapped.path("policy").asText())) {
            return new UnmappedPolicy(Kind.DEFAULT_VALUE, null, onUnmapped.get("value"));
        }
        JsonNode code = onUnmapped.get("code");
        return new UnmappedPolicy(Kind.INCIDENT, code == null ? defaultCode : code.asText(), null);
    }
}
