package org.tasksyncronizer.core.pair;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.StoredFlowConfig;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentThreshold;
import org.tasksyncronizer.core.operatorconsole.IncidentDetail;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.orchestration.FlowJobHandler;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The {@code DEFERRED_TTL_EXPIRY} sweep: this flow's deferred pairs whose
 * oldest unresolved wait exceeded the flow's TTL move to {@code ERROR}, and
 * every operation they still have is closed as abandoned (D30, D12).
 *
 * <p>A flow job rather than a timer of this capability's own, because it
 * mutates {@code entity_pair} and therefore owes D34 the flow's advisory lock —
 * which is orchestration's to grant, and the reason this change carries a
 * modified requirement for it.
 *
 * <p>The TTL is read from the flow's own configuration document, from the one
 * section that declares it (D30). A flow that declares none is swept on
 * {@link DeferredWorkSettings#DEFAULTS} rather than not at all: a wait nothing
 * ever bounds would leave pairs stuck in {@code DEFERRED} with nobody learning
 * of it. A flow whose section is present but unreadable is swept on the
 * defaults too, for the same reason — the save path refuses such a document, so
 * one can only have been written around it, and refusing to sweep would punish
 * every pair of the flow for a bad edit by never expiring any of them.
 */
public final class DeferredTtlExpiryHandler implements FlowJobHandler {

    private static final Logger LOG = LoggerFactory.getLogger(DeferredTtlExpiryHandler.class);

    private final PairLifecycle lifecycle;
    private final FlowConfigRepository configs;
    private final IncidentIntake incidents;
    private final IncidentThreshold threshold;

    public DeferredTtlExpiryHandler(
            PairLifecycle lifecycle, FlowConfigRepository configs, IncidentIntake incidents) {
        this(lifecycle, configs, incidents, IncidentThreshold.none());
    }

    /**
     * With the incident threshold, which every job raising incidents evaluates
     * (OPS-11). This one raises {@code DEPENDENCY_TIMEOUT}, and a flow whose
     * every pair times out on the same missing dependency is stuck on one cause
     * exactly as one refused on every write is.
     */
    public DeferredTtlExpiryHandler(
            PairLifecycle lifecycle,
            FlowConfigRepository configs,
            IncidentIntake incidents,
            IncidentThreshold threshold) {
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
        this.configs = Objects.requireNonNull(configs, "configs");
        this.incidents = Objects.requireNonNull(incidents, "incidents");
        this.threshold = Objects.requireNonNull(threshold, "threshold");
    }

    @Override
    public void run(UUID flowId, DSLContext lockedContext) {
        Optional<JsonNode> document = configs.find(lockedContext, flowId)
                .map(StoredFlowConfig::document);
        DeferredWorkSettings settings = document
                .map(carried -> settingsOf(flowId, carried))
                .orElse(DeferredWorkSettings.DEFAULTS);
        for (ExpiredDeferral expired : lifecycle.expireDeferredPairs(
                lockedContext, flowId, settings.ttl())) {
            // One incident per dependency the wait named, and one with no
            // identifier where it named none. Not one incident carrying the
            // whole list: the cause detail is canonicalized and hashed into
            // `cause_fingerprint` (OPS-4), and the threshold groups by
            // (classifier, fingerprint) and counts distinct pairs — so a list
            // joined into one field gives every pair its own cause, and a
            // hundred pairs stuck on the same missing target read as a hundred
            // separate causes of one pair each. The threshold that exists to
            // catch exactly that then never fires, and `v_incidents_by_cause`
            // shows no spike.
            for (RaisedIncident incident : incidentsFor(expired, settings)) {
                incidents.raise(lockedContext, incident);
            }
        }
        // After this sweep's own work, as every job's threshold check is
        // (OPS-11). A flow with no document declares no threshold and so is
        // never stopped by one.
        document.ifPresent(carried -> threshold.enforce(flowId, carried, lockedContext));
    }

    /**
     * The D30 alert, as a stored incident rather than a log line (OPS-6.2).
     *
     * <p>Raised here and not where the wait was recorded: a wait is not news
     * when it starts, and the capability that recorded it has no way of knowing
     * that this flow's TTL later ran out. The dependency comes off the expiry's
     * own result, because by now the rows that named it are closed.
     *
     * <p>The pair names one side and not the other while its counterpart was
     * never created, which is the ordinary shape of a pair deferred out of
     * {@code PENDING} — left empty rather than filled, exactly as OPS-2.2
     * requires.
     */
    private static List<RaisedIncident> incidentsFor(
            ExpiredDeferral expired, DeferredWorkSettings settings) {

        if (expired.dependencies().isEmpty()) {
            return List.of(incidentFor(expired, settings, null));
        }
        // Sorted, so that the row an operator reads and the row the count is
        // taken over do not depend on the order `unresolvedFor` happened to
        // return; deduplicated for the same reason.
        return expired.dependencies().stream().distinct().sorted()
                .map(dependency -> incidentFor(expired, settings, dependency))
                .toList();
    }

    /**
     * @param dependency the one thing this wait was on, or null where the
     *                   expiry recorded none. Singular, as
     *                   {@code DetailField.IDENTIFIER} is defined to be — and
     *                   never an empty string, which is a value an operator
     *                   cannot search by and a fingerprint nothing else shares
     */
    private static RaisedIncident incidentFor(
            ExpiredDeferral expired, DeferredWorkSettings settings, String dependency) {

        EntityPairIdentity identity = expired.pair().identity();
        Map<String, String> detail = new LinkedHashMap<>();
        if (dependency != null) {
            detail.put("identifier", dependency);
        }
        // The TTL and not the moment this pair started waiting: `first_seen_at`
        // already carries the when, per row, whereas a timestamp inside the
        // detail is hashed into the cause fingerprint and would give every pair
        // a cause of its own — the same defect as a joined dependency list, and
        // one that would survive fixing that.
        detail.put("message", "the pair waited longer than this flow's deferred-work TTL of "
                + settings.ttl() + "; its operations were closed as abandoned and the pair moved to"
                + " ERROR (D30)");
        return new RaisedIncident(
                expired.pair().flowId(),
                identity.selection(),
                expired.pair().id(),
                null,
                identity.externalIdA(),
                identity.externalIdB(),
                null,
                null,
                IncidentDetail.of(IncidentClassifier.DEPENDENCY_TIMEOUT, detail),
                0L);
    }

    private static DeferredWorkSettings settingsOf(UUID flowId, JsonNode document) {
        try {
            return DeferredWorkSettings.from(document);
        } catch (RuntimeException e) {
            LOG.warn("Flow {} declares a deferred-work section the save path would have refused;"
                            + " sweeping on the defaults instead ({})", flowId, e.toString());
            return DeferredWorkSettings.DEFAULTS;
        }
    }
}
