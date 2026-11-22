package org.tasksyncronizer.core.changedetection;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.operatorconsole.IncidentThreshold;
import org.tasksyncronizer.core.changeapplication.ChangeApplication;
import org.tasksyncronizer.core.links.LinkOrigin;
import org.tasksyncronizer.core.initialload.LinkAttacher;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.initialload.InitialLoadBatchHandler;
import org.tasksyncronizer.core.initialload.LoadProgressRepository;
import org.tasksyncronizer.core.initialload.LoadedRecord;
import org.tasksyncronizer.core.initialload.LoadedRecordSink;
import org.tasksyncronizer.core.operatorconsole.IncidentClosing;
import org.tasksyncronizer.core.operatorconsole.IncidentReview;
import org.tasksyncronizer.core.selection.FlowSelection;
import org.tasksyncronizer.core.pair.DeferredOperations;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;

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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tasks 1.2–1.3, 2.2, 3.1–3.2 and 8.1: one cycle of steady-state polling —
 * which window it asks for, what it does with the pages that come back, and
 * what it leaves behind for the cycle after it (CD-1, CD-2, CD-3, CD-4, CD-9).
 *
 * <p>What the cycle does with each record it finds is deliberately <em>not</em>
 * asserted here: it hands every one to the {@link LoadedRecordSink} that
 * {@code initial-load} already built, and that handover is what
 * {@code PollCycleCreatesThroughInitialLoadTest} exercises end to end. Split
 * that way because they are two claims — "the cycle finds the right records"
 * and "found records are created the one way there is" — and a test proving both
 * at once keeps passing when either silently takes over the other's job.
 */
class PollCycleTest extends AbstractChangeDetectionPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final String SCOPE = InitialLoadBatchHandler.DEFAULT_SCOPE;

    private static final Instant NOON = Instant.parse("2026-09-04T12:00:00Z");

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final WatermarkRepository watermarks = new WatermarkRepository();
    private final List<LoadedRecord> polled = new ArrayList<>();

    /**
     * CD-1: the first cycle of a flow has observed nothing, so the only lower
     * bound it can honestly state is the beginning of time. Reading the clock
     * instead would silently skip every record older than the moment polling
     * happened to start (D37).
     */
    @Test
    void aFlowThatHasNeverPolledAsksFromTheBeginningOfTime() {
        UUID flowId = flowWith("{}");
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", NOON);

        cycle(external).run(flowId, dsl());

        assertThat(external.sinceAskedFor()).containsExactly(Instant.EPOCH);
        assertThat(polled).extracting(record -> record.entity().id()).containsExactly("EXT-1");
    }

    /** CD-1.1. */
    @Test
    void theWatermarkBecomesTheGreatestUpdatedAtObservedAndNotTheTimeOfThePoll() {
        UUID flowId = flowWith("{}");
        PollingFakeConnector external = PollingFakeConnector.empty()
                .holding("EXT-1", NOON)
                .holding("EXT-2", NOON.plusSeconds(120))
                .holding("EXT-3", NOON.plusSeconds(60));

        cycle(external).run(flowId, dsl());

        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.B, SCOPE))
                .hasValueSatisfying(recorded -> assertThat(recorded.value())
                        .as("the poll ran at 15:00 by the clock; the data says 12:02")
                        .isEqualTo(NOON.plusSeconds(120)));
    }

    /** CD-3.1: Δ, not the watermark itself, is the lower bound of the next query. */
    @Test
    void theNextCycleAsksFromTheWatermarkLessTheOverlapWindow() {
        UUID flowId = flowWith("""
                {"changeDetection": {"overlapWindow": "PT10M"}}""");
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", NOON);

        cycle(external).run(flowId, dsl());
        cycle(external).run(flowId, dsl());

        assertThat(external.sinceAskedFor())
                .as("a record committed before the last observation and visible only afterwards is "
                        + "picked up only if the window reaches back over it")
                .containsExactly(Instant.EPOCH, NOON.minus(Duration.ofMinutes(10)));
    }

    /** CD-2.2. */
    @Test
    void aCycleThatFailsPartWayLeavesTheWatermarkWhereItWas() {
        UUID flowId = flowWith("{}");
        PollingFakeConnector external = PollingFakeConnector.empty()
                .holding("EXT-1", NOON)
                .holding("EXT-2", NOON.plusSeconds(60));

        assertThatThrownBy(() -> cycle(external, record -> {
            if (polled.size() == 1) {
                throw new IllegalStateException("node killed mid-cycle");
            }
            polled.add(record);
        }).run(flowId, dsl())).isInstanceOf(IllegalStateException.class);

        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.B, SCOPE))
                .as("a watermark advanced past a record that was not processed would skip it for good")
                .isEmpty();
    }

    /**
     * Task 1.4 / CD-2.1: the bound survives the process, and it is the
     * <em>durable</em> one that survives — not whatever the interrupted cycle
     * had got to in memory.
     *
     * <p>A fresh set of repositories is what a restart looks like from here: the
     * only thing carried across is the row. A cycle that had observed a newer
     * record and died before committing must leave no trace of it, or the
     * restarted process would resume past records it never processed.
     */
    @Test
    void theWatermarkThatSurvivesARestartIsTheLastOneCommitted() {
        UUID flowId = flowWith("""
                {"changeDetection": {"overlapWindow": "PT1M"}}""");
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", NOON);
        cycle(external).run(flowId, dsl());

        // A newer record, and a cycle that dies before it can commit anything
        // about it.
        external.holding("EXT-2", NOON.plusSeconds(3600));
        assertThatThrownBy(() -> cycle(external, record -> {
            if ("EXT-2".equals(record.entity().id())) {
                throw new IllegalStateException("node killed mid-cycle");
            }
            polled.add(record);
        }).run(flowId, dsl())).isInstanceOf(IllegalStateException.class);

        // The process comes back: nothing in memory, only the row.
        PollingFakeConnector afterRestart = PollingFakeConnector.empty()
                .holding("EXT-1", NOON)
                .holding("EXT-2", NOON.plusSeconds(3600));
        new PollMergeCycle(
                configs,
                Connectors.of(Map.of("own-system", PollingFakeConnector.empty(), "jira", afterRestart)),
                new WatermarkRepository(),
                new LoadProgressRepository(),
                new EntityPairRepository(),
                (record, context) -> polled.add(record),
                PollBudget.of(100, Duration.ofHours(1)),
                new SkippedPairSweep(
                        Connectors.of(Map.of("own-system", PollingFakeConnector.empty(), "jira", afterRestart)),
                        new PairLifecycle(Clock.fixed(NOON, ZoneOffset.UTC), DeferredOperations.unavailable()),
                        (ctx, incident) -> { },
                        Clock.fixed(NOON, ZoneOffset.UTC)),
                ChangeDetectionMetrics.none(),
                Clock.fixed(NOON.plusSeconds(20_000), ZoneOffset.UTC))
                .run(flowId, dsl());

        assertThat(afterRestart.sinceAskedFor())
                .as("resumed from the last durably committed bound less Δ, not from the position the "
                        + "interrupted cycle had reached")
                .containsExactly(NOON.minus(Duration.ofMinutes(1)));
        assertThat(polled).extracting(record -> record.entity().id())
                .as("EXT-2 was never processed, so it is read again")
                .contains("EXT-2");
    }

    /** CD-4.1 and CD-10.2: a record the overlap window re-delivers is handled again, safely. */
    @Test
    void aRecordInsideTheOverlapWindowIsDeliveredAgainOnTheNextCycle() {
        UUID flowId = flowWith("""
                {"changeDetection": {"overlapWindow": "PT10M"}}""");
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", NOON);

        cycle(external).run(flowId, dsl());
        cycle(external).run(flowId, dsl());

        assertThat(polled).extracting(record -> record.entity().id())
                .as("re-delivery is the price of the window, and idempotency is what makes it free")
                .containsExactly("EXT-1", "EXT-1");
    }

    /** CD-9.1. */
    @Test
    void aCycleSpanningSeveralPagesMergesThemInAscendingUpdatedAtOrder() {
        UUID flowId = flowWith("{}");
        PollingFakeConnector external = PollingFakeConnector.paging(2)
                .holding("EXT-3", NOON.plusSeconds(180))
                .holding("EXT-1", NOON.plusSeconds(60))
                .holding("EXT-5", NOON.plusSeconds(300))
                .holding("EXT-2", NOON.plusSeconds(120))
                .holding("EXT-4", NOON.plusSeconds(240));

        cycle(external).run(flowId, dsl());

        assertThat(polled).extracting(record -> record.entity().id())
                .as("the core drives the page sequence, so the merged result is ordered even though "
                        + "no single page could be")
                .containsExactly("EXT-1", "EXT-2", "EXT-3", "EXT-4", "EXT-5");
        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.B, SCOPE))
                .hasValueSatisfying(recorded ->
                        assertThat(recorded.value()).isEqualTo(NOON.plusSeconds(300)));
    }

    /** CD-2.3. */
    @Test
    void aSideWhoseDeclaredScopeChangedIsReReadFromTheBeginning() {
        UUID flowId = flowWith("""
                {"scope": {"B": {"project": "KL"}}}""");
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", NOON);

        cycle(external).run(flowId, dsl());
        replaceDocument(flowId, """
                {"scope": {"B": {"project": "OPS"}}}""");
        // The backfill re-reads that side too, and drains again; what this test
        // is about is what the *watermark* does with a scope it was not minted
        // under.
        new LoadProgressRepository().commit(dsl(), flowId, TASK, SideLabel.B, SCOPE,
                scopeOf("""
                {"scope": {"B": {"project": "OPS"}}}"""), Optional.empty());
        cycle(external).run(flowId, dsl());

        assertThat(external.sinceAskedFor())
                .as("the stored bound was a position in an enumeration that no longer exists; "
                        + "resuming past it would skip every newly covered record that changed before it")
                .containsExactly(Instant.EPOCH, Instant.EPOCH);
    }

    /**
     * Stand run E2E-20260929-1, Н-2: the backfill's empty cursor belongs to the
     * scope it was minted under. After a filter edit it still reads as drained,
     * and the poll — whose own watermark the same edit forgot — used to open on
     * it and create everything the new scope added in one tick, under its own
     * budget, before the backfill's batch budget ever applied.
     */
    @Test
    void aBackfillDrainedUnderTheOldScopeDoesNotOpenPollingUnderTheNewOne() {
        UUID flowId = flowWith("""
                {"scope": {"B": {"project": "KL"}}}""");
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", NOON);

        cycle(external).run(flowId, dsl());
        replaceDocument(flowId, """
                {"scope": {"B": {"project": "OPS"}}}""");
        cycle(external).run(flowId, dsl());

        assertThat(external.sinceAskedFor())
                .as("the side has not been read through under the scope the flow declares now, "
                        + "so steady state must wait for the backfill to re-enumerate it")
                .hasSize(1);
    }

    /** Task 3.1a: the scope comes from FlowSelection, never from the call site. */
    @Test
    void theScopeHandedToTheConnectorIsTheOneTheFlowDeclares() {
        UUID flowId = flowWith("""
                {"scope": {"B": {"project": "KL"}}}""");
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", NOON);

        cycle(external).run(flowId, dsl());

        assertThat(external.scopesAskedFor())
                .as("an empty descriptor chosen at the call site is how a pass came to read records "
                        + "the flow never selected")
                .singleElement()
                .satisfies(scope -> assertThat(scope.asJson().path("project").asText()).isEqualTo("KL"));
    }

    /**
     * The budget is the <em>flow's</em> per cycle and is shared equally between
     * the (selection, side) pairs it polls, so this flow's one selection over
     * two sides gives each side half of it. Four, so that side B's half is the
     * two records this is about; spent first-come instead, one busy side would
     * take the lot and the other would never be polled.
     */
    @Test
    void aCycleStopsAtItsRecordBudgetAndTheNextOnePicksUpWhereItLeftOff() {
        UUID flowId = flowWith("{}");
        PollingFakeConnector external = PollingFakeConnector.paging(1)
                .holding("EXT-1", NOON.plusSeconds(60))
                .holding("EXT-2", NOON.plusSeconds(120))
                .holding("EXT-3", NOON.plusSeconds(180));

        cycle(external, 4, polled::add).run(flowId, dsl());

        assertThat(polled)
                .as("a cycle that drained an unbounded first listing would hold the flow's advisory "
                        + "lock against its own backfill (D34)")
                .hasSize(2);
        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.B, SCOPE))
                .hasValueSatisfying(recorded ->
                        assertThat(recorded.value()).isEqualTo(NOON.plusSeconds(120)));
    }

    /**
     * CD-1 again, from the other side: nothing observed means nothing to derive
     * a watermark from. Substituting the clock here is exactly the mistake that
     * would make the next window start after records that had not become
     * visible yet.
     */
    @Test
    void aCycleThatObservesNothingLeavesTheWatermarkAlone() {
        UUID flowId = flowWith("{}");
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", NOON);

        cycle(external).run(flowId, dsl());
        Instant afterFirst = watermarks.find(dsl(), flowId, TASK, SideLabel.B, SCOPE)
                .orElseThrow().value();
        cycleAt(external, NOON.plusSeconds(86_400)).run(flowId, dsl());

        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.B, SCOPE))
                .hasValueSatisfying(recorded -> assertThat(recorded.value()).isEqualTo(afterFirst));
    }

    /** Task 8.0b / D127: an edit reaches a flow as stop → replace → start, and a tick reads the document it runs on. */
    @Test
    void everyTickReadsTheStoredDocumentAgain() {
        UUID flowId = flowWith("""
                {"changeDetection": {"overlapWindow": "PT1M"}}""");
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", NOON);

        cycle(external).run(flowId, dsl());
        replaceDocument(flowId, """
                {"changeDetection": {"overlapWindow": "PT30M"}}""");
        cycle(external).run(flowId, dsl());

        assertThat(external.sinceAskedFor())
                .containsExactly(Instant.EPOCH, NOON.minus(Duration.ofMinutes(30)));
    }

    /**
     * A flow reads <em>both</em> of its systems, and the two move at their own
     * rates. One cursor row for two passes means the second resumes at the
     * first's position and skips what lies between (D78).
     */
    @Test
    void bothSidesOfTheFlowArePolledAndKeepTheirOwnWatermarks() {
        UUID flowId = flowWith("{}");
        PollingFakeConnector own = PollingFakeConnector.empty().holding("OWN-1", NOON.plusSeconds(600));
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", NOON);

        cycleOver(own, external, 100, polled::add, NOON.plusSeconds(10_000)).run(flowId, dsl());

        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.A, SCOPE))
                .hasValueSatisfying(recorded ->
                        assertThat(recorded.value()).isEqualTo(NOON.plusSeconds(600)));
        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.B, SCOPE))
                .hasValueSatisfying(recorded -> assertThat(recorded.value()).isEqualTo(NOON));
    }

    @Test
    @DisplayName("CD-20.1: сторона polled: false не перечисляется ни разу, её записи до стока не доходят")
    void aSideDeclaredUnpolledIsNeverEnumerated() {
        UUID flowId = flowWith(true, "{}");
        PollingFakeConnector own = PollingFakeConnector.empty().holding("OWN-1", NOON.plusSeconds(600));
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", NOON);

        cycleOver(own, external, 100, polled::add, NOON.plusSeconds(10_000)).run(flowId, dsl());

        assertThat(own.sinceAskedFor())
                .as("перечисление изменений для такой стороны не вызывается ни на первом такте, ни"
                        + " на каком другом")
                .isEmpty();
        assertThat(polled)
                .as("ни одной записи своей стороны — значит, и ни одной пары по ним")
                .extracting(LoadedRecord::side)
                .containsOnly(SideLabel.B);
    }

    @Test
    @DisplayName("CD-20.4: весь бюджет записей достаётся оставшейся единице опроса")
    void theWholeRecordBudgetGoesToTheUnitsThatArePolled() {
        UUID flowId = flowWith(true, "{}");
        PollingFakeConnector external = PollingFakeConnector.paging(1);
        for (int i = 0; i < 6; i++) {
            external.holding("EXT-" + i, NOON.plusSeconds(i));
        }

        cycleOver(PollingFakeConnector.empty(), external, 6, polled::add, NOON.plusSeconds(10_000))
                .run(flowId, dsl());

        assertThat(polled)
                .as("опрашиваемых единиц одна, и она получает все шесть — доля выключенной стороны"
                        + " неистраченной не остаётся: это был бы дроссель, которого никто не"
                        + " настраивал")
                .hasSize(6);
    }

    @Test
    @DisplayName("CD-20.2, SEL-4.2: вотермарка и скоуп переживают выключение и возврат опроса")
    void theWatermarkAndTheScopeSurviveTheSideBeingSwitchedOffAndOnAgain() {
        String sections = """
                {"changeDetection": {"overlapWindow": "PT10M"}, "scope": {"A": {"space": "OWN"}}}""";
        UUID flowId = flowWith(false, sections);
        PollingFakeConnector own = PollingFakeConnector.empty().holding("OWN-1", NOON.plusSeconds(600));
        PollingFakeConnector external = PollingFakeConnector.empty();
        Watermark before;

        cycleOver(own, external, 100, polled::add, NOON.plusSeconds(10_000)).run(flowId, dsl());
        before = watermarks.find(dsl(), flowId, TASK, SideLabel.A, SCOPE).orElseThrow();

        replaceDocument(flowId, true, sections);
        cycleOver(own, external, 100, polled::add, NOON.plusSeconds(20_000)).run(flowId, dsl());

        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.A, SCOPE))
                .as("строка не удаляется и не обнуляется: перечисление то же, оно приостановлено")
                .hasValueSatisfying(stored -> {
                    assertThat(stored.value()).isEqualTo(before.value());
                    assertThat(stored.advancedAt()).isEqualTo(before.advancedAt());
                    assertThat(stored.scopeDescriptor()).isEqualTo(before.scopeDescriptor());
                });

        replaceDocument(flowId, false, sections);
        cycleOver(own, external, 100, polled::add, NOON.plusSeconds(30_000)).run(flowId, dsl());

        assertThat(own.sinceAskedFor())
                .as("после возврата — с сохранённой отметки минус окно перекрытия, а не с начала"
                        + " времён: забытая строка стоила бы перечитывания всей истории")
                .containsExactly(Instant.EPOCH, NOON.plusSeconds(600).minus(Duration.ofMinutes(10)));
        assertThat(own.scopesAskedFor())
                .as("и по тому же скоупу — он пережил выключение, не будучи ни удалён, ни прочитан")
                .allSatisfy(scope -> assertThat(scope.asJson().path("space").asText()).isEqualTo("OWN"));
    }

    /**
     * Task 8.1a: the D69 sweep runs as part of the cycle. Both its halves ship
     * in {@code entity-pair-lifecycle} and neither has a caller there, because
     * between them sits reading the pair's record — which is this capability's.
     */
    @Test
    void theCycleReevaluatesThisFlowsSuppressedPairs() {
        UUID flowId = flowWith("""
                {"skipRules": [{"condition": "status = 'draft'", "appliesTo": "toOwn"}]}""");
        configs.save(dsl(), flowId, document("""
                {"skipRules": [{"condition": "status = 'archived'", "appliesTo": "toOwn"}]}"""), 1);
        PairLifecycle lifecycle = new PairLifecycle(
                Clock.fixed(NOON, ZoneOffset.UTC), DeferredOperations.unavailable());
        EntityPair suppressed = lifecycle.skip(dsl(), lifecycle.createPending(
                dsl(), new EntityPairIdentity(flowId, TASK, null, "EXT-1")).id(), 1L);
        PollingFakeConnector external =
                PollingFakeConnector.empty().holdingWithStatus("EXT-1", NOON, "draft");

        cycle(external).run(flowId, dsl());

        assertThat(new EntityPairRepository().find(dsl(), suppressed.id()))
                .as("a rule edit must reach a suppressed pair without waiting for its record to change")
                .hasValueSatisfying(pair -> assertThat(pair.state()).isEqualTo(PairState.PENDING));
    }

    /**
     * The cycle is <em>steady-state</em> change detection (F17), and a selection
     * whose source side is still being enumerated by its backfill is not in
     * steady state. Polling it would re-run that enumeration from the beginning
     * of time under the same advisory lock the backfill needs — the two passes
     * reading the same records, competing for the one lock (D34), and creating
     * the same counterparts by turns.
     */
    @Test
    void aSelectionWhoseBackfillHasNotDrainedItsSourceIsNotPolledYet() {
        UUID flowId = backfillingFlowWith("{}");
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", NOON);
        new LoadProgressRepository().commit(dsl(), flowId, TASK, SideLabel.B, SCOPE,
                ScopeDescriptor.everything(), Optional.of(new PageCursor("half-way")));

        cycle(external).run(flowId, dsl());

        assertThat(external.sinceAskedFor())
                .as("the backfill is still paging this side; a second pass over it is duplicated work, "
                        + "not detection")
                .isEmpty();
        assertThat(polled).isEmpty();
    }

    @Test
    void aSelectionWhoseSourceHasDrainedIsPolledOnBothSides() {
        UUID flowId = flowWith("{}");
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", NOON);

        cycle(external).run(flowId, dsl());

        assertThat(polled).extracting(record -> record.entity().id()).containsExactly("EXT-1");
    }

    /**
     * CD-14.1 / D2. Polling is a sampler, and its resolution is the interval:
     * a record that moved through several states between two cycles is seen
     * once, in the state it ended in. Per-revision replay is the exception and
     * belongs elsewhere — to `initial-load` at creation, to
     * `revision-replay-steady-state` under `replayUpdateRevisions`.
     */
    @Test
    void aRecordThatPassedThroughSeveralStatesBetweenCyclesIsSeenOnceInItsFinalState() {
        UUID flowId = flowWith("{}");
        PollingFakeConnector external = PollingFakeConnector.empty();
        cycle(external).run(flowId, dsl());

        // Three edits, all between this cycle and the next.
        external.holdingWithStatus("EXT-1", NOON.plusSeconds(60), "open");
        external.holdingWithStatus("EXT-1", NOON.plusSeconds(120), "in-progress");
        external.holdingWithStatus("EXT-1", NOON.plusSeconds(180), "done");

        cycle(external).run(flowId, dsl());

        assertThat(polled)
                .as("the intermediate states were never visible to a poll, and the platform does not "
                        + "pretend otherwise")
                .singleElement()
                .satisfies(record -> assertThat(
                        record.entity().nativePayload().path("status").asText()).isEqualTo("done"));
    }

    /**
     * CD-14.2 / D3. A record that has simply stopped appearing is not a
     * confirmed deletion: polling cannot tell "deleted" from "no longer matches
     * the scope", "moved out of the window" or "the source did not return it
     * this time". Acting on the absence belongs to the reconciliation pass
     * `deletions` owns; here the pair is left exactly as it is.
     */
    @Test
    void aRecordThatVanishesFromTheSourceIsNotTreatedAsADeletion() {
        UUID flowId = flowWith("{}");
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", NOON);
        PairLifecycle lifecycle = new PairLifecycle(
                Clock.fixed(NOON, ZoneOffset.UTC), DeferredOperations.unavailable());
        EntityPair pair = lifecycle.createPending(
                dsl(), new EntityPairIdentity(flowId, TASK, null, "EXT-1"));
        cycle(external).run(flowId, dsl());

        external.nolongerHolding("EXT-1");
        polled.clear();
        cycle(external).run(flowId, dsl());

        assertThat(polled).isEmpty();
        assertThat(new EntityPairRepository().find(dsl(), pair.id()))
                .as("absence from a listing is not evidence of anything; a pair moved to DELETED on "
                        + "it could not be moved back")
                .hasValueSatisfying(after -> assertThat(after.state()).isEqualTo(PairState.PENDING));
    }

    /**
     * CD-14.2 / D14, from the other side: a record the source itself marks
     * deleted must not be created on the counterpart.
     *
     * <p>The absence case above is the one polling cannot interpret. This is the
     * one it can — {@code listChanged} is the documented place a system that
     * keeps deletion markers reports them, and {@code ExternalEntity.deleted} is
     * what carries it. Handed to the creation path it would build a live record
     * on the other side for something that is gone and pair the two permanently
     * (F13), which nothing later can undo. Carrying the deletion across is
     * {@code deletions}'; not acting on a tombstone as though it were a change
     * is this cycle's.
     */
    @Test
    void aRecordItsSourceReportsDeletedIsNotHandedToTheCreationPath() {
        UUID flowId = flowWith("{}");
        PollingFakeConnector external = PollingFakeConnector.empty()
                .holding("EXT-1", NOON)
                .holdingTombstone("EXT-GONE", NOON.plusSeconds(60));

        cycle(external).run(flowId, dsl());

        assertThat(polled).extracting(record -> record.entity().id())
                .as("a counterpart created for a tombstone is a live record for something that does "
                        + "not exist, paired for ever")
                .containsExactly("EXT-1");
        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.B, SCOPE))
                .as("counted all the same: a bound held back at the tombstone would re-read it for "
                        + "ever, and nothing is ever going to act on it")
                .hasValueSatisfying(recorded ->
                        assertThat(recorded.value()).isEqualTo(NOON.plusSeconds(60)));
    }

    /**
     * CD-2 / the reason {@code advanced_at} is a column of its own: a cycle that
     * observed nothing still says it ran.
     *
     * <p>A source whose records have all been deleted or moved out of scope
     * returns an empty listing every cycle. The bound cannot move — there is
     * nothing in the data to move it to, and substituting the clock is what D37
     * forbids — but the row must still show a recent {@code advanced_at}, or it
     * is indistinguishable from a flow that stopped polling days ago. Those two
     * readings are the whole reason the column exists.
     */
    @Test
    void aCycleThatObservesNothingStillRecordsThatItRan() {
        UUID flowId = flowWith("{}");
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", NOON);
        cycleAt(external, NOON.plusSeconds(60)).run(flowId, dsl());

        external.nolongerHolding("EXT-1");
        cycleAt(external, NOON.plusSeconds(600)).run(flowId, dsl());

        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.B, SCOPE))
                .hasValueSatisfying(recorded -> {
                    assertThat(recorded.value())
                            .as("nothing was observed, so nothing in the data could move the bound")
                            .isEqualTo(NOON);
                    assertThat(recorded.advancedAt())
                            .as("but the cycle ran, and an operator reading this row has to be able "
                                    + "to tell a quiet source from a flow that stopped polling")
                            .isEqualTo(NOON.plusSeconds(600));
                });
    }

    /** And a side that has never observed anything gets no row out of it. */
    @Test
    void aQuietCycleOnASideThatNeverObservedAnythingWritesNoRow() {
        UUID flowId = flowWith("{}");

        cycle(PollingFakeConnector.empty()).run(flowId, dsl());

        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.B, SCOPE))
                .as("a row's presence means a cycle has observed something here — which is what "
                        + "`advanced_at` is read against and what forgetting a scope deletes")
                .isEmpty();
    }

    /**
     * The record budget is shared out between the sides a cycle polls, so a side
     * that changes faster than the whole budget cannot starve the others.
     *
     * <p>Spent first-come in a fixed order, side B of the first selection would
     * take all of it every cycle and side A — the flow's own system, whose
     * changes F17 exists to find — would never be polled at all. Permanently,
     * and without a signal: a side that is never polled writes no watermark row,
     * so it registers no staleness gauge either.
     */
    @Test
    void oneBusySideCannotConsumeTheWholeCycleAndStarveTheOther() {
        UUID flowId = flowWith("{}");
        PollingFakeConnector own = PollingFakeConnector.empty().holding("OWN-1", NOON);
        PollingFakeConnector external = PollingFakeConnector.empty();
        for (int i = 0; i < 20; i++) {
            external.holding("EXT-" + i, NOON.plusSeconds(i));
        }

        cycleOver(own, external, 4, polled::add, NOON.plusSeconds(10_000)).run(flowId, dsl());

        assertThat(polled).extracting(record -> record.side())
                .as("both sides are read in the same cycle; the busy one gets its share and no more")
                .contains(SideLabel.A, SideLabel.B);
        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.A, SCOPE))
                .as("the own side's own bound, which only exists if it was actually polled")
                .isPresent();
    }

    /**
     * LINK-25: the link bound is a <em>cycle's</em>, so a flow's selections
     * share it out rather than each getting the whole of it.
     *
     * <p>Handed whole to each, it bounds nothing of the sort: a flow with four
     * selections writes up to four times the number, every one of them an
     * external {@code update} and, for a row the applying half recorded, a read
     * back on top — all under the flow's advisory lock (D34) with only the
     * deadline to stop it.
     */
    @Test
    void theLinkBudgetIsSharedOutBetweenTheSelectionsRatherThanGivenToEach() {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {}, "epic": {}}}"""), 0);
        for (String selection : List.of("task", "epic")) {
            new LoadProgressRepository().commit(dsl(), flowId, selection, SideLabel.B, SCOPE,
                    FlowSelection.of(FlowConfigEnvelope.of(read("""
                            {"sides": {"A": {"connector": "own-system", "own": true},
                                       "B": {"connector": "jira"}},
                             "selections": {"task": {}, "epic": {}}}""")), selection)
                            .scopeFor(SideLabel.B),
                    Optional.empty());
        }
        RecordingAttacher attacher = new RecordingAttacher();

        cycleAttaching(attacher, 4).run(flowId, dsl());

        assertThat(attacher.budgets)
                .as("an equal share each, and the cycle's bound is what the two of them add up to")
                .containsExactly(2, 2);
    }

    /** A {@link LinkAttacher} that records the bound each selection was given. */
    private static final class RecordingAttacher implements LinkAttacher {

        private final List<Integer> budgets = new ArrayList<>();

        @Override
        public int attach(UUID flowId, String selection, LinkOrigin origin, int records,
                Instant deadline, org.jooq.DSLContext lockedContext) {
            budgets.add(records);
            return 0;
        }
    }

    private PollMergeCycle cycleAttaching(LinkAttacher attacher, int links) {
        Connector own = PollingFakeConnector.empty();
        Connector external = PollingFakeConnector.empty();
        Instant now = NOON.plusSeconds(10_000);
        return new PollMergeCycle(
                configs,
                Connectors.of(Map.of("own-system", own, "jira", external)),
                watermarks,
                new LoadProgressRepository(),
                new EntityPairRepository(),
                (record, context) -> { polled.add(record); return false; },
                ChangeApplication.none(),
                attacher,
                new PollBudget(100, 100, 100, 100, links, 100, Duration.ofHours(1)),
                new SkippedPairSweep(
                        Connectors.of(Map.of("own-system", own, "jira", external)),
                        new PairLifecycle(Clock.fixed(now, ZoneOffset.UTC), DeferredOperations.unavailable()),
                        (ctx, incident) -> { },
                        Clock.fixed(now, ZoneOffset.UTC)),
                IncidentReview.none(),
                IncidentClosing.none(),
                IncidentThreshold.none(),
                ChangeDetectionMetrics.none(),
                Clock.fixed(now, ZoneOffset.UTC));
    }

    // --- wiring -----------------------------------------------------------

    /**
     * OPS-18.2: the two steps {@code operator-console} adds to a tick spend
     * bounds of their own, and neither is deducted from the record budget.
     *
     * <p>Not a nicety. A backlog of incidents deducted from the record budget
     * leaves the tick with nothing to poll with, so the flow stops detecting
     * changes altogether — which is the defect the suppressed-pair sweep
     * already paid for once, arrived at from a third direction.
     */
    @Test
    void theIncidentStepsDoNotSpendTheRecordBudget() {
        UUID flowId = flowWith("{}");
        PollingFakeConnector external = PollingFakeConnector.empty()
                .holding("EXT-1", NOON).holding("EXT-2", NOON).holding("EXT-3", NOON);
        RecordingReview review = new RecordingReview();

        cycleReviewing(external, 3, review).run(flowId, dsl());

        assertThat(polled)
                .as("every record the budget allows is still polled, whatever the review did")
                .hasSize(3);
        assertThat(review.decisionBudgets).containsExactly(3);
        assertThat(review.incidentBudgets)
                .as("each step gets its own bound rather than what the poll left over")
                .containsExactly(3);
    }

    /** An {@link IncidentReview} that records the bounds it was given. */
    private static final class RecordingReview implements IncidentReview {

        private final List<Integer> decisionBudgets = new ArrayList<>();
        private final List<Integer> incidentBudgets = new ArrayList<>();

        @Override
        public int applyAcceptedDecisions(
                UUID flowId, long version, int budget, Instant deadline, org.jooq.DSLContext dsl) {
            decisionBudgets.add(budget);
            // As if it had used the whole of its own bound: the poll after it
            // must be unaffected, which is the point of the test.
            return budget;
        }

        @Override
        public int reevaluateOutdatedIncidents(
                UUID flowId, long version, int budget, Instant deadline, org.jooq.DSLContext dsl) {
            incidentBudgets.add(budget);
            return budget;
        }
    }

    private PollMergeCycle cycleReviewing(Connector external, int records, IncidentReview review) {
        Connectors connectors =
                Connectors.of(Map.of("own-system", PollingFakeConnector.empty(), "jira", external));
        Instant now = NOON.plusSeconds(10_000);
        return new PollMergeCycle(
                configs,
                connectors,
                watermarks,
                new LoadProgressRepository(),
                new EntityPairRepository(),
                (record, context) -> polled.add(record),
                PollBudget.of(records, Duration.ofHours(1)),
                new SkippedPairSweep(
                        connectors,
                        new PairLifecycle(Clock.fixed(now, ZoneOffset.UTC), DeferredOperations.unavailable()),
                        (ctx, incident) -> { },
                        Clock.fixed(now, ZoneOffset.UTC)),
                review,
                IncidentClosing.none(),
                org.tasksyncronizer.core.operatorconsole.IncidentThreshold.none(),
                ChangeDetectionMetrics.none(),
                Clock.fixed(now, ZoneOffset.UTC));
    }

    private PollMergeCycle cycle(Connector external) {
        return cycle(external, polled::add);
    }

    private PollMergeCycle cycle(Connector external, java.util.function.Consumer<LoadedRecord> onRecord) {
        return cycle(external, 100, onRecord);
    }

    private PollMergeCycle cycle(
            Connector external, int records, java.util.function.Consumer<LoadedRecord> onRecord) {
        return cycleOver(PollingFakeConnector.empty(), external, records, onRecord, NOON.plusSeconds(10_000));
    }

    private PollMergeCycle cycleAt(Connector external, Instant now) {
        return cycleOver(PollingFakeConnector.empty(), external, 100, polled::add, now);
    }

    private PollMergeCycle cycleOver(
            Connector own,
            Connector external,
            int records,
            java.util.function.Consumer<LoadedRecord> onRecord,
            Instant now) {

        return new PollMergeCycle(
                configs,
                Connectors.of(Map.of("own-system", own, "jira", external)),
                watermarks,
                new LoadProgressRepository(),
                new EntityPairRepository(),
                (record, context) -> { onRecord.accept(record); return false; },
                PollBudget.of(records, Duration.ofHours(1)),
                new SkippedPairSweep(
                        Connectors.of(Map.of("own-system", own, "jira", external)),
                        new PairLifecycle(Clock.fixed(now, ZoneOffset.UTC), DeferredOperations.unavailable()),
                        (ctx, incident) -> { },
                        Clock.fixed(now, ZoneOffset.UTC)),
                ChangeDetectionMetrics.none(),
                Clock.fixed(now, ZoneOffset.UTC));
    }

    /**
     * A flow whose own system is side A, whose external side B is served by a
     * fake, and whose backfill has already read that side through.
     *
     * <p>The drained cursor is part of the fixture rather than of each test,
     * because it is the state every one of these tests is about: steady-state
     * polling begins where the backfill leaves off (F17). The one test that
     * cares about the other side of that line writes its own cursor.
     */
    private UUID flowWith(String selectionSections) {
        return flowWith(false, selectionSections);
    }

    /** The same, with the own side declared {@code polled: false} when {@code ownUnpolled}. */
    private UUID flowWith(boolean ownUnpolled, String selectionSections) {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, document(ownUnpolled, selectionSections), 0);
        new LoadProgressRepository().commit(dsl(), flowId, TASK, SideLabel.B, SCOPE,
                scopeOf(selectionSections), Optional.empty());
        return flowId;
    }

    /** The same flow, with no backfill cursor at all — its source is still being read. */
    private UUID backfillingFlowWith(String selectionSections) {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, document(selectionSections), 0);
        return flowId;
    }

    /**
     * The scope the drained cursor is recorded under — the flow's own, so that
     * marking the backfill finished does not itself look like a scope change to
     * the watermark's own comparison.
     */
    private ScopeDescriptor scopeOf(String selectionSections) {
        return FlowSelection.of(FlowConfigEnvelope.of(document(selectionSections)), TASK)
                .scopeFor(SideLabel.B);
    }

    private void replaceDocument(UUID flowId, String selectionSections) {
        replaceDocument(flowId, false, selectionSections);
    }

    private void replaceDocument(UUID flowId, boolean ownUnpolled, String selectionSections) {
        long version = configs.versionOf(dsl(), flowId).orElseThrow();
        configs.save(dsl(), flowId, document(ownUnpolled, selectionSections), version);
    }

    private static JsonNode document(String selectionSections) {
        return document(false, selectionSections);
    }

    private static JsonNode document(boolean ownUnpolled, String selectionSections) {
        return read("""
                {"sides": {"A": {"connector": "own-system", "own": true%s},
                           "B": {"connector": "jira"}},
                 "selections": {"task": %s}}""".formatted(
                        ownUnpolled ? ", \"polled\": false" : "", selectionSections));
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
