package org.tasksyncronizer.core.deletions;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.tasksyncronizer.core.changeapplication.DeletionTransfer;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.InitialLoadBatchHandler;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * What this capability answers the applying half about a deletion it has found
 * (DEL-7, DEL-13, D76).
 *
 * <p>Two reads and no writes. The applying half owns the comparison, the write
 * and the pair's state; what it cannot answer is whether this flow carries
 * deletions at all, and whether a poll tick saw the surviving side change since
 * that side was last reconciled through — and both of those live here.
 */
public final class ReconciledDeletions implements DeletionTransfer {

    /**
     * The one scope every flow is reconciled under until {@code multi-scope}
     * makes scopes configurable (F16, D78).
     *
     * <p>{@code initial-load}'s constant rather than a second one of the same
     * value: {@code load_progress}, {@code watermark} and this capability's own
     * rows are keyed by the same scope name, and two spellings of "default"
     * would key them differently the day either changed.
     */
    public static final String DEFAULT_SCOPE = InitialLoadBatchHandler.DEFAULT_SCOPE;

    private final ReconciliationPassRepository passes;
    private final EntityPairRepository pairs;

    public ReconciledDeletions(ReconciliationPassRepository passes, EntityPairRepository pairs) {
        this.passes = Objects.requireNonNull(passes, "passes");
        this.pairs = Objects.requireNonNull(pairs, "pairs");
    }

    @Override
    public boolean enabledFor(JsonNode document) {
        return DeletionsSettings.from(document).transferDeletions();
    }

    /**
     * {@inheritDoc}
     *
     * <p>A comparison of two stored moments rather than a flag that is cleared:
     * quenched by the transfer of a change, the mark would mean "there is an
     * unsettled observed change", which almost restates the pair's own state and
     * is no answer at all to D76's question about the period <em>between</em>
     * reconciliations (CD-22).
     *
     * <p><b>No mark and no reconciliation both answer {@code false}, and they do
     * so for different reasons.</b> No mark is the ordinary case: no tick has
     * seen this side move since the pair last agreed. No stored reconciliation
     * is DEL-7.5 — there is no previous one to measure "since" against, the
     * decision rests on the snapshot comparison alone, and that is exactly what
     * APL-3.3 did before D76. Reading either as "disputed" would be the safer
     * answer in the abstract and the wrong one here: it would mean a flow's
     * first pass carried no deletion at all and every one of them waited for an
     * operator.
     */
    @Override
    public boolean observedChangedSinceLastReconciliation(
            DSLContext dsl, UUID flowId, String selection, SideLabel side, UUID pairId) {

        Optional<Instant> observed = pairs.observedChangeOn(dsl, pairId, side);
        if (observed.isEmpty()) {
            return false;
        }
        Optional<Instant> reconciled = passes.lastReconciled(dsl, flowId, selection, side, DEFAULT_SCOPE);
        return reconciled.isPresent() && observed.get().isAfter(reconciled.get());
    }
}
