package org.tasksyncronizer.core.initialload;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.CapturedLogs;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.operatorconsole.IncidentClosing;
import org.tasksyncronizer.core.operatorconsole.IncidentThreshold;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tasks 2.2–2.7: one batch of the backfill — where it reads from, where it
 * stops, and what it leaves behind for the batch after it (D36).
 *
 * <p>Every assertion here is about the seam between two batches, because that
 * is the whole point of D36: a load of a million records is not one pass that
 * must survive, it is a long series of passes none of which has to.
 */
class InitialLoadBatchTest extends AbstractInitialLoadPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";

    private final LoadProgressRepository progress = new LoadProgressRepository();
    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final List<LoadedRecord> loaded = new ArrayList<>();

    @Test
    void aBatchPagesTheSourceSideFromTheBeginningOfTimeAndCommitsWhereItGotTo() {
        UUID flowId = flowSyncingWith("jira");
        PagedFakeConnector external = PagedFakeConnector.holding(4, 2);

        batch(external, 10).run(flowId, dsl());

        assertThat(external.sinceAskedFor())
                .as("a backfill wants everything, so it asks from the beginning of time")
                .containsOnly(Instant.EPOCH);
        assertThat(loaded).extracting(record -> record.entity().id())
                .containsExactly("EXT-1", "EXT-2", "EXT-3", "EXT-4");
        assertThat(progress.find(dsl(), flowId, TASK, SideLabel.B, InitialLoadBatchHandler.DEFAULT_SCOPE))
                .as("the last page carried no next cursor, so the load has drained")
                .hasValueSatisfying(recorded -> assertThat(recorded.cursor()).isEmpty());
    }

    @Test
    void theNextBatchResumesFromTheCommittedCursorRatherThanTheFirstPage() {
        UUID flowId = flowSyncingWith("jira");
        PagedFakeConnector external = PagedFakeConnector.holding(6, 2);

        batch(external, 2).run(flowId, dsl());
        batch(external, 2).run(flowId, dsl());

        assertThat(external.cursorsAskedFor())
                .as("the second batch picks up where the first committed, not at the start")
                .containsExactly(Optional.empty(), Optional.of(new PageCursor("1")));
        assertThat(loaded).extracting(record -> record.entity().id())
                .containsExactly("EXT-1", "EXT-2", "EXT-3", "EXT-4");
    }

    @Test
    void aBatchStopsAtItsRecordBudgetAndLeavesTheRestForTheNextOne() {
        UUID flowId = flowSyncingWith("jira");
        PagedFakeConnector external = PagedFakeConnector.holding(6, 2);

        batch(external, 2).run(flowId, dsl());

        assertThat(loaded)
                .as("a batch that ran to the end of a six-record source would hold the flow's lock "
                        + "for the whole backfill")
                .hasSize(2);
        assertThat(progress.find(dsl(), flowId, TASK, SideLabel.B, InitialLoadBatchHandler.DEFAULT_SCOPE))
                .hasValueSatisfying(recorded -> assertThat(recorded.cursor()).contains(new PageCursor("1")));
    }

    @Test
    void aSelectionWhoseLoadHasDrainedIsNotReadAgain() {
        UUID flowId = flowSyncingWith("jira");
        PagedFakeConnector external = PagedFakeConnector.holding(2, 2);

        batch(external, 10).run(flowId, dsl());
        batch(external, 10).run(flowId, dsl());

        assertThat(external.cursorsAskedFor())
                .as("a finished load must not restart, or a backfilled flow reloads on every tick")
                .hasSize(1);
        assertThat(loaded).hasSize(2);
    }

    @Test
    void everyRecordIsHandedOverWithTheFlowSelectionAndSideItCameFrom() {
        UUID flowId = flowSyncingWith("jira");

        batch(PagedFakeConnector.holding(1, 1), 10).run(flowId, dsl());

        assertThat(loaded).singleElement().satisfies(record -> {
            assertThat(record.flowId()).isEqualTo(flowId);
            assertThat(record.selection()).isEqualTo(TASK);
            assertThat(record.side()).isEqualTo(SideLabel.B);
            assertThat(record.entity()).isInstanceOf(ExternalEntity.class);
        });
    }

    @Test
    void aBatchThatDiesMidPageKeepsThePagesItHadAlreadyCommitted() {
        UUID flowId = flowSyncingWith("jira");
        PagedFakeConnector external = PagedFakeConnector.holding(6, 2);

        // The process dying on the third record is the same event, from the
        // load's point of view, as a node being killed: the batch stops, and
        // whatever it committed is all that survives.
        assertThatThrownBy(() -> batch(external, 10, record -> {
            if (loaded.size() == 2) {
                throw new IllegalStateException("node killed mid-batch");
            }
            loaded.add(record);
        }).run(flowId, dsl())).isInstanceOf(IllegalStateException.class);

        assertThat(progress.find(dsl(), flowId, TASK, SideLabel.B, InitialLoadBatchHandler.DEFAULT_SCOPE))
                .as("the first page was committed before the second was read, so it is not read again")
                .hasValueSatisfying(recorded -> assertThat(recorded.cursor()).contains(new PageCursor("1")));

        loaded.clear();
        batch(external, 10).run(flowId, dsl());

        assertThat(loaded).extracting(record -> record.entity().id())
                .as("the resumed load costs at most the page that was in flight")
                .containsExactly("EXT-3", "EXT-4", "EXT-5", "EXT-6");
    }

    @Test
    void aBatchFinishesAnInterruptedReplayBeforeReadingMoreRecords() {
        UUID flowId = flowSyncingWith("jira");
        PagedFakeConnector external = PagedFakeConnector.holding(4, 2);
        List<String> order = new ArrayList<>();

        new InitialLoadBatchHandler(
                configs,
                connector -> Optional.of(external),
                progress,
                (record, context) -> order.add("load " + record.entity().id()),
                InitialLoadBatchBudget.of(10, java.time.Duration.ofHours(1)),
                java.time.Clock.fixed(Instant.parse("2026-08-19T10:00:00Z"), java.time.ZoneOffset.UTC),
                (flow, selection, side, budget, deadline, context) -> {
                    order.add("resume");
                    return 1;
                }).run(flowId, dsl());

        assertThat(order)
                .as("an entity left mid-history holds a state that never existed for long in the source; "
                        + "reading more records first leaves it there for another batch")
                .startsWith("resume");
        assertThat(order).hasSize(5);
    }

    /**
     * IL-21: the pass that creates again what a receiving system refused runs in
     * every batch, before more records are read, and in the same budget
     * (IL-6.4) — a batch that spent its budget there reads nothing new.
     */
    @Test
    void aBatchCreatesRefusedCounterpartsAgainInsideItsBudget() {
        UUID flowId = flowSyncingWith("jira");
        PagedFakeConnector external = PagedFakeConnector.holding(4, 2);
        List<String> order = new ArrayList<>();

        new InitialLoadBatchHandler(
                configs,
                connector -> Optional.of(external),
                progress,
                (record, context) -> order.add("load " + record.entity().id()),
                InitialLoadBatchBudget.of(3, java.time.Duration.ofHours(1)),
                java.time.Clock.fixed(Instant.parse("2026-08-19T10:00:00Z"), java.time.ZoneOffset.UTC),
                ReplayResumer.none(),
                LinkAttacher.none(),
                IncidentClosing.none(),
                IncidentThreshold.none(),
                (flow, selection, budget, deadline, context) -> {
                    order.add("retry refused (budget " + budget + ")");
                    return 1;
                }).run(flowId, dsl());

        assertThat(order).first().isEqualTo("retry refused (budget 3)");
        assertThat(order)
                .as("one of three spent on the retry, two left for records")
                .hasSize(3);
    }

    /**
     * Task 5.4a (OPS-11): the backfill evaluates the incident threshold itself,
     * on its own tick, rather than leaving it to the poll cycle.
     *
     * <p>Not tidiness. The explosion the threshold exists for — one refusal
     * repeating on every record — happens <em>here</em>, and this job holds the
     * flow's advisory lock for whole batches, so the poll cycle would not get
     * the lock for a long time. A flow would go on burning records against an
     * external system for exactly as long as the backfill kept winning the lock,
     * which is the behaviour the threshold was introduced to end.
     */
    @Test
    void theBackfillEvaluatesTheThresholdWithoutWaitingForAPollTick() {
        UUID flowId = flowSyncingWith("jira");
        List<UUID> enforcedFor = new ArrayList<>();

        new InitialLoadBatchHandler(
                configs,
                connector -> Optional.of(PagedFakeConnector.holding(1, 1)),
                progress,
                LoadedRecordSink.ignoring(),
                InitialLoadBatchBudget.of(10, java.time.Duration.ofHours(1)),
                java.time.Clock.fixed(Instant.parse("2026-08-19T10:00:00Z"), java.time.ZoneOffset.UTC),
                ReplayResumer.none(),
                LinkAttacher.none(),
                IncidentClosing.none(),
                (flow, document, context) -> enforcedFor.add(flow)).run(flowId, dsl());

        assertThat(enforcedFor).containsExactly(flowId);
    }

    /**
     * The batch is one phase of the transfer, and its INFO summary is where an
     * operator reads what it did: how many records it read from the source and
     * how many counterparts it created. Each counterpart itself is said at DEBUG
     * only — a large migration creates hundreds of thousands, and a line each at
     * INFO buries everything else (#96).
     */
    @Test
    void aBatchSaysAtInfoHowManyRecordsItReadAndHowManyCounterpartsItCreated() {
        UUID flowId = flowSyncingWith("jira");
        PagedFakeConnector external = PagedFakeConnector.holding(3, 2);
        InitialLoadBatchHandler batch = batch(external, 10,
                record -> { }, record -> !record.entity().id().equals("EXT-2"));

        List<ILoggingEvent> lines = CapturedLogs.of(InitialLoadBatchHandler.class,
                () -> batch.run(flowId, dsl()));

        assertThat(lines)
                .filteredOn(line -> line.getLevel() == Level.INFO)
                .extracting(ILoggingEvent::getFormattedMessage)
                .anySatisfy(message -> assertThat(message)
                        .contains("3 record(s) read", "2 counterpart(s) created"));
    }

    private InitialLoadBatchHandler batch(Connector external, int recordsPerBatch) {
        return batch(external, recordsPerBatch, loaded::add);
    }

    private InitialLoadBatchHandler batch(
            Connector external, int recordsPerBatch, java.util.function.Consumer<LoadedRecord> onRecord) {
        return batch(external, recordsPerBatch, onRecord, record -> false);
    }

    /** {@code creates} answers, per record, whether the sink created a counterpart for it. */
    private InitialLoadBatchHandler batch(
            Connector external,
            int recordsPerBatch,
            java.util.function.Consumer<LoadedRecord> onRecord,
            java.util.function.Predicate<LoadedRecord> creates) {
        return new InitialLoadBatchHandler(
                configs,
                connector -> "jira".equals(connector) ? Optional.of(external) : Optional.empty(),
                progress,
                (record, lockedContext) -> { onRecord.accept(record); return creates.test(record); },
                InitialLoadBatchBudget.of(recordsPerBatch, java.time.Duration.ofHours(1)),
                java.time.Clock.fixed(Instant.parse("2026-08-19T10:00:00Z"), java.time.ZoneOffset.UTC));
    }

    /** A flow whose own system is side A and whose external side B is served by {@code connector}. */
    private UUID flowSyncingWith(String connector) {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, document("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "%s"}},
                 "selections": {"task": {}}}""".formatted(connector)), 0);
        return flowId;
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
