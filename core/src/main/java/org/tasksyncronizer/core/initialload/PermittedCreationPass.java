package org.tasksyncronizer.core.initialload;

import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.TransientConnectorException;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Creates the counterparts of pairs that carry the permit to create and name
 * no counterpart yet — wherever the permit came from (IL-21, PAIR-25, D149 as
 * amended by {@code create-permit}).
 *
 * <p>Three kinds of pair are waiting here, and none of them had anything else
 * that would create it once its record lay behind the watermark: a refusal a
 * retry has put back to work; a pair released from {@code SKIPPED} whose
 * creation did not happen in the delivery that released it (a transient
 * failure, a tick's deadline, an interruption); and a reservation that
 * outlived an interruption before its {@code create} was issued. The source
 * cursor is drained, so no page brings their records back, and the poll tick
 * reads only its overlap window.
 *
 * <p>What it takes is only what the permit names (PAIR-25): a pair in
 * {@code PENDING} naming one side, for which no {@code create} that could have
 * written has been issued. A reservation without the permit is the
 * uncertainty of IL-8.2 and is never created a second time.
 *
 * <p>The record is read <b>addressed</b>, by the identifier the pair names, and
 * handed to the one door there is for a record whose pair exists (D135,
 * {@link LoadMatcher#accept}) — which takes the permit away before issuing
 * {@code create}. It raises nothing of its own: what a creation reports —
 * refused, or an outcome nobody named — the creation path raises, holding its
 * own incident channel.
 *
 * <p>A pair whose source record could not be read is <b>not charged</b> to the
 * batch's budget, and goes to the back of the next selection. Nothing was done
 * for it; charged, a few hundred such pairs — records of a deleted TFS team
 * project (TFS-21) — spent every batch's whole budget on reads that conclude
 * nothing, and the rest of the load, every later selection and the link phase
 * never ran. What bounds their reads instead is the selection's own limit: one
 * budget's worth of rows per batch, at most.
 */
public final class PermittedCreationPass implements PermittedCreations {

    private static final Logger LOG = LoggerFactory.getLogger(PermittedCreationPass.class);

    private final FlowConfigRepository configs;
    private final Connectors connectors;
    private final EntityPairRepository pairs;
    private final PairLifecycle lifecycle;
    private final LoadMatcher matcher;
    private final Clock clock;

    public PermittedCreationPass(
            FlowConfigRepository configs,
            Connectors connectors,
            EntityPairRepository pairs,
            PairLifecycle lifecycle,
            LoadMatcher matcher,
            Clock clock) {
        this.configs = Objects.requireNonNull(configs, "configs");
        this.connectors = Objects.requireNonNull(connectors, "connectors");
        this.pairs = Objects.requireNonNull(pairs, "pairs");
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
        this.matcher = Objects.requireNonNull(matcher, "matcher");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public int create(UUID flowId, String selection, int budget, Instant deadline, DSLContext lockedContext) {
        if (budget <= 0) {
            return 0;
        }
        List<EntityPair> waiting = pairs.awaitingPermittedCreation(lockedContext, flowId, selection, budget);
        if (waiting.isEmpty()) {
            return 0;
        }
        FlowConfigEnvelope envelope = FlowConfigEnvelope.of(configs.find(lockedContext, flowId)
                .orElseThrow(() -> new IllegalStateException("Flow " + flowId + " has no configuration"))
                .document());

        int worked = 0;
        int created = 0;
        for (EntityPair pair : waiting) {
            if (!clock.instant().isBefore(deadline)) {
                break;
            }
            Outcome outcome = createOne(pair, envelope, lockedContext);
            if (outcome != Outcome.UNREAD) {
                worked++;
            }
            if (outcome == Outcome.CREATED) {
                created++;
            }
        }
        if (created > 0) {
            // Something was written to an external system, so a line at INFO
            // (see "Logging" in AGENTS.md): these are records whose creation
            // was owed and that nothing else would have reached.
            LOG.info("Flow {} selection {}: created {} counterpart(s) of pairs permitted to be created"
                            + " (refused and retried, released from a skip rule, or interrupted before"
                            + " their create)", flowId, selection, created);
        }
        return worked;
    }

    private enum Outcome { CREATED, WORKED, UNREAD }

    private Outcome createOne(EntityPair pair, FlowConfigEnvelope envelope, DSLContext lockedContext) {
        SideLabel source = pair.identity().idOn(SideLabel.A) != null ? SideLabel.A : SideLabel.B;
        String sourceId = pair.identity().idOn(source);
        Connector connector = connectors.forSide(envelope, source);

        Optional<ExternalEntity> read;
        try {
            read = connector.get(sourceId);
        } catch (TransientConnectorException e) {
            // Nothing was done, and a retry may well mend it: the batch's
            // tiers (D35), exactly as the resume pass leaves one.
            throw e;
        } catch (RuntimeException e) {
            // A refusal is a signal and never a verdict (CONN-23): under the
            // same status both systems answer "not yours to see". The pair
            // keeps its permit and is asked again by a later batch — after the
            // pairs it would otherwise keep waiting behind it.
            pairs.recordRetryUnread(lockedContext, pair.id(), clock.instant());
            LOG.warn("Flow {}: the source record '{}' of a pair permitted to be created could not be read"
                            + " ({}); its pair stays waiting", pair.flowId(), sourceId,
                    e.getClass().getSimpleName(), e);
            return Outcome.UNREAD;
        }
        if (read.isEmpty() || read.get().deleted()) {
            // Nothing was created — the permit says so — so a released pair
            // leaves no record behind that nothing names (PAIR-23.3), unlike a
            // pair whose create may have written (DEL-14).
            lifecycle.releaseReservation(lockedContext, pair.id());
            LOG.info("Flow {}: the source record '{}' of a pair permitted to be created is gone; its"
                    + " reservation is released", pair.flowId(), sourceId);
            return Outcome.WORKED;
        }
        // The one door (D135): it finds this very pair in PENDING with the
        // permit, and creates onto it.
        return matcher.accept(
                new LoadedRecord(pair.flowId(), pair.identity().selection(), source, read.get()),
                lockedContext) ? Outcome.CREATED : Outcome.WORKED;
    }
}
