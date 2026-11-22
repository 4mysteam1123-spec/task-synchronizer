package org.tasksyncronizer.core.changeapplication;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Collection;
import java.util.Optional;

/**
 * The tie-break this capability stops short of, and the journal it owes
 * (CR-7, CR-8, CR-10).
 *
 * <p><b>Why a port rather than a branch.</b> The three-way comparison does not
 * change for a conflict: what {@link ThreeWayOutcome.Diverged} means is settled
 * here, and what to do about it is {@code conflict-resolution}'s. A deployment
 * that wires none gets {@link #none()}, under which a divergence is presented
 * exactly as it was before that capability existed (APL-5).
 *
 * <p><b>Whether a master is declared is read from the document, never from this
 * port being wired.</b> That is the one detail worth copying from
 * {@link DeletionTransfer}: read off the wiring, "the platform resolves
 * conflicts" would be a property of the build, and a flow whose author declared
 * a master would silently resolve nothing because a bean was left out of an
 * artifact. The section itself is registered by the same capability, so a
 * deployment without it refuses such a document at the save path rather than
 * accepting one it cannot honour.
 *
 * <p><b>It decides nothing and writes nothing external.</b> Which side wins is
 * the document's answer; the write is the ordinary one this class already makes
 * through the flow's mapping (CR-7), and the only thing this port stores is the
 * journal row that has to exist before that write is attempted (CR-8.2).
 */
public interface MasterRule {

    /**
     * Which side this flow declares master (CR-10), or empty where it declares
     * none — in which case a divergence of both sides stays exactly where it
     * stood (CR-10.3).
     */
    Optional<SideLabel> declaredBy(JsonNode document);

    /**
     * Writes the row for a value about to be overwritten, in a unit of work of
     * its own and <em>before</em> the external write (CR-8.2, D52).
     *
     * <p>The order is the crash-safe one of the two, and the platform has made
     * this choice before — "the pair is written before its counterpart is
     * created, never after". Written afterwards, a node that stopped between
     * the external write and the commit would leave both sides agreeing, the
     * comparison converged and the snapshot catching up: no row would ever
     * appear, and the erased edit would be accounted for nowhere.
     */
    void recordDiscarded(DSLContext dsl, DiscardedValue discarded);

    /**
     * Marks the rows whose write went through, in the caller's own unit of work
     * — the one that advances the pair's snapshot (CR-8.2).
     *
     * <p>A row left unconfirmed is evidence of a decision taken rather than of
     * one carried out, and the count of master resolutions is over the
     * confirmed ones (CR-14).
     */
    void confirmDiscarded(DSLContext unit, Collection<DiscardedValue> discarded);

    /**
     * What a deployment that does not resolve conflicts gets: no flow declares
     * a master, so every divergence of both sides is presented (APL-5).
     *
     * <p>Explicit rather than a null, and named at the call site, so "this
     * deployment breaks no ties" is a decision somebody wrote down.
     */
    static MasterRule none() {
        return new MasterRule() {

            @Override
            public Optional<SideLabel> declaredBy(JsonNode document) {
                return Optional.empty();
            }

            @Override
            public void recordDiscarded(DSLContext dsl, DiscardedValue discarded) {
                // Unreachable while `declaredBy` is empty: nothing is resolved,
                // so nothing is discarded. A throw here would be the honest
                // marker of a caller that resolved without asking, and it would
                // also be a poison pill on a poll tick — which is the trade
                // `DeletionTransfer.none()` settles the same way.
            }

            @Override
            public void confirmDiscarded(DSLContext unit, Collection<DiscardedValue> discarded) {
                // Likewise.
            }
        };
    }
}
