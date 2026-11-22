package org.tasksyncronizer.core.connector;

import java.util.Arrays;

/**
 * The mapping-config {@code kind} of a canonical field (D100).
 *
 * <p>A closed set on purpose: the engine's own decisions — which fields take
 * part in conflict detection, which merge as sets, which are excluded from
 * {@code create} — depend on knowing a field's category, so it has to be a
 * first-class value the core can read, not something buried in a per-flow
 * expression it cannot introspect (the criterion D49 applies to the canon
 * itself). A seventh kind is a reviewed core change, not a configuration
 * workaround.
 *
 * <p>One enum for the whole core, not one per capability: mapping-config reads
 * the kind out of a flow's document and every {@link CanonFieldChange} carries
 * it onward, so two spellings of the same concept would have to be kept in step
 * by hand and bridged by a switch at the boundary between them.
 *
 * <p>By the time a connector sees a kind it is <em>only</em> routing
 * information: whatever the kind implies semantically — an enum's translation
 * table, a user's unmapped-case policy, a lookup's source flow — has already
 * been applied by the core (D104).
 */
public enum FieldKind {

    /** A direct value, with no translation table and no entity resolution. */
    SCALAR("scalar"),

    /** A value translated through a table named on the field's own side (D45). */
    ENUM("enum"),

    /** A native user identifier resolved to an internal identity (F10, D26). */
    USER("user"),

    /** A value read from another flow's persisted snapshot (D92, D94). */
    CROSS_FLOW_LOOKUP("crossFlowLookup"),

    /** Lightweight references to attachments whose bytes travel their own channel (D16). */
    ATTACHMENT_REF("attachmentRef"),

    /** A reference to another entity, single or multi-valued (D107). */
    LINK("link");

    private final String configured;

    FieldKind(String configured) {
        this.configured = configured;
    }

    /** How the kind is spelled in a flow's configuration. */
    public String configured() {
        return configured;
    }

    /**
     * @throws IllegalArgumentException if no kind is spelled that way — a
     * document that reached this point was accepted by the mappings schema,
     * which enumerates the same set, so an unrecognized spelling is a fault of
     * validation rather than of the document's author
     */
    public static FieldKind of(String configured) {
        return Arrays.stream(values())
                .filter(kind -> kind.configured.equals(configured))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unrecognized field kind: " + configured));
    }
}
