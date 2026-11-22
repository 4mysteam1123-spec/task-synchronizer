package org.tasksyncronizer.core.connector;

import java.util.Arrays;

/**
 * Cardinality of a {@link FieldKind#LINK} field (D107) — the flow's mapping
 * config declares it, and it decides which {@link CanonFieldChange} shape the
 * field takes in an {@code update} patch (D117).
 *
 * <p>An attribute of the field, not of entity-pair identity (F13): a task has
 * exactly one pair in a flow whether or not it has many related tasks.
 */
public enum Cardinality {

    /** e.g. "parent": one target, merged like any scalar. */
    ONE("one"),

    /** e.g. "related issues", "labels": union-merged, diffed structurally. */
    MANY("many");

    private final String configured;

    Cardinality(String configured) {
        this.configured = configured;
    }

    /** How the cardinality is spelled in a flow's configuration. */
    public String configured() {
        return configured;
    }

    /**
     * @throws IllegalArgumentException if no cardinality is spelled that way.
     * Deliberately not defaulted: {@code cardinality} is required of every
     * {@code kind: link} field precisely because guessing it decides how the
     * field merges (D107).
     */
    public static Cardinality of(String configured) {
        return Arrays.stream(values())
                .filter(cardinality -> cardinality.configured.equals(configured))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unrecognized cardinality: " + configured));
    }
}
