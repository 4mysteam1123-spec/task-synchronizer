package org.tasksyncronizer.core.changedetection;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.changeapplication.DeletionTransfer;
import org.tasksyncronizer.core.changeapplication.DetectedChangeApplier;
import org.tasksyncronizer.core.comments.CommentIntake;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.connector.PermissionDeniedException;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.connector.TransientConnectorException;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.LinkAttacher;
import org.tasksyncronizer.core.initialload.LoadCounterpartCreator;
import org.tasksyncronizer.core.initialload.LoadMatcher;
import org.tasksyncronizer.core.initialload.LoadProgressRepository;
import org.tasksyncronizer.core.initialload.LoadedRecordSink;
import org.tasksyncronizer.core.initialload.RevisionReplayProgressRepository;
import org.tasksyncronizer.core.links.LinkAttachmentRepository;
import org.tasksyncronizer.core.links.LinkResolver;
import org.tasksyncronizer.core.links.PendingOperations;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.IncidentThreshold;
import org.tasksyncronizer.core.operatorconsole.PairIncidentClosing;
import org.tasksyncronizer.core.operatorconsole.Resolution;
import org.tasksyncronizer.core.operatorconsole.ResolutionRepository;
import org.tasksyncronizer.core.operatorconsole.StoredIncidentReview;
import org.tasksyncronizer.core.operatorconsole.StoringIncidentIntake;
import org.tasksyncronizer.core.operatorconsole.SyncIncident;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.pair.DeferredOperations;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.MutableClock;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * CD-23: the tick carries out the re-reads a verdict owed (D150) — addressed,
 * handed to the same entry a record of the window reaches, in a budget of its
 * own, and settled by an answer rather than by an attempt.
 *
 * <p>The whole cycle and the real applier, because every claim here is about
 * what a record behind the cursor becomes once a verdict owes it a read: issue
 * #92 measured that before this change it became nothing at all.
 */
class PollCycleRereadsWhatIsOwedTest extends AbstractChangeDetectionPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-26T12:00:00Z");
    private static final Instant LATER = NOON.plus(Duration.ofDays(10));

    private final MutableClock clock = new MutableClock(NOON);
    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final PairLifecycle lifecycle = new PairLifecycle(clock, DeferredOperations.unavailable());
    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final ResolutionRepository resolutions = new ResolutionRepository();
    private final IncidentIntake intake = new StoringIncidentIntake(incidents, configs, clock);

    private final InMemoryConnector own = InMemoryConnector.builder().build();
    private final InMemoryConnector external = InMemoryConnector.builder().build();

    @Test
    @DisplayName("CD-23.1, OPS-10.8: a fix reaches a record behind the window, and its incident closes in that tick")
    void aFixReachesARecordBehindTheWindow() {
        UUID flowId = flow(ENUM_MAP_WITHOUT_BLOCKED);
        UUID pairId = unmappedBehindTheWindow(flowId);

        saveDocument(flowId, ENUM_MAP_WITH_BLOCKED);
        tick(flowId);

        assertThat(own.get(ownIdOf(pairId)).orElseThrow().nativePayload().get("phase").asText())
                .as("the value the dictionary now resolves travelled, from a record no listing delivers")
                .isEqualTo("blocked");
        assertThat(incidents.open(dsl(), flowId))
                .as("closed by the pass that carried the pair through, in the tick that read it (OPS-9.4)")
                .isEmpty();
        assertThat(pairs.rereadOwed(dsl(), pairId, SideLabel.B)).isEmpty();
    }

    @Test
    @DisplayName("CD-23.2: the cause is alive — the incident stays open and counts, the debt is settled")
    void aLiveCauseIsCountedAndTheDebtSettled() {
        UUID flowId = flow(ENUM_MAP_WITHOUT_BLOCKED);
        UUID pairId = unmappedBehindTheWindow(flowId);
        SyncIncident before = incidents.openForPair(dsl(), pairId).get(0);

        resolutions.accept(dsl(), Resolution.retryCause(before.id(), flowId, "operator"), clock.instant());
        tick(flowId);

        SyncIncident after = incidents.find(dsl(), before.id()).orElseThrow();
        assertThat(after.open()).isTrue();
        assertThat(after.occurrences()).isGreaterThan(before.occurrences());
        assertThat(pairs.rereadOwed(dsl(), pairId, SideLabel.B))
                .as("the question was answered; a new decision owes it again")
                .isEmpty();
    }

    @Test
    @DisplayName("CD-23.3: no more re-reads than the budget, oldest first, and the poll is not starved")
    void theBudgetBoundsTheRereads() {
        UUID flowId = flow(ENUM_MAP_WITH_BLOCKED);
        List<UUID> owed = List.of(synced(flowId, "EXT-1"), synced(flowId, "EXT-2"), synced(flowId, "EXT-3"));
        leaveBehindTheWindow(flowId);
        for (UUID pair : owed) {
            lifecycle.oweReread(dsl(), flowId, List.of(pair), SideLabel.B);
            clock.advance(Duration.ofMinutes(1));
        }
        external.seed("EXT-NEW", clock.instant(), payload("a new one", "open"));

        tick(flowId, new PollBudget(100, 100, 100, 100, 100, 2, Duration.ofHours(1)));

        assertThat(owed).extracting(pair -> pairs.rereadOwed(dsl(), pair, SideLabel.B).isPresent())
                .containsExactly(false, false, true);
        assertThat(pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-NEW"))
                .as("the record budget is the poll's own; re-reads never spend it")
                .isPresent();
    }

    @Test
    @DisplayName("CD-23.4, PAIR-26.3: a transient refusal keeps the debt and raises nothing; the rest go on")
    void aTransientRefusalKeepsTheDebt() {
        UUID flowId = flow(ENUM_MAP_WITH_BLOCKED);
        UUID refused = synced(flowId, "EXT-1");
        UUID served = synced(flowId, "EXT-2");
        leaveBehindTheWindow(flowId);
        lifecycle.oweReread(dsl(), flowId, List.of(refused, served), SideLabel.B);
        Instant owedAt = clock.instant();
        external.refuseReadOf("EXT-1", new TransientConnectorException("gateway timeout"));

        tick(flowId);

        assertThat(pairs.rereadOwed(dsl(), refused, SideLabel.B)).contains(owedAt);
        assertThat(pairs.rereadOwed(dsl(), served, SideLabel.B)).isEmpty();
        assertThat(incidents.open(dsl(), flowId)).isEmpty();
    }

    @Test
    @DisplayName("CD-23.5: the record is gone and the flow carries no deletions — settled, nothing concluded")
    void anAbsentRecordConcludesNothing() {
        UUID flowId = flow(ENUM_MAP_WITH_BLOCKED);
        UUID pairId = synced(flowId, "EXT-1");
        leaveBehindTheWindow(flowId);
        lifecycle.oweReread(dsl(), flowId, List.of(pairId), SideLabel.B);
        external.forget("EXT-1");

        tick(flowId);

        assertThat(pairs.rereadOwed(dsl(), pairId, SideLabel.B)).isEmpty();
        assertThat(pairs.find(dsl(), pairId).orElseThrow().state().name()).isEqualTo("SYNCED");
        assertThat(incidents.open(dsl(), flowId)).isEmpty();
    }

    @Test
    @DisplayName("CD-23.6: a debt on a side the document no longer polls is settled without a read")
    void anUnpolledSideIsSettledWithoutARead() {
        UUID flowId = flow(ENUM_MAP_WITH_BLOCKED);
        UUID pairId = synced(flowId, "EXT-1");
        lifecycle.oweReread(dsl(), flowId, List.of(pairId), SideLabel.A);
        saveDocument(flowId, ENUM_MAP_WITH_BLOCKED.replace(
                "\"own\": true}", "\"own\": true, \"polled\": false}"));
        int readsBefore = own.readsOf(ownIdOf(pairId));

        tick(flowId);

        assertThat(pairs.rereadOwed(dsl(), pairId, SideLabel.A)).isEmpty();
        assertThat(own.readsOf(ownIdOf(pairId))).isEqualTo(readsBefore);
    }

    @Test
    @DisplayName("CD-23.7: a record the window delivers settles its debt, and is not read a second time")
    void theWindowSettlesADebtOwedBeforeIt() {
        UUID flowId = flow(ENUM_MAP_WITH_BLOCKED);
        UUID older = synced(flowId, "EXT-OLD");
        UUID pairId = synced(flowId, "EXT-1");
        // An older debt takes the whole re-read budget of the tick, so the only
        // thing that can answer the second one is the window.
        lifecycle.oweReread(dsl(), flowId, List.of(older), SideLabel.B);
        clock.advance(Duration.ofMinutes(1));
        lifecycle.oweReread(dsl(), flowId, List.of(pairId), SideLabel.B);
        clock.advance(Duration.ofMinutes(1));
        external.seed("EXT-1", clock.instant(), payload("an issue, edited", "open"));
        PollBudget oneReread = new PollBudget(100, 100, 100, 100, 100, 1, Duration.ofHours(1));
        int readsBefore = external.readsOf("EXT-1");

        tick(flowId, oneReread);
        tick(flowId, oneReread);

        assertThat(pairs.rereadOwed(dsl(), pairId, SideLabel.B)).isEmpty();
        assertThat(external.readsOf("EXT-1"))
                .as("the listing already read it; an addressed read on top is a call under the lock for"
                        + " nothing")
                .isEqualTo(readsBefore);
    }

    @Test
    @DisplayName("OPS-27.1, OPS-27.2: an unnamed refusal is REREAD_FAILED against the pair, one cause for all")
    void anUnnamedRefusalIsOneCause() {
        UUID flowId = flow(ENUM_MAP_WITH_BLOCKED);
        UUID first = synced(flowId, "EXT-1");
        UUID second = synced(flowId, "EXT-2");
        leaveBehindTheWindow(flowId);
        lifecycle.oweReread(dsl(), flowId, List.of(first, second), SideLabel.B);
        external.refuseReadOf("EXT-1", new ConnectorException("GET /workitems/EXT-1 failed: TF401232"));
        external.refuseReadOf("EXT-2", new ConnectorException("GET /workitems/EXT-2 failed: TF401232"));

        tick(flowId);

        List<SyncIncident> raised = incidents.open(dsl(), flowId);
        assertThat(raised).extracting(SyncIncident::classifier)
                .containsOnly(IncidentClassifier.REREAD_FAILED);
        assertThat(raised).extracting(SyncIncident::pairId).containsExactlyInAnyOrder(first, second);
        assertThat(raised).extracting(incident -> incident.detail().fingerprint()).containsOnly(
                raised.get(0).detail().fingerprint());
        assertThat(raised.get(0).detail().canonicalJson())
                .as("what the system said is about the request, and belongs in the log (RR-7.4)")
                .doesNotContain("TF401232")
                .contains("ConnectorException");
        assertThat(pairs.rereadOwed(dsl(), first, SideLabel.B)).isEmpty();
    }

    @Test
    @DisplayName("CD-23: a refusal named as a missing right is PERMISSION_DENIED against the pair")
    void aNamedRefusalIsPermissionDenied() {
        UUID flowId = flow(ENUM_MAP_WITH_BLOCKED);
        UUID pairId = synced(flowId, "EXT-1");
        leaveBehindTheWindow(flowId);
        lifecycle.oweReread(dsl(), flowId, List.of(pairId), SideLabel.B);
        external.refuseReadOf("EXT-1", new PermissionDeniedException("403"));

        tick(flowId);

        assertThat(incidents.openForPair(dsl(), pairId)).extracting(SyncIncident::classifier)
                .containsExactly(IncidentClassifier.PERMISSION_DENIED);
        assertThat(pairs.rereadOwed(dsl(), pairId, SideLabel.B)).isEmpty();
    }

    @Test
    @DisplayName("CD-23.9: what the entry raises after a read that succeeded is not the read's refusal — the debt stands")
    void aFailureOfTheDeliveryIsNotARefusedReread() {
        UUID flowId = flow(ENUM_MAP_WITH_BLOCKED);
        UUID pairId = synced(flowId, "EXT-1");
        leaveBehindTheWindow(flowId);
        // Edited long ago, so no listing delivers it, and moved from the
        // snapshot, so the applying half goes on to read the counterpart.
        external.seed("EXT-1", NOON, payload("an issue, edited", "open"));
        lifecycle.oweReread(dsl(), flowId, List.of(pairId), SideLabel.B);
        Instant owedAt = clock.instant();
        own.refuseReadOf(ownIdOf(pairId), new IllegalStateException("a defect behind the owed side"));

        assertThatThrownBy(() -> tick(flowId))
                .as("it reaches the tick exactly as it does from a record of the window")
                .isInstanceOf(IllegalStateException.class);

        assertThat(incidents.open(dsl(), flowId))
                .as("the owed side's read went through; filing it against that side sends an operator"
                        + " to the wrong system")
                .extracting(SyncIncident::classifier)
                .doesNotContain(IncidentClassifier.REREAD_FAILED);
        assertThat(pairs.rereadOwed(dsl(), pairId, SideLabel.B))
                .as("the record never went through, so the verdict is not carried out yet")
                .contains(owedAt);
    }

    @Test
    @DisplayName("OPS-9.6: a cause that fired again in a pass that wrote something stays open; the rest close")
    void aCauseThatFiredAgainIsNotClosedByItsOwnPass() {
        UUID flowId = flow(ENUM_MAP_WITHOUT_BLOCKED);
        UUID pairId = synced(flowId, "EXT-1");
        leaveBehindTheWindow(flowId);
        intake.raise(dsl(), org.tasksyncronizer.core.operatorconsole.RaisedIncident.onPair(
                flowId, TASK, pairId, SideLabel.B, null, "EXT-1",
                org.tasksyncronizer.core.operatorconsole.IncidentDetail.of(IncidentClassifier.FIELD_MISSING,
                        Map.of("nativeField", "summry"))));
        clock.advance(Duration.ofSeconds(1));
        external.seed("EXT-1", clock.instant(), payload("an issue, retitled", "blocked"));

        tick(flowId);

        assertThat(own.get(ownIdOf(pairId)).orElseThrow().nativePayload().get("name").asText())
                .as("the title travelled, so the pair went through this pass")
                .isEqualTo("an issue, retitled");
        assertThat(incidents.openForPair(dsl(), pairId)).extracting(SyncIncident::classifier)
                .as("the pass that raised VALUE_NOT_MAPPED is evidence the cause is alive, not that it"
                        + " was fixed; the other cause is closed by the same pass")
                .containsExactly(IncidentClassifier.VALUE_NOT_MAPPED);
    }

    @Test
    @DisplayName("OPS-9.7, APL-14.1: a fix that leaves nothing to write still closes the incident")
    void aFixThatLeavesNothingToWriteCloses() {
        UUID flowId = flow(ENUM_MAP_WITHOUT_BLOCKED);
        UUID pairId = unmappedBehindTheWindow(flowId);
        // Somebody set the value by hand on the receiving side, long ago.
        own.seed(ownIdOf(pairId), NOON, read("""
                {"name": "an issue", "phase": "blocked"}"""));
        int patchesBefore = own.patchesReceived().size();

        saveDocument(flowId, ENUM_MAP_WITH_BLOCKED);
        tick(flowId);

        assertThat(own.patchesReceived()).as("both sides already agree").hasSize(patchesBefore);
        assertThat(incidents.open(dsl(), flowId))
                .as("the snapshot caught up with both sides, which is the pair going through (APL-14)")
                .isEmpty();
    }

    @Test
    @DisplayName("APL-14.2: a pass that moved nothing is no transition")
    void aPassThatMovedNothingIsNoTransition() {
        UUID flowId = flow(ENUM_MAP_WITH_BLOCKED);
        UUID pairId = synced(flowId, "EXT-1");
        Instant entered = pairs.find(dsl(), pairId).orElseThrow().stateEnteredAt();

        tick(flowId);

        assertThat(pairs.find(dsl(), pairId).orElseThrow().stateEnteredAt())
                .as("the window re-delivered the record and nothing had moved")
                .isEqualTo(entered);
    }

    @Test
    @DisplayName("IL-22.1: a value unmapped on write at creation travels once the dictionary is corrected")
    void aValueUnmappedOnWriteAtCreationTravelsAfterTheFix() {
        UUID flowId = flow(OWN_MAP_WITHOUT_BLOCKED);
        external.seed("EXT-1", clock.instant(), payload("an issue", "blocked"));
        tick(flowId);
        UUID pairId = pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-1").orElseThrow().id();
        SyncIncident unmapped = incidents.openForPair(dsl(), pairId).get(0);
        assertThat(unmapped.classifier()).isEqualTo(IncidentClassifier.VALUE_NOT_MAPPED);
        assertThat(own.get(ownIdOf(pairId)).orElseThrow().nativePayload().has("phase"))
                .as("the draft went without the status it could not map")
                .isFalse();
        leaveBehindTheWindow(flowId);

        saveDocument(flowId, ENUM_MAP_WITH_BLOCKED);
        resolutions.accept(dsl(), Resolution.retryCause(unmapped.id(), flowId, "operator"), clock.instant());
        tick(flowId);

        assertThat(own.get(ownIdOf(pairId)).orElseThrow().nativePayload().path("phase").asText())
                .as("the first snapshot did not claim the target held BLOCKED, so the source reads as moved")
                .isEqualTo("blocked");
        assertThat(incidents.open(dsl(), flowId))
                .as("a change of one side, not BOTH_SIDES_DIVERGED; and the cause is closed")
                .isEmpty();
    }

    // --- scenarios ---------------------------------------------------------

    /**
     * A pair whose external record carries a value the flow cannot map, raised
     * by the applier inside the window, and then left behind the cursor: a
     * later record moved the watermark ten days ahead.
     */
    private UUID unmappedBehindTheWindow(UUID flowId) {
        UUID pairId = synced(flowId, "EXT-1");
        clock.advance(Duration.ofMinutes(1));
        external.seed("EXT-1", clock.instant(), payload("an issue", "blocked"));
        tick(flowId);
        assertThat(incidents.openForPair(dsl(), pairId)).extracting(SyncIncident::classifier)
                .containsExactly(IncidentClassifier.VALUE_NOT_MAPPED);

        leaveBehindTheWindow(flowId);
        return pairId;
    }

    /**
     * Moves the watermark ten days ahead of every record seeded so far, by a
     * record changed then: none of them is delivered by a listing again.
     */
    private void leaveBehindTheWindow(UUID flowId) {
        external.seed("EXT-LATER", LATER, payload("much later", "open"));
        clock.advance(Duration.ofDays(11));
        tick(flowId);
    }

    /** A pair created by the first tick from an external record. */
    private UUID synced(UUID flowId, String externalId) {
        external.seed(externalId, clock.instant(), payload("an issue", "open"));
        tick(flowId);
        return pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, externalId).orElseThrow().id();
    }

    private String ownIdOf(UUID pairId) {
        EntityPair pair = pairs.find(dsl(), pairId).orElseThrow();
        return pair.identity().idOn(SideLabel.A);
    }

    // --- wiring -----------------------------------------------------------

    private void tick(UUID flowId) {
        tick(flowId, new PollBudget(100, 100, 100, 100, 100, 100, Duration.ofHours(1)));
    }

    private void tick(UUID flowId, PollBudget budget) {
        cycle(budget).run(flowId, dsl());
        clock.advance(Duration.ofSeconds(1));
    }

    private PollMergeCycle cycle(PollBudget budget) {
        Connectors connectors = Connectors.of(Map.of("own-system", own, "jira", external));
        LoadedRecordSink sink = new LoadMatcher(configs, lifecycle, pairs,
                new LoadCounterpartCreator(configs, connectors, UserIdentityResolvers.empty(),
                        EnumDictionaries.empty(), CrossFlowValueSource.noSubscriptions(),
                        new RevisionReplayProgressRepository(), intake),
                intake);
        return new PollMergeCycle(
                configs,
                connectors,
                new WatermarkRepository(),
                new LoadProgressRepository(),
                pairs,
                sink,
                new DetectedChangeApplier(connectors, pairs, lifecycle,
                        UserIdentityResolvers.empty(), EnumDictionaries.empty(),
                        CrossFlowValueSource.noSubscriptions(), intake,
                        new LinkAttachmentRepository(), new LinkResolver(pairs),
                        new PendingOperations(), clock),
                LinkAttacher.none(),
                CommentIntake.none(),
                budget,
                new SkippedPairSweep(connectors, lifecycle, intake, clock),
                new StoredIncidentReview(incidents, resolutions, lifecycle, pairs,
                        new RevisionReplayProgressRepository(), clock),
                new PairIncidentClosing(incidents, pairs, clock),
                IncidentThreshold.none(),
                new OwedRereadStep(connectors, pairs, intake, DeletionTransfer.none(), clock),
                ChangeDetectionMetrics.none(),
                clock);
    }

    private static final String ENUM_MAP_WITHOUT_BLOCKED = document(
            "\"open\": \"OPEN\"", "\"open\": \"OPEN\"");
    private static final String OWN_MAP_WITHOUT_BLOCKED = document(
            "\"open\": \"OPEN\"", "\"open\": \"OPEN\", \"blocked\": \"BLOCKED\"");
    private static final String ENUM_MAP_WITH_BLOCKED = document(
            "\"open\": \"OPEN\", \"blocked\": \"BLOCKED\"", "\"open\": \"OPEN\", \"blocked\": \"BLOCKED\"");

    private static String document(String ownMap, String externalMap) {
        return """
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"mappings": {
                    "A": {"enumMap": {"status": {%s}},
                          "canonFields": {"title": {"kind": "scalar"},
                                          "status": {"kind": "enum",
                                                     "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}},
                          "read": {"title": [{"nativeField": "name", "expression": "name"}],
                                   "status": [{"nativeField": "phase", "expression": "$mapEnum(phase)"}]},
                          "write": {"title": [{"nativeField": "name", "expression": "$"}],
                                    "status": [{"nativeField": "phase", "expression": "$mapEnum($)"}]}},
                    "B": {"enumMap": {"status": {%s}},
                          "canonFields": {"title": {"kind": "scalar"},
                                          "status": {"kind": "enum",
                                                     "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}},
                          "read": {"title": [{"nativeField": "summary", "expression": "summary"}],
                                   "status": [{"nativeField": "state", "expression": "$mapEnum(state)"}]},
                          "write": {"title": [{"nativeField": "summary", "expression": "$"}],
                                    "status": [{"nativeField": "state", "expression": "$mapEnum($)"}]}}}}}}"""
                .formatted(ownMap, externalMap);
    }

    private UUID flow(String json) {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read(json), 0);
        new LoadProgressRepository().commit(dsl(), flowId, TASK, SideLabel.B,
                PollMergeCycle.DEFAULT_SCOPE, ScopeDescriptor.everything(), Optional.empty());
        return flowId;
    }

    private void saveDocument(UUID flowId, String json) {
        long version = configs.versionOf(dsl(), flowId).orElseThrow();
        configs.save(dsl(), flowId, read(json), version);
    }

    private static JsonNode payload(String summary, String state) {
        return read("""
                {"summary": "%s", "state": "%s"}""".formatted(summary, state));
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
