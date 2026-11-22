package org.tasksyncronizer.core.activation;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.attachments.AttachmentSettings;
import org.tasksyncronizer.core.comments.CommentSettings;
import org.tasksyncronizer.core.comments.CommentTransferSettings;
import org.tasksyncronizer.core.attachments.AttachmentTransferSettings;
import org.tasksyncronizer.core.deletions.DeletionsSettings;
import org.tasksyncronizer.core.deletions.ReconciliationSettings;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.flowconfig.StoredFlowConfig;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.orchestration.FlowJobKind;
import org.tasksyncronizer.core.orchestration.FlowJobScheduler;
import org.tasksyncronizer.core.pair.DeferredWorkSettings;

import java.time.Duration;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * How a configured flow starts and stops doing work (F1, F12, D33).
 *
 * <p>Every job kind in the platform ships registered and unscheduled, and
 * nothing anywhere called {@link FlowJobScheduler#schedule} before this class:
 * a deployed service could not be made to load anything, by any supported
 * means. This is the missing first step, and it is the only place that decides
 * which of a flow's job kinds are scheduled at all.
 *
 * <p><b>An entry point, not a surface.</b> How a person supplies a flow id is
 * {@code flow-admin-api}'s, which puts its HTTP resources <em>in front of</em>
 * this bean rather than around it.
 *
 * <p><b>It takes no document and creates no flow row.</b> Both belong to that
 * surface (FAPI-2, FAPI-3), and the reason is not tidiness: an activation that
 * accepted a document could activate a flow with one document while storing
 * another, and nothing would ever observe the difference. What activation reads
 * is what the flow will actually run on.
 *
 * <p><b>Takes no flow advisory lock, deliberately.</b> It mutates no
 * {@code entity_pair} row, and the lock is held for a whole job's duration, so
 * an activation that took it would queue behind that flow's running batch —
 * minutes, for a backfill. This mirrors the exception the configuration save
 * path already carries, and is guarded the same way, by a test
 * ({@code ActivationTakesNoFlowLockTest}), because "make it consistent with the
 * locking rule" is exactly the well-meant change that would break it.
 */
public final class FlowActivation {

    private static final Logger LOG = LoggerFactory.getLogger(FlowActivation.class);

    /**
     * The job kinds <em>every</em> activated flow gets.
     *
     * <p>Exactly those whose handler performs work today. {@code POLL_MERGE_TICK}
     * joined them when {@code change-detection} filled its body (CD-6.3): until
     * then it was registered as a skeleton owning no polling logic, and
     * scheduling it would have taken the flow's advisory lock on every tick to do
     * nothing, in direct competition with the backfill that needs it (D34).
     * {@code REVISION_REPLAY} and {@code CROSS_FLOW_RECOMPUTE} still have no
     * handler at all.
     *
     * <p>Expressed once, here, so the change that gives a kind a body adds one
     * entry and the test below catches the omission.
     */
    private static final Set<FlowJobKind> UNCONDITIONAL_KINDS = Set.of(
            FlowJobKind.INITIAL_LOAD, FlowJobKind.DEFERRED_TTL_EXPIRY, FlowJobKind.POLL_MERGE_TICK);

    /**
     * What this flow's document says it is scheduled to do (FA-3).
     *
     * <p><b>Two conditions, and neither stands in for the other.</b> A kind is
     * scheduled when its handler does work today <em>and</em> — where the kind
     * belongs to a capability a flow declares — when this flow declared it: what
     * a deployment has a handler for says nothing about what a flow asked for,
     * and a declaration says nothing about whether the kind has a working
     * handler. So the answer is computed per flow rather than being a constant,
     * and two flows of one deployment legitimately have different schedules.
     *
     * <p>The first such kind is the reconciliation pass (DEL-13). The rule is
     * written as a rule rather than as that one case because the next one
     * arrives on the same ground: a flow that did not declare a capability pays
     * for it neither in its advisory lock nor in reads of its external systems,
     * and a capability whose mistakes cannot be undone does not start working on
     * the strength of having been deployed.
     *
     * @param document the flow's <em>stored</em> document — the one it will
     *                 actually run on (FA-1)
     */
    public static Set<FlowJobKind> scheduledKindsFor(JsonNode document) {
        Objects.requireNonNull(document, "document");
        Set<FlowJobKind> kinds = EnumSet.copyOf(UNCONDITIONAL_KINDS);
        if (DeletionsSettings.from(document).transferDeletions()) {
            kinds.add(FlowJobKind.RECONCILIATION_PASS);
        }
        if (AttachmentSettings.from(document).transferAttachments()) {
            kinds.add(FlowJobKind.ATTACHMENT_TRANSFER);
        }
        if (CommentSettings.from(document).transferComments()) {
            kinds.add(FlowJobKind.COMMENT_TRANSFER);
        }
        return Set.copyOf(kinds);
    }

    private final DSLContext dsl;
    private final FlowConfigRepository configs;
    private final FlowJobScheduler scheduler;
    private final Connectors connectors;
    private final Duration initialLoadInterval;
    private final Duration pollInterval;
    private final Duration reconciliationInterval;
    private final Duration attachmentInterval;
    private final Duration commentInterval;
    private final FlowDeactivationListener onDeactivated;

    /**
     * @param initialLoadInterval how often a flow's backfill takes its lock.
     *                            Passed in rather than chosen here: no
     *                            configuration section declares it, because how
     *                            often a backfill runs is a deployment
     *                            throughput question and not an analyst's — but
     *                            a value invented at the activation site would
     *                            be a setting nobody can find
     * @param pollInterval        how often a flow's steady-state poll takes its
     *                            lock (D60, CD-13). A deployment property for
     *                            the same reason and beside the same one: this
     *                            capability's flow section deliberately declares
     *                            no interval key and refuses a document
     *                            carrying one, so that the question has one
     *                            answer rather than two. What a flow does
     *                            declare — its Δ and its propagation target — is
     *                            read by the cycle and by observability, not
     *                            here
     */
    public FlowActivation(
            DSLContext dsl,
            FlowConfigRepository configs,
            FlowJobScheduler scheduler,
            Connectors connectors,
            Duration initialLoadInterval,
            Duration pollInterval) {
        this(dsl, configs, scheduler, connectors, initialLoadInterval, pollInterval,
                FlowDeactivationListener.none());
    }

    /**
     * @param onDeactivated told when a flow stops, so this process can let go of
     *                      what it holds on that flow's behalf — today its
     *                      per-flow meters, which a gauge would otherwise
     *                      re-read at every scrape for ever
     */
    public FlowActivation(
            DSLContext dsl,
            FlowConfigRepository configs,
            FlowJobScheduler scheduler,
            Connectors connectors,
            Duration initialLoadInterval,
            Duration pollInterval,
            FlowDeactivationListener onDeactivated) {
        this(dsl, configs, scheduler, connectors, initialLoadInterval, pollInterval,
                ReconciliationSettings.DEFAULTS.interval(), AttachmentTransferSettings.DEFAULTS.interval(),
                onDeactivated);
    }

    /**
     * Without an interval for the comment job — which is then its default, a
     * tick every five minutes, the same as the attachment job's.
     */
    public FlowActivation(
            DSLContext dsl,
            FlowConfigRepository configs,
            FlowJobScheduler scheduler,
            Connectors connectors,
            Duration initialLoadInterval,
            Duration pollInterval,
            Duration reconciliationInterval,
            Duration attachmentInterval,
            FlowDeactivationListener onDeactivated) {
        this(dsl, configs, scheduler, connectors, initialLoadInterval, pollInterval,
                reconciliationInterval, attachmentInterval, CommentTransferSettings.DEFAULTS.interval(),
                onDeactivated);
    }

    /**
     * @param reconciliationInterval how often a flow that declares the transfer
     *                               of deletions reconciles its sides against
     *                               its pairs (DEL-6). A deployment property for
     *                               the reason the two above it are, and with a
     *                               consequence of its own that no setting can
     *                               remove: deletions are observed at this
     *                               rhythm while field changes are observed at
     *                               the poll interval's, so a deletion is an
     *                               order of magnitude likelier to meet an
     *                               independent edit (D75)
     * @param attachmentInterval     how often a flow that declares the transfer
     *                               of attachments looks for bytes to carry
     *                               (LINK-31). A deployment property for the
     *                               same reason: it is a question about how much
     *                               these nodes are willing to move and spill
     *                               onto their own disk, not about what the flow
     *                               synchronizes
     * @param commentInterval        how often a flow that declares the transfer
     *                               of comments looks for comments to carry
     *                               (CMT-4). A deployment property for the same
     *                               reason: a look is an external call per
     *                               pair-side, so this is a question about how
     *                               hard these nodes read the external systems
     */
    public FlowActivation(
            DSLContext dsl,
            FlowConfigRepository configs,
            FlowJobScheduler scheduler,
            Connectors connectors,
            Duration initialLoadInterval,
            Duration pollInterval,
            Duration reconciliationInterval,
            Duration attachmentInterval,
            Duration commentInterval,
            FlowDeactivationListener onDeactivated) {
        this.dsl = Objects.requireNonNull(dsl, "dsl");
        this.configs = Objects.requireNonNull(configs, "configs");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.connectors = Objects.requireNonNull(connectors, "connectors");
        this.initialLoadInterval = requirePositive(initialLoadInterval, "initialLoadInterval");
        this.pollInterval = requirePositive(pollInterval, "pollInterval");
        this.reconciliationInterval = requirePositive(reconciliationInterval, "reconciliationInterval");
        this.attachmentInterval = requirePositive(attachmentInterval, "attachmentInterval");
        this.commentInterval = requirePositive(commentInterval, "commentInterval");
        this.onDeactivated = Objects.requireNonNull(onDeactivated, "onDeactivated");
    }

    private static Duration requirePositive(Duration value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive: " + value);
        }
        return value;
    }

    /**
     * Makes {@code flowId} a flow that is doing work: read, resolve, check,
     * schedule — in that order, and the order is the point.
     *
     * <ol>
     *   <li><b>Read</b> the flow's stored document, and stop if the flow does
     *       not exist or has never been configured (FA-1.4, FA-1.5).</li>
     *   <li><b>Resolve</b> both sides' connector names against what this
     *       deployment serves, and stop if either is unserved.</li>
     *   <li><b>Check access</b> to each side's external system (CONN-22), and
     *       stop if either did not answer or did not accept its credentials.</li>
     *   <li><b>Schedule</b> — only then.</li>
     * </ol>
     *
     * <p><b>Nothing here writes.</b> That is what makes the ordering above
     * uninteresting to a crash: a failure at any step leaves the flow exactly as
     * it was — configured, unscheduled, doing nothing — which is the state
     * re-activation repairs. The document was written by the save path before
     * this was ever called, and validated there (D11), so a document that
     * cannot be honored never reaches this method at all.
     *
     * <p>An unreachable system <b>refuses</b> the activation rather than being
     * skipped. It is the same trade as an unserved connector: a flow whose
     * system cannot be reached is not a flow that is working, and re-running
     * activation is already the documented answer to any partial failure. The
     * price is stated rather than discovered — re-activating a configured flow
     * is unavailable while its external system is down or its credentials are
     * rejected. The access check is also the <b>only</b> reason activation
     * reaches outside the process at all: no schema is read, so a document
     * naming a native field neither system has is stored and scheduled, and that
     * name is checked by the first write that uses it (FA-9.6).
     *
     * <p>Deliberately <b>not</b> one transaction: {@link FlowJobScheduler}
     * writes through its own connection, and wrapping a db-scheduler write in a
     * caller's transaction is how you get a schedule row nobody can see.
     * Idempotence covers the gap instead — {@code schedule} is insert-or-
     * reschedule — so running activation again is a legitimate answer to any
     * partial failure, including one caused by a crash.
     */
    public FlowActivationResult activate(UUID flowId) {
        Objects.requireNonNull(flowId, "flowId");

        StoredFlowConfig stored = configs.find(dsl, flowId).orElse(null);
        if (stored == null) {
            // Two different refusals behind one empty Optional: a flow row that
            // is not there at all, and one that is there carrying no document.
            // They are told apart by the version, which every existing flow has
            // — an unconfigured one sits at 0.
            if (configs.versionOf(dsl, flowId).isPresent()) {
                LOG.error("Refusing to activate flow {}: it has no stored configuration", flowId);
                return new FlowActivationResult.NotConfigured(flowId);
            }
            LOG.error("Refusing to activate flow {}: no such flow", flowId);
            return new FlowActivationResult.UnknownFlow(flowId);
        }
        JsonNode document = stored.document();

        for (SideLabel side : SideLabel.values()) {
            String connector = declaredConnectorOf(document, side);
            // A stored document that declares no connector for a side is one
            // the save path let through, which it does not: the envelope's own
            // rule requires both. Left as a skip rather than a raise because
            // this method's contract is "activate what is stored", and a
            // document reaching here without a side is the save path's defect
            // to answer for, not a flow state to fail on.
            if (connector != null && connectors.byName(connector).isEmpty()) {
                LOG.error("Refusing to activate flow {}: side {} names connector '{}', which this"
                        + " deployment does not serve", flowId, side, connector);
                return new FlowActivationResult.UnservedConnector(side, connector);
            }
        }

        for (SideLabel side : SideLabel.values()) {
            FlowActivationResult refusal = checkAccess(flowId, document, side);
            if (refusal != null) {
                return refusal;
            }
        }

        schedule(flowId, document);
        return new FlowActivationResult.Activated(stored.version(), scheduledKindsFor(document));
    }

    /**
     * Asks one side's external system whether it answers and accepts this
     * connector's credentials (CONN-22).
     *
     * <p>Once per side, whatever the document declares: {@code checkAccess}
     * takes no selection, so the number of selections a flow configures does
     * not multiply the cost.
     *
     * @return the refusal to return to the caller, or {@code null} to carry on.
     *         A side whose connector the document does not declare is left to
     *         the save path, which names the envelope rule that was broken; a
     *         connector this deployment does not serve was already refused above
     */
    private FlowActivationResult checkAccess(UUID flowId, JsonNode document, SideLabel side) {
        String name = declaredConnectorOf(document, side);
        if (name == null) {
            return null;
        }
        // Raises rather than carrying on. The loop above already returned
        // UnservedConnector for every declared name this deployment does not
        // serve, so this cannot happen — and the point of saying so here is
        // what a later edit to that loop would otherwise do: relax it into a
        // warning for one side, and a `return null` here would turn an
        // unserved connector into "the access check passed", which is the
        // opposite of what FA-9 asks of this method. There is no reading of
        // this method under which skipping the check is the right answer.
        Connector connector = connectors.byName(name).orElseThrow(() -> new IllegalStateException(
                "Flow " + flowId + " side " + side + " names connector '" + name + "', which this"
                        + " deployment does not serve — activation must have refused it already"));
        try {
            connector.checkAccess();
            return null;
        } catch (ConnectorException e) {
            // This type and no wider. SystemUnavailable's whole meaning to an
            // operator is "the system could not be reached, or would not have
            // us — try again in a minute", and that is the one advice a defect
            // never answers to: an NPE or an IllegalStateException out of a
            // misconfigured connector bean would be retried forever under a
            // message naming the external system, and the actual fault would
            // never surface as one. Everything a connector raises about its
            // external system is a ConnectorException by contract, transient
            // ones included.
            LOG.error("Refusing to activate flow {}: side {} (connector '{}') did not grant access",
                    flowId, side, name, e);
            // The exception's type and nothing of its text. A connector builds
            // that text out of what its client library threw, and that is a
            // string the external system chose: a request URI with its query,
            // a rendering of the request, a sign-in page served to an
            // unauthenticated call. This result is carried into an HTTP
            // response body by flow-admin-api, and the core is a component the
            // platform states carries no secret (N10, D90-D91) — so what the
            // system said stays in the log line above, which has the whole
            // exception and the flow, side and connector to find it by.
            return new FlowActivationResult.SystemUnavailable(side, name, e.getClass().getSimpleName());
        }
    }

    /**
     * Stops {@code flowId} doing work, and forgets nothing about it: its
     * configuration document, its load progress and its {@code entity_pair} rows
     * are left exactly as they are, so activating it again resumes rather than
     * restarts.
     *
     * <p>Every kind is unscheduled, not only the ones this flow's document asked
     * for ({@link #scheduledKindsFor}): a flow
     * scheduled by an older version of this class, or by hand, must still come
     * to a stop. Unscheduling a kind that is not scheduled is a no-op.
     *
     * <p>Safe against a job of this flow that is executing right now — the
     * scheduler removes the row and the execution in flight completes under its
     * lock and finds nothing to reschedule. Deactivating a flow cannot be
     * conditional on catching it between ticks (F12).
     *
     * <p>What it does forget is what <em>this process</em> was holding on the
     * flow's behalf, through {@link FlowDeactivationListener}: today its
     * per-flow meters. A gauge re-reads its holder at every scrape, so a
     * stopped flow left registered would publish a staleness that grows for
     * ever — the very reading the platform asks operators to alert on.
     */
    public void deactivate(UUID flowId) {
        Objects.requireNonNull(flowId, "flowId");
        for (FlowJobKind kind : FlowJobKind.values()) {
            scheduler.unschedule(flowId, kind);
        }
        // After the unscheduling and never before: what this releases is
        // process-local state kept on behalf of a running flow, and releasing
        // it while a tick could still refresh it would leave it behind again.
        onDeactivated.flowDeactivated(flowId);
        LOG.info("Flow {} deactivated: no job of it is scheduled, and its configuration, load progress"
                + " and pairs are untouched", flowId);
    }

    private void schedule(UUID flowId, JsonNode document) {
        // The section already declares this, is validated and has its own
        // default; picking an interval here would be a second answer to a
        // question the configuration has already answered (D30).
        Duration sweepInterval = DeferredWorkSettings.from(document).sweepInterval();

        Set<FlowJobKind> kinds = scheduledKindsFor(document);
        for (FlowJobKind kind : EnumSet.copyOf(kinds)) {
            scheduler.schedule(flowId, kind, switch (kind) {
                case INITIAL_LOAD -> initialLoadInterval;
                case DEFERRED_TTL_EXPIRY -> sweepInterval;
                case POLL_MERGE_TICK -> pollInterval;
                case RECONCILIATION_PASS -> reconciliationInterval;
                case ATTACHMENT_TRANSFER -> attachmentInterval;
                case COMMENT_TRANSFER -> commentInterval;
                default -> throw new IllegalStateException(
                        "No interval is declared for " + kind + "; a kind that scheduledKindsFor can"
                                + " return owes one, from the flow's configuration where a section"
                                + " declares it and from a documented deployment setting otherwise");
            });
        }
        LOG.info("Flow {} activated: {} (of {}) scheduled — {} every {}, {} every {}, {} every {}{}",
                flowId, kinds.size(), FlowJobKind.values().length,
                FlowJobKind.INITIAL_LOAD, initialLoadInterval,
                FlowJobKind.DEFERRED_TTL_EXPIRY, sweepInterval,
                FlowJobKind.POLL_MERGE_TICK, pollInterval,
                kinds.contains(FlowJobKind.RECONCILIATION_PASS)
                        ? ", " + FlowJobKind.RECONCILIATION_PASS + " every " + reconciliationInterval
                        : ", and no " + FlowJobKind.RECONCILIATION_PASS
                                + " — this flow declares no deletion transfer");
    }

    /**
     * The connector a side declares, read straight from the document rather than
     * through {@link FlowConfigEnvelope}: the envelope refuses to be built from
     * a structurally broken document, and this method's job is to name what is
     * wrong rather than to fail alongside it.
     *
     * @return the declared name, or {@code null} if the document does not
     * declare one for this side
     */
    private static String declaredConnectorOf(JsonNode document, SideLabel side) {
        JsonNode connector = document.path("sides").path(side.name()).path("connector");
        return connector.isTextual() ? connector.asText() : null;
    }
}
