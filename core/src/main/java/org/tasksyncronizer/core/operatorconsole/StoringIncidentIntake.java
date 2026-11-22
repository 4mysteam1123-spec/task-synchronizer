package org.tasksyncronizer.core.operatorconsole;

import org.jooq.DSLContext;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.flowconfig.StoredFlowConfig;

import java.time.Clock;
import java.util.Objects;
import java.util.Optional;

/**
 * The intake point itself: what every capability's incidents are stored by
 * (OPS-6).
 *
 * <p>It fills in the flow document version the incident was raised under rather
 * than making each raiser carry one. The version is what the pull compares
 * against (OPS-10), so it has to be the version the flow is actually running —
 * a fact of the flow row, read on the same locked connection the write goes on,
 * and not something five raisers each have to remember to thread through.
 */
public final class StoringIncidentIntake implements IncidentIntake {

    /**
     * A flow whose document was deleted under a running schedule declares no
     * addresses, and an incident about it is still worth storing: the row
     * carries the identifiers, and an operator searches by those.
     */
    private static final com.fasterxml.jackson.databind.JsonNode NO_DOCUMENT =
            JsonNodeFactory.instance.objectNode();

    private final SyncIncidentRepository incidents;
    private final FlowConfigRepository configs;
    private final IncidentMetrics metrics;
    private final Clock clock;

    public StoringIncidentIntake(
            SyncIncidentRepository incidents, FlowConfigRepository configs, Clock clock) {
        this(incidents, configs, IncidentMetrics.none(), clock);
    }

    /**
     * With the deployment's metrics pipeline (OPS-15).
     *
     * <p>Reported here rather than derived from the table, because the table
     * collapses repeats into one row — which is what makes it readable, and
     * exactly why a <em>rate</em> has to be measured where the firing happens.
     * The D30 alert on a wait past its TTL rides the same pipeline, from the
     * {@code DEPENDENCY_TIMEOUT} this stores (OPS-6.2), rather than from
     * whichever capability noticed first.
     */
    public StoringIncidentIntake(
            SyncIncidentRepository incidents,
            FlowConfigRepository configs,
            IncidentMetrics metrics,
            Clock clock) {
        this.incidents = Objects.requireNonNull(incidents, "incidents");
        this.configs = Objects.requireNonNull(configs, "configs");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public void raise(DSLContext lockedContext, RaisedIncident incident) {
        Objects.requireNonNull(lockedContext, "lockedContext");
        Objects.requireNonNull(incident, "incident");
        // One read of the flow's row for both facts, on the connection the write
        // goes on: the version the pull compares against (OPS-10), and the
        // addresses an operator opens (OPS-2). Rendered here, at the moment the
        // incident is raised, because the row is read under a failure and a
        // recomputed URL would put the lookup back on exactly that path.
        Optional<StoredFlowConfig> stored = configs.find(lockedContext, incident.flowId());
        long version = stored.map(StoredFlowConfig::version).orElse(0L);
        RecordUrls urls = stored.map(StoredFlowConfig::document)
                .map(RecordUrls::from)
                .orElseGet(() -> RecordUrls.from(NO_DOCUMENT));
        RaisedIncident located = incident.under(version).at(
                urls.of(SideLabel.A, incident.externalIdA()),
                urls.of(SideLabel.B, incident.externalIdB()));
        incidents.raise(lockedContext, located, clock.instant());
        metrics.raised(incident.flowId(), incident.classifier());
    }
}
