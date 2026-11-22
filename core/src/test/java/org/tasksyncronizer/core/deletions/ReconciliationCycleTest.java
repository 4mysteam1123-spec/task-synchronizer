package org.tasksyncronizer.core.deletions;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.changeapplication.ChangeApplication;
import org.tasksyncronizer.core.changeapplication.DetectedChangeApplier;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.PermissionDeniedException;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.LoadCounterpartCreator;
import org.tasksyncronizer.core.initialload.LoadMatcher;
import org.tasksyncronizer.core.initialload.LoadProgressRepository;
import org.tasksyncronizer.core.initialload.LoadedRecord;
import org.tasksyncronizer.core.initialload.LoadedRecordSink;
import org.tasksyncronizer.core.initialload.RevisionReplayProgressRepository;
import org.tasksyncronizer.core.links.LinkAttachmentRepository;
import org.tasksyncronizer.core.links.LinkResolver;
import org.tasksyncronizer.core.links.PendingOperations;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentClosing;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.PairIncidentClosing;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.operatorconsole.StoringIncidentIntake;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.DeferredOperations;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests 8.1–8.4, 8.12 and 8.20: the pass itself — what it enumerates, when it
 * is allowed to conclude anything, and what it releases (DEL-12, DEL-2).
 */
class ReconciliationCycleTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-14T12:00:00Z");

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final ReconciliationPassRepository passes = new ReconciliationPassRepository();
    private final LoadProgressRepository loads = new LoadProgressRepository();
    private final MutableClock clock = new MutableClock(NOON);
    private final PairLifecycle lifecycle = new PairLifecycle(clock, DeferredOperations.unavailable());
    private final List<RaisedIncident> raised = new ArrayList<>();

    @Test
    @DisplayName("DEL-12.1: an enumeration cut short by the budget concludes nothing")
    void anEnumerationCutShortConcludesNothingAndResumesFromItsCursor() {
        Fixture fixture = new Fixture(budgetOf(2), 2);
        fixture.seedExternal("EXT-1", "EXT-2", "EXT-3", "EXT-4");
        fixture.loadAll();
        fixture.external.delete("EXT-4");

        fixture.tick();

        assertThat(fixture.pairOn(SideLabel.B, "EXT-4").state())
                .as("a pass that has read part of a side would otherwise call every pair it has"
                        + " not yet reached deleted — the whole selection at once")
                .isEqualTo(PairState.SYNCED);
        assertThat(passes.find(dsl(), fixture.flowId, TASK, SideLabel.B, ReconciliationCycle.DEFAULT_SCOPE))
                .hasValueSatisfying(pass -> {
                    assertThat(pass.enumerationComplete()).isFalse();
                    assertThat(pass.nextCursor()).isNotEmpty();
                });
    }

    @Test
    @DisplayName("DEL-12.2: a record created while the pass ran is not declared deleted")
    void aRecordCreatedDuringTheEnumerationIsConfirmedAliveRatherThanDeleted() {
        // The pass races the flow's own creations for its whole duration (F17),
        // so a page read early does not contain a record created late — while a
        // pair for it exists by the time the diff runs. The enumeration finds a
        // candidate; only an addressed read concludes anything.
        Fixture fixture = fixture(ReconciliationSettings.DEFAULTS);
        fixture.seedExternal("EXT-1");
        fixture.loadAll();
        // A record the enumeration will not return, because the fixture hides it
        // from listings while still serving it by id.
        fixture.external.seed("EXT-2", NOON, payload("a late arrival"));
        fixture.loadAll();
        fixture.external.hideFromListings("EXT-2");

        fixture.tick();

        assertThat(fixture.pairOn(SideLabel.B, "EXT-2").state()).isEqualTo(PairState.SYNCED);
    }

    @Test
    @DisplayName("DEL-12.4: a selection whose backfill has not drained is not reconciled")
    void aSelectionStillBeingBackfilledIsNotReconciled() {
        Fixture fixture = fixture(ReconciliationSettings.DEFAULTS);
        fixture.seedExternal("EXT-1");
        fixture.loadAll();
        loads.commit(dsl(), fixture.flowId, TASK, SideLabel.B, ReconciliationCycle.DEFAULT_SCOPE,
                ScopeDescriptor.everything(), Optional.of(new PageCursor("half-way")));

        fixture.tick();

        assertThat(passes.passesOf(dsl(), fixture.flowId))
                .as("the gate is the backfill's cursor and not its completion: gating on completion"
                        + " would let one deferred pair keep a selection from ever being reconciled")
                .isEmpty();
    }

    @Test
    @DisplayName("DEL-12.3: a changed declared scope starts the enumeration again")
    void aChangedScopeStartsTheEnumerationAgain() {
        Fixture fixture = new Fixture(budgetOf(2), 2);
        fixture.seedExternal("EXT-1", "EXT-2", "EXT-3", "EXT-4");
        fixture.loadAll();
        fixture.tick();
        UUID before = passes.find(dsl(), fixture.flowId, TASK, SideLabel.B,
                ReconciliationCycle.DEFAULT_SCOPE).orElseThrow().id();

        fixture.declareScope("{\"match\": {\"summary\": \"an issue EXT-1\"}}");
        fixture.tick();
        assertThat(passes.find(dsl(), fixture.flowId, TASK, SideLabel.B,
                ReconciliationCycle.DEFAULT_SCOPE).orElseThrow().id())
                .as("the backfill has not read the side through under the new scope yet, so the"
                        + " reconciliation waits rather than enumerating under it")
                .isEqualTo(before);

        fixture.backfillDrainedUnder("{\"match\": {\"summary\": \"an issue EXT-1\"}}");
        fixture.tick();

        assertThat(passes.find(dsl(), fixture.flowId, TASK, SideLabel.B,
                ReconciliationCycle.DEFAULT_SCOPE).orElseThrow().id())
                .as("a stored enumeration belongs to the filtering that produced it")
                .isNotEqualTo(before);
    }

    @Test
    @DisplayName("DEL-12, DEL-7.1: a completed pass confirms the deletion and carries it")
    void aCompletedPassCarriesAnUncontestedDeletion() {
        Fixture fixture = fixture(ReconciliationSettings.DEFAULTS);
        fixture.seedExternal("EXT-1", "EXT-2");
        fixture.loadAll();
        String ownId = fixture.pairOn(SideLabel.B, "EXT-2").identity().idOn(SideLabel.A);
        fixture.external.delete("EXT-2");

        fixture.tick();

        assertThat(fixture.pairOn(SideLabel.B, "EXT-2").state()).isEqualTo(PairState.DELETED);
        assertThat(fixture.own.get(ownId).map(entity -> entity.deleted()).orElse(true))
                .as("the deletion is carried to the side the flow writes to (DEL-11)")
                .isTrue();
        assertThat(passes.lastReconciled(dsl(), fixture.flowId, TASK, SideLabel.B,
                ReconciliationCycle.DEFAULT_SCOPE))
                .as("the moment a reconciliation got through outlives the pass (DEL-7, DEL-12)")
                .isPresent();
    }

    @Test
    @DisplayName("DEL-12, task 1.4b: a finished round releases what its passes enumerated")
    void aFinishedRoundReleasesEveryEnumerationItCollected() {
        Fixture fixture = fixture(ReconciliationSettings.DEFAULTS);
        fixture.seedExternal("EXT-1");
        fixture.loadAll();

        fixture.tick();

        assertThat(passes.passesOf(dsl(), fixture.flowId))
                .as("left lying, an enumeration is an answer a reconciliation interval old — a"
                        + " record deleted since reads as alive through it, and the diff never"
                        + " finds it")
                .isEmpty();
    }

    @Test
    @DisplayName("DEL-12.6: a confirming read that refuses resolves nothing and ends no pass")
    void aConfirmingReadThatRefusesLeavesTheCandidateAndLetsThePassGoOn() {
        // Let out of the handler, one unreadable record would end the
        // reconciliation of the whole selection — and a permanently unreadable
        // one would end every pass after it too. That is deliberately unlike
        // the write paths: there work is owed, here nothing is written and the
        // candidate comes back with the pass's own daily rhythm.
        Fixture fixture = fixture(ReconciliationSettings.DEFAULTS);
        fixture.seedExternal("EXT-1", "EXT-2", "EXT-3");
        fixture.loadAll();
        // Two records the enumeration will not return: one unreadable, one gone.
        fixture.external.hideFromListings("EXT-2").hideFromListings("EXT-3");
        fixture.external.refuseReadOf("EXT-2",
                new PermissionDeniedException("this record may not be read"));
        fixture.external.delete("EXT-3");

        fixture.tick();

        assertThat(fixture.pairOn(SideLabel.B, "EXT-2").state())
                .as("an unreadable record concludes nothing about a deletion")
                .isEqualTo(PairState.SYNCED);
        assertThat(fixture.pairOn(SideLabel.B, "EXT-3").state())
                .as("and the other candidates are still compared: the pass was not ended")
                .isEqualTo(PairState.DELETED);
        assertThat(raised).anySatisfy(incident -> {
            assertThat(incident.detail().classifier())
                    .as("a pair that can never be reconciled has to be visible")
                    .isEqualTo(IncidentClassifier.PERMISSION_DENIED);
            assertThat(incident.detail().canonicalJson())
                    .as("there is no operator's text here, so the detail must not be assembled as"
                            + " though an exception's class name were a code a mapping declared"
                            + " (OPS-5) — that sends an operator looking for a bad onUnmapped.code"
                            + " in a section that has none")
                    .doesNotContain("declared code");
        });
    }

    @Test
    @DisplayName("DEL-14: a PENDING pair whose source is gone is presented, not released")
    void aPendingPairWhoseSourceVanishedIsPresented() {
        Fixture fixture = fixture(ReconciliationSettings.DEFAULTS);
        fixture.seedExternal("EXT-1");
        fixture.loadAll();
        EntityPair reserved = pairs.createPending(dsl(),
                new org.tasksyncronizer.core.pair.EntityPairIdentity(
                        fixture.flowId, TASK, null, "EXT-GONE"), NOON);

        fixture.tick();

        assertThat(pairs.find(dsl(), reserved.id()))
                .as("the counterpart may have been created, and a released pair is a record in an"
                        + " external system that nothing will ever name again (F13)")
                .hasValueSatisfying(pair -> assertThat(pair.state()).isEqualTo(PairState.ERROR));
        assertThat(raised).anySatisfy(incident -> assertThat(incident.detail().classifier())
                .isEqualTo(IncidentClassifier.CREATE_UNCONFIRMED));
    }

    @Test
    @DisplayName("DEL-2.1, DEL-2.2: a tombstone is kept until its retention runs out, then cleaned up")
    void aTombstoneIsKeptForItsRetentionAndThenCleanedUp() {
        Fixture fixture = fixture(ReconciliationSettings.DEFAULTS);
        fixture.seedExternal("EXT-1", "EXT-2");
        fixture.loadAll();
        UUID tombstone = fixture.pairOn(SideLabel.B, "EXT-2").id();
        fixture.own.delete(fixture.pairOn(SideLabel.B, "EXT-2").identity().idOn(SideLabel.A));
        fixture.external.delete("EXT-2");
        fixture.tick();
        assertThat(pairs.find(dsl(), tombstone))
                .as("the row survives the deletion; that is what a tombstone is")
                .hasValueSatisfying(pair -> assertThat(pair.state()).isEqualTo(PairState.DELETED));

        clock.advance(ReconciliationSettings.DEFAULTS.tombstoneRetention().plusDays(1));
        fixture.tick();

        assertThat(pairs.find(dsl(), tombstone)).isEmpty();
    }

    @Test
    @DisplayName("DEL-2.3: an expired tombstone whose record a side serves again is kept")
    void anExpiredTombstoneIsKeptWhileASideStillServesTheRecord() {
        Fixture fixture = fixture(ReconciliationSettings.DEFAULTS);
        fixture.seedExternal("EXT-1", "EXT-2");
        fixture.loadAll();
        UUID tombstone = fixture.pairOn(SideLabel.B, "EXT-2").id();
        String ownId = fixture.pairOn(SideLabel.B, "EXT-2").identity().idOn(SideLabel.A);
        fixture.own.delete(ownId);
        fixture.external.delete("EXT-2");
        fixture.tick();

        // Restored in the external system — the operator's ordinary undo.
        fixture.external.seed("EXT-2", NOON, payload("back from the recycle bin"));
        clock.advance(ReconciliationSettings.DEFAULTS.tombstoneRetention().plusDays(1));
        fixture.tick();

        assertThat(pairs.find(dsl(), tombstone))
                .as("while the row stands, a record that comes back is recognizable as a"
                        + " restoration; cleaned up, it gets a second counterpart in silence")
                .isPresent();
    }

    @Test
    @DisplayName("DEL-3, PAIR-16: a confirmed deletion reaches a pair an operator is holding")
    void aPairParkedByAnOperatorStillBecomesATombstoneWhenBothSidesAreGone() {
        // CarriedPair refuses ERROR and NEEDS_ATTENTION, deliberately: writing
        // around a parked pair answers a question that is open. Handed to the
        // applying half regardless, such a pair is dropped with a LOG.debug and
        // nothing else — which would leave ERROR -> DELETED and
        // NEEDS_ATTENTION -> DELETED, the two edges DEL-3 added, with nothing
        // able to traverse them, and DELETE_CONTESTED with no way to be settled:
        // its own remedy is "delete the survivor by hand, and the next pass
        // finds both sides gone", and the pair it parked is a parked pair.
        Fixture fixture = fixture(ReconciliationSettings.DEFAULTS);
        fixture.seedExternal("EXT-1", "EXT-2");
        fixture.loadAll();
        EntityPair pair = fixture.pairOn(SideLabel.B, "EXT-2");
        lifecycle.transition(dsl(), pair.id(), PairState.NEEDS_ATTENTION);
        fixture.own.delete(pair.identity().idOn(SideLabel.A));
        fixture.external.delete("EXT-2");

        fixture.tick();

        assertThat(pairs.find(dsl(), pair.id()))
                .hasValueSatisfying(found -> assertThat(found.state()).isEqualTo(PairState.DELETED));
    }

    @Test
    @DisplayName("DEL-7: a parked pair whose counterpart is alive is left exactly where it is")
    void aPairParkedByAnOperatorIsNotTombstonedWhileTheCounterpartServesTheRecord() {
        Fixture fixture = fixture(ReconciliationSettings.DEFAULTS);
        fixture.seedExternal("EXT-1", "EXT-2");
        fixture.loadAll();
        EntityPair pair = fixture.pairOn(SideLabel.B, "EXT-2");
        lifecycle.transition(dsl(), pair.id(), PairState.NEEDS_ATTENTION);
        fixture.external.delete("EXT-2");

        fixture.tick();

        assertThat(pairs.find(dsl(), pair.id()))
                .as("carrying a deletion past a dispute nobody has settled is what DEL-7 forbids,"
                        + " and the pair is already presented")
                .hasValueSatisfying(found ->
                        assertThat(found.state()).isEqualTo(PairState.NEEDS_ATTENTION));
        assertThat(fixture.own.get(pair.identity().idOn(SideLabel.A))
                .map(entity -> entity.deleted()).orElse(true)).isFalse();
    }

    @Test
    @DisplayName("DEL-12: a pass left by a (selection, side) the flow dropped does not hold the round open")
    void aPassLeftByAUnitTheFlowNoLongerReconcilesIsReleasedRatherThanBlockingTheRound() {
        // A selection removed from the document (D127) while its pass stood
        // mid-enumeration leaves a row nothing ever touches again: `reconcile`
        // runs for the units the document declares, and `forget` is called from
        // one place. `allMatch(finished)` is then false for the life of the
        // deployment — which stops the tombstone sweep, the only caller of
        // deleteTombstone, and lets every round's enumeration accumulate.
        Fixture fixture = fixture(ReconciliationSettings.DEFAULTS);
        fixture.seedExternal("EXT-1", "EXT-2");
        fixture.loadAll();
        UUID tombstone = fixture.pairOn(SideLabel.B, "EXT-2").id();
        fixture.own.delete(fixture.pairOn(SideLabel.B, "EXT-2").identity().idOn(SideLabel.A));
        fixture.external.delete("EXT-2");
        fixture.tick();

        passes.begin(dsl(), fixture.flowId, "a-selection-this-flow-no-longer-declares",
                SideLabel.B, ReconciliationCycle.DEFAULT_SCOPE, ScopeDescriptor.everything(), NOON);
        clock.advance(ReconciliationSettings.DEFAULTS.tombstoneRetention().plusDays(1));
        fixture.tick();

        assertThat(pairs.find(dsl(), tombstone))
                .as("the round closed, so the sweep ran")
                .isEmpty();
        assertThat(passes.passesOf(dsl(), fixture.flowId))
                .as("and what the dropped unit's pass collected is released with the rest")
                .isEmpty();
    }

    @Test
    @DisplayName("OPS-9, DEL-7: the one remedy DELETE_CONTESTED offers runs to its end")
    void aContestedDeletionSettledByHandBecomesATombstoneAndItsIncidentCloses() {
        // DELETE_CONTESTED has no resolution action and will not until
        // conflict-console lands, so the whole of what an operator can do is
        // settle it in the external system and let the next pass find both sides
        // gone. That leaves the pair parked in the meantime — which is exactly
        // the state no applier writes through — and the incident open, which
        // nothing would ever close: this job is the only one that makes a
        // tombstone, so it is the only one whose bookkeeping can see the pair go
        // through.
        SyncIncidentRepository store = new SyncIncidentRepository();
        Fixture fixture = new Fixture(ReconciliationSettings.DEFAULTS, 100,
                new StoringIncidentIntake(store, configs, clock),
                new PairIncidentClosing(store, pairs, clock));
        fixture.seedExternal("EXT-1", "EXT-2");
        fixture.loadAll();
        EntityPair pair = fixture.pairOn(SideLabel.B, "EXT-2");
        String ownId = pair.identity().idOn(SideLabel.A);
        // The surviving side has moved away from the snapshot, unobserved —
        // DEL-7.3, one of the two conditions failing.
        fixture.own.seed(ownId, NOON.plusSeconds(60), payloadOnOwnSide("edited here"));
        fixture.external.delete("EXT-2");

        fixture.tick();

        assertThat(pairs.find(dsl(), pair.id()))
                .hasValueSatisfying(found ->
                        assertThat(found.state()).isEqualTo(PairState.NEEDS_ATTENTION));
        assertThat(store.openForPair(dsl(), pair.id())).singleElement().satisfies(incident ->
                assertThat(incident.classifier()).isEqualTo(IncidentClassifier.DELETE_CONTESTED));

        // The operator settles it the only way the platform offers: by hand.
        fixture.own.delete(ownId);
        clock.advance(Duration.ofDays(1));
        fixture.tick();

        assertThat(pairs.find(dsl(), pair.id()))
                .hasValueSatisfying(found -> assertThat(found.state()).isEqualTo(PairState.DELETED));
        assertThat(store.openForPair(dsl(), pair.id()))
                .as("the pair went through, so its incident is closed by the tick that carried it"
                        + " — left open it would go on counting towards the threshold that stops"
                        + " the flow, and would then be removed unclosed by the cascade behind"
                        + " deleteTombstone")
                .isEmpty();
    }

    private Fixture fixture(ReconciliationSettings settings) {
        return new Fixture(settings);
    }

    /** The defaults with a read budget small enough to cut an enumeration short. */
    private static ReconciliationSettings budgetOf(int reads) {
        return new ReconciliationSettings(
                ReconciliationSettings.DEFAULTS.interval(), reads,
                ReconciliationSettings.DEFAULTS.time(),
                ReconciliationSettings.DEFAULTS.tombstoneRetention());
    }

    private final class Fixture {

        private final UUID flowId = newFlow();
        private final InMemoryConnector own;
        private final InMemoryConnector external;
        private final Connectors connectors;
        private final LoadedRecordSink sink;
        private final ReconciliationCycle cycle;

        Fixture(ReconciliationSettings settings) {
            this(settings, 100);
        }

        Fixture(ReconciliationSettings settings, int pageSize) {
            this(settings, pageSize, null, null);
        }

        /**
         * @param store   the real incident store, where a test is about what an
         *                operator finds in it rather than about what was raised
         * @param closing OPS-9's bookkeeping, which this job owes like every
         *                other one that moves a pair
         */
        Fixture(ReconciliationSettings settings, int pageSize,
                IncidentIntake store, IncidentClosing closing) {
            this.own = InMemoryConnector.builder().build();
            this.external = InMemoryConnector.builder().pageSize(pageSize).build();
            configs.save(dsl(), flowId, read(document("")), 0);
            loads.commit(dsl(), flowId, TASK, SideLabel.B, ReconciliationCycle.DEFAULT_SCOPE,
                    ScopeDescriptor.everything(), Optional.empty());
            this.connectors = Connectors.of(Map.of("own-system", own, "jira", external));
            this.sink = new LoadMatcher(configs, lifecycle, pairs,
                    new LoadCounterpartCreator(configs, connectors, UserIdentityResolvers.empty(),
                            EnumDictionaries.empty(), CrossFlowValueSource.noSubscriptions(),
                            new RevisionReplayProgressRepository(),
                            (ctx, incident) -> raised.add(incident)),
                    (ctx, incident) -> raised.add(incident));
            IncidentIntake intake = store == null
                    ? (ctx, incident) -> raised.add(incident)
                    : store;
            ChangeApplication applier = new DetectedChangeApplier(connectors, pairs, lifecycle,
                    UserIdentityResolvers.empty(), EnumDictionaries.empty(),
                    CrossFlowValueSource.noSubscriptions(),
                    intake,
                    new LinkAttachmentRepository(), new LinkResolver(pairs),
                    new PendingOperations(), new ReconciledDeletions(passes, pairs), clock);
            this.cycle = new ReconciliationCycle(configs, connectors, passes, loads, pairs,
                    lifecycle, applier,
                    store == null ? (ctx, incident) -> raised.add(incident) : store,
                    closing == null ? IncidentClosing.none() : closing,
                    settings, clock);
        }

        void seedExternal(String... ids) {
            for (String id : ids) {
                external.seed(id, NOON, payload("an issue " + id));
            }
        }

        void loadAll() {
            Optional<PageCursor> cursor = Optional.empty();
            do {
                var page = external.listIds(ScopeDescriptor.everything(), cursor);
                page.items().forEach(id -> sink.accept(
                        new LoadedRecord(flowId, TASK, SideLabel.B, external.get(id).orElseThrow()),
                        dsl()));
                cursor = page.nextCursor();
            } while (cursor.isPresent());
            raised.clear();
        }

        void declareScope(String scope) {
            long version = configs.versionOf(dsl(), flowId).orElseThrow();
            configs.save(dsl(), flowId, read(document("""
                    , "scope": {"B": %s}""".formatted(scope))), version);
        }

        void tick() {
            cycle.run(flowId, dsl());
        }

        /** What the backfill leaves once it has re-enumerated the side under a new scope. */
        void backfillDrainedUnder(String scope) {
            try {
                loads.commit(dsl(), flowId, TASK, SideLabel.B, ReconciliationCycle.DEFAULT_SCOPE,
                        ScopeDescriptor.of(new ObjectMapper().readTree(scope)),
                        Optional.empty());
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }

        EntityPair pairOn(SideLabel side, String externalId) {
            return pairs.findBySideId(dsl(), flowId, TASK, side, externalId).orElseThrow();
        }
    }

    private static String document(String extraSelectionSections) {
        return """
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "deletions": {"transferDeletions": true},
                 "selections": {"task": {"mappings": {
                    "A": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "name", "expression": "name"}]},
                          "write": {"title": [{"nativeField": "name", "expression": "$"}]}},
                    "B": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "summary", "expression": "summary"}]},
                          "write": {"title": [{"nativeField": "summary", "expression": "$"}]}}}%s}}}"""
                .formatted(extraSelectionSections);
    }

    private static JsonNode payload(String summary) {
        return read("{\"summary\": \"%s\"}".formatted(summary));
    }

    /** The own side's mapping reads {@code name}, not {@code summary}. */
    private static JsonNode payloadOnOwnSide(String name) {
        return read("{\"name\": \"%s\"}".formatted(name));
    }

    private static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }

    private static UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        return flowId;
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A clock a test moves on, for a retention measured in weeks. */
    private static final class MutableClock extends Clock {

        private Instant now;

        private MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
