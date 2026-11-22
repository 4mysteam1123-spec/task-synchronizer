package org.tasksyncronizer.core.changeapplication;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.UUID;

/**
 * The two things the applying half cannot answer about a deletion, both owned
 * by {@code deletions} (DEL-7, DEL-13, D76).
 *
 * <p><b>Why a port rather than a branch.</b> The three-way comparison does not
 * change for a deletion: "absent" takes part in it as a value like any other
 * (D14, D15), and this class already reads a side that no longer serves the
 * record as absence. What the comparison cannot supply is the <em>second</em>
 * condition D76 adds on top of it, and whether this flow asked for any of it —
 * and both of those live in another capability's store. A deployment that does
 * not wire one gets {@link #none()}, under which no deletion is carried and the
 * fields stay outstanding exactly as they did before this capability existed.
 *
 * <p><b>Neither method performs a deletion.</b> Where the receiving side takes
 * one (DEL-11) is read off the flow's own {@code mappings} and its connector's
 * declared capabilities, which the applier has in hand, and the {@code delete}
 * is the connector's own method. A port that performed it would be a second
 * place deciding what a pair's state means.
 */
public interface DeletionTransfer {

    /**
     * Whether this flow carries deletions at all (DEL-13).
     *
     * <p>Off unless the document says otherwise, which is why the answer is
     * read from the document rather than assumed from the port being wired: a
     * deployment serves every flow it is given, and this capability's mistakes
     * cannot be undone.
     */
    boolean enabledFor(JsonNode document);

    /**
     * D76's second condition: whether a poll tick observed this side standing
     * apart from the snapshot since that (selection, side) was last reconciled
     * through (CD-22, DEL-7).
     *
     * <p>Two conditions rather than one, and they are blind in different ways.
     * Comparing against the snapshot looks at what the side holds <em>now</em>,
     * so it catches a divergence no poll tick ever saw — on a side that is not
     * polled, or when the budget went to another selection. An observed
     * change looks at what a tick <em>saw</em>, so it catches an edit that was
     * undone again: the net effect came back to the snapshot while somebody was
     * working in the record.
     *
     * <p><b>Answering {@code false} lets a deletion through</b>, so the absence
     * of any reconciliation is deliberately <em>not</em> that answer: with no
     * stored moment there has been no reconciliation yet (DEL-7.5) and the
     * decision rests on the snapshot comparison alone — which is what APL-3.3
     * did before D76, and which the deployment guide names as the window a
     * release leaves behind.
     */
    boolean observedChangedSinceLastReconciliation(
            DSLContext dsl, UUID flowId, String selection, SideLabel side, UUID pairId);

    /**
     * What a deployment that does not transfer deletions gets: nothing is
     * carried, and a record one side no longer serves leaves its fields
     * outstanding (APL-3.4).
     *
     * <p>Explicit rather than a null, and named at the call site, so "this
     * deployment does not carry deletions" is a decision somebody wrote down
     * rather than a field nobody set.
     */
    static DeletionTransfer none() {
        return new DeletionTransfer() {

            @Override
            public boolean enabledFor(JsonNode document) {
                return false;
            }

            @Override
            public boolean observedChangedSinceLastReconciliation(
                    DSLContext dsl, UUID flowId, String selection, SideLabel side, UUID pairId) {
                // Unreachable while `enabledFor` is false, and the safe answer
                // if it ever becomes reachable: disputed, so nothing is erased.
                return true;
            }
        };
    }
}
