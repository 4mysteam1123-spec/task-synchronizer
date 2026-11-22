package org.tasksyncronizer.core.operatorconsole;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * {@link IncidentThreshold} counted over a flow's open causes.
 *
 * <p><b>One number, two failures.</b> Counted only within a tick, a threshold
 * catches an explosion — one typo, thousands of records at once — and misses a
 * trickle: five pairs a tick against a hundred never stops a flow, while a day
 * of it collects thousands of stuck pairs behind a single incident row that does
 * not even stand out in a list. Counted over the flow's <em>open</em> incidents
 * it catches both, because a burst is immediately visible in the same total, and
 * it resets itself when the cause closes, so nothing has to zero it.
 *
 * <p><b>Distinct pairs, per cause.</b> A cause is one row per pair (OPS-4.2), so
 * counting rows and counting pairs are the same count here — and it is pairs
 * that the number means, which is what makes it comparable across causes.
 *
 * <p><b>Evaluated in every job that raises incidents</b>, each under its own
 * advisory lock. Only in the poll tick it would not do the job it exists for:
 * the explosion — a refusal repeating on every record — happens in the backfill,
 * and the backfill holds the lock for whole batches, so the poll would not get
 * it for a long time and the flow would go on burning records exactly as the
 * threshold exists to stop.
 */
public final class OpenCauseThreshold implements IncidentThreshold {

    private static final Logger LOG = LoggerFactory.getLogger(OpenCauseThreshold.class);

    private final SyncIncidentRepository incidents;
    private final FlowStopping stopping;
    private final IncidentMetrics metrics;
    private final Clock clock;

    public OpenCauseThreshold(
            SyncIncidentRepository incidents, FlowStopping stopping, Clock clock) {
        this(incidents, stopping, IncidentMetrics.none(), clock);
    }

    /** With the deployment's metrics pipeline, which publishes the number (OPS-15). */
    public OpenCauseThreshold(
            SyncIncidentRepository incidents,
            FlowStopping stopping,
            IncidentMetrics metrics,
            Clock clock) {
        this.incidents = Objects.requireNonNull(incidents, "incidents");
        this.stopping = Objects.requireNonNull(stopping, "stopping");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Stops {@code flowId} if it has passed what its document allows.
     *
     * <p><b>A flow that declares no threshold is never stopped by this — not by
     * a count and not by a flow-level incident.</b> The two requirements read
     * together that way and only that way: OPS-11.2 says the absence of the
     * section means the absence of a threshold, on the ground that a version
     * upgrade must not by itself start stopping flows, and OPS-11.3's "whatever
     * the threshold's value" is about the value of a threshold that was
     * declared. Read the other way, an upgrade would stop every flow whose
     * integration account happens to be short of a right — which is the outcome
     * OPS-11.2 exists to forbid.
     *
     * @param document the flow's stored document, as the job read it — never a
     *                 second read of its own, which could return a newer version
     *                 than the job is running under
     */
    @Override
    public void enforce(UUID flowId, JsonNode document, DSLContext lockedContext) {
        Objects.requireNonNull(lockedContext, "lockedContext");
        Optional<IncidentThresholdSettings> declared = IncidentThresholdSettings.from(document);
        if (declared.isEmpty()) {
            return;
        }

        // A refusal that touched no record at all: rights on an enumeration, a
        // spent call budget, a credential refused. There is nothing to count and
        // nothing to gain by repeating, so it stops the flow at once — and
        // without this the threshold would never fire for it, since it counts
        // pairs and this has none (OPS-3, OPS-11.3).
        Optional<SyncIncident> flowLevel = incidents.oldestOpenFlowLevel(lockedContext, flowId);
        if (flowLevel.isPresent()) {
            stop(flowId, "the flow is stopped by an incident that belongs to no record: "
                    + flowLevel.get().classifier() + " " + flowLevel.get().detail().canonicalJson()
                    + ". There is nothing to count and nothing to be gained by repeating it"
                    + " (OPS-11.3)", lockedContext);
            return;
        }

        int allowed = declared.get().pairsPerCause();
        Optional<SyncIncidentRepository.OpenCause> worst =
                incidents.worstOpenCause(lockedContext, flowId);
        // Published whether or not it trips: an operator watching a number climb
        // towards a threshold can act before it is reached, which is the whole
        // difference between an alert and a post-mortem (N9).
        metrics.worstOpenCause(flowId, worst.map(SyncIncidentRepository.OpenCause::pairs).orElse(0));
        worst.filter(cause -> cause.pairs() > allowed)
                .ifPresent(cause -> stop(flowId,
                        "the flow is stopped because one cause holds more records than it allows: "
                                + cause.classifier() + " on " + cause.pairs() + " pairs, against a"
                                + " threshold of " + allowed + " (OPS-11). Later ticks break on the"
                                + " same thing, so repeating costs the external system and tells"
                                + " nobody anything new", lockedContext));
    }

    private void stop(UUID flowId, String reason, DSLContext lockedContext) {
        LOG.warn("Flow {} stopped by the platform at {}: {}", flowId, clock.instant(), reason);
        stopping.stop(flowId, reason, lockedContext);
    }
}
