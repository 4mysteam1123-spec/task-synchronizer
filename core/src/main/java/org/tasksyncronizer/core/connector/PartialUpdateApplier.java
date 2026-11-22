package org.tasksyncronizer.core.connector;

import java.util.Objects;

/**
 * The {@code supportsPartialUpdate: true} path (D108): a patch translated
 * straight into partial calls, with no read of the entity's current state.
 *
 * <p>Deliberately minimal. It exists for two guarantees that are easy to lose
 * by hand and impossible to lose here:
 * <ul>
 *   <li><b>Both change shapes are handled.</b> {@link CanonFieldChange} is
 *       sealed and the dispatch below is an exhaustive {@code switch}, so a
 *       connector cannot compile while silently ignoring
 *       {@link CanonFieldChange.LinkSetChange} — which, unhandled, means every
 *       link change disappears without an error (D117).</li>
 *   <li><b>There is nowhere to read.</b> The template hands a subclass one
 *       change at a time and never the entity, so the read-before-write this
 *       capability's {@code true} branch promises not to do has no seam to
 *       creep into.</li>
 * </ul>
 *
 * <p>A connector whose external API cannot do partial writes uses
 * {@link ReadModifyWriteUpdater} instead and declares
 * {@code supportsPartialUpdate: false}.
 */
public abstract class PartialUpdateApplier {

    /**
     * Writes one resolved field. The value is final — no mapping, no lookup,
     * no defaulting (D104); the only decision left is which call carries it.
     */
    protected abstract void applyValue(String entityId, CanonFieldChange.ResolvedValue value);

    /**
     * Applies a many-cardinality link change (D117), typically as the external
     * system's separate add and remove operations. Both lists are already the
     * delta, so no current link state needs fetching.
     */
    protected abstract void applyLinkSet(String entityId, CanonFieldChange.LinkSetChange links);

    /**
     * Applies the whole patch, in the order the core produced it — order is
     * preserved so a connector whose API needs one call to precede another
     * (a status transition before the fields it unlocks, say) can rely on it.
     */
    public final void apply(String entityId, EntityPatch patch) {
        Objects.requireNonNull(entityId, "entityId");
        Objects.requireNonNull(patch, "patch");

        for (CanonFieldChange change : patch.changes()) {
            switch (change) {
                case CanonFieldChange.ResolvedValue value -> applyValue(entityId, value);
                case CanonFieldChange.LinkSetChange links -> applyLinkSet(entityId, links);
            }
        }
    }
}
