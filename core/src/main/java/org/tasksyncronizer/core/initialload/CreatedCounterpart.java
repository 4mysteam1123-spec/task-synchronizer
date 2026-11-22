package org.tasksyncronizer.core.initialload;

import org.tasksyncronizer.core.canon.CanonEntity;

import java.util.Objects;

/**
 * What a creation produced: the id the external system created the counterpart
 * under, the canonical state that was actually applied to it, and whether the
 * source's history was applied in full.
 *
 * <p>The state travels back with the id because the pair's first snapshot is
 * built from it, and — where the source has a history — that is the state of
 * the <em>last applied revision</em>, not of the record the load read (D87).
 * The two differ whenever a replay stopped short, and a snapshot built from the
 * record would then claim the platform had written more than it did.
 *
 * <p>{@code complete} is false when a replay yielded at its revision budget
 * with history left. The pair then stays in {@code PENDING} and the resume pass
 * finishes it on a later batch, which is what D84's per-revision creation
 * requires of a batch bounded by D34's advisory lock: an entity with a thousand
 * revisions must not hold a flow's lock for as long as a thousand writes take.
 *
 * @param complete whether every revision the source held has been applied
 */
public record CreatedCounterpart(String externalId, CanonEntity applied, boolean complete) {

    public CreatedCounterpart {
        Objects.requireNonNull(externalId, "externalId");
        Objects.requireNonNull(applied, "applied");
    }

    /** A creation with nothing left to apply — the pair resolves out of {@code PENDING}. */
    public static CreatedCounterpart complete(String externalId, CanonEntity applied) {
        return new CreatedCounterpart(externalId, applied, true);
    }

    /** A replay that yielded with revisions still to apply; the pair stays {@code PENDING}. */
    public static CreatedCounterpart partial(String externalId, CanonEntity applied) {
        return new CreatedCounterpart(externalId, applied, false);
    }
}
