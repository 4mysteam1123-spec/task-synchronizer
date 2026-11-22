package org.tasksyncronizer.core.links;

import org.jooq.DSLContext;

import java.util.Set;
import java.util.UUID;

/**
 * What the link pass tells whoever booked a value before the write it just made
 * (CR-8.2, LINK-14).
 *
 * <p><b>Why the pass and not the applier.</b> A master's win on a link field is
 * carried by the pass like any other link change — the applier decides, the
 * pass writes (LINK-24, LINK-25) — so the only place that knows the write went
 * through and the receiving side kept it is here. The journal row it confirms
 * was written by the applier, in a unit of work of its own, before the carrier
 * row existed; confirmed anywhere else it would be counted as a resolution
 * before one happened (CR-14).
 *
 * <p>A port rather than a dependency on the capability that keeps the journal,
 * for the reason {@code MasterRule} is one: a deployment that resolves no
 * conflicts gets {@link #none()}, and the pass does not learn what a master is.
 */
public interface LinkWriteConfirmations {

    /**
     * The link fields of a pair this pass wrote and found kept on the receiving
     * side — called in the unit of work that advances the pair's baseline, so
     * "the field is settled" and "what it replaced is on the books" cannot come
     * apart.
     */
    void confirmed(DSLContext unit, UUID pairId, Set<String> fields);

    /** A deployment that books nothing before a link write. */
    static LinkWriteConfirmations none() {
        return (unit, pairId, fields) -> { };
    }
}
