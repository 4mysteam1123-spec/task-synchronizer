package org.tasksyncronizer.core.conflictresolution;

import org.jooq.DSLContext;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.StoredFlowConfig;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * What the immutability rule asks of the two stores it cannot reach from a
 * document (CR-10.1).
 *
 * <p><b>Takes the caller's {@link DSLContext} per call and holds none of its
 * own</b>, like {@link FlowConfigRepository} and every other reader of a flow's
 * rows. Not because of the advisory lock — the save path deliberately takes
 * none (D34), and that argument is about a different thing — but because the
 * save path validates <em>inside</em> its own transaction (D11): a read issued
 * on the pool there takes a second connection while the first is still held,
 * and at as many concurrent saves as the pool is wide every one of them waits
 * for a connection nobody will release. The dry validation the surface offers
 * (FAPI-13) stands on the same path and is called on every trial run, so the
 * number of callers competing for that pool is larger than it looks.
 *
 * <p>The second reason is plain correctness: the stored document this compares
 * against is the row the caller's transaction is about to replace, so reading
 * it on that transaction is the only reading that is about the same row.
 *
 * <p>Two reads and no cache. The answer is about the state a save is racing,
 * and a cached one would let a second save through on the strength of what the
 * first save saw.
 */
public final class StoredMasterFacts implements DeclaredMasterFacts {

    private final FlowConfigRepository configs;
    private final EntityPairRepository pairs;

    public StoredMasterFacts(FlowConfigRepository configs, EntityPairRepository pairs) {
        this.configs = Objects.requireNonNull(configs, "configs");
        this.pairs = Objects.requireNonNull(pairs, "pairs");
    }

    @Override
    public Facts of(DSLContext context, UUID flowId) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(flowId, "flowId");
        Optional<StoredFlowConfig> stored = configs.find(context, flowId);
        return new Facts(
                stored.map(StoredFlowConfig::document).flatMap(MasterSettings::from),
                pairs.existsForFlow(context, flowId));
    }
}
