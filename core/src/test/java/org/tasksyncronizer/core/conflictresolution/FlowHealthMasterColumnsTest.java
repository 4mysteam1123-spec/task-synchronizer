package org.tasksyncronizer.core.conflictresolution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.changeapplication.DiscardedValue;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.operatorconsole.FlowHealth;
import org.tasksyncronizer.core.operatorconsole.FlowHealthRead;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.tasksyncronizer.core.jooq.tables.FormerExternalId.FORMER_EXTERNAL_ID;

/**
 * Tasks 2.2, 2.3 and 2.5: {@code v_flow_health}'s master-resolution and restore
 * columns (OCC-2, OCC-6, D73) — counted over confirmed rows, in units of the
 * event, and equal to the runbook's own SQL on the same rows.
 */
class FlowHealthMasterColumnsTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    /** The view counts against the database's clock, so rows are laid relative to it. */
    private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.SECONDS);

    private final DiscardedValueRepository journal =
            new DiscardedValueRepository(Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    @DisplayName("OCC-2.1: the worst field and the flag over a declared threshold")
    void theWorstFieldAndTheFlag() {
        UUID flowId = flowWith("\"master\": {\"side\": \"B\","
                + " \"alert\": {\"eventsPerField\": 2, \"window\": \"P7D\"}},");
        UUID pairId = newPair(flowId);
        confirmed(resolution(flowId, pairId, "status", NOW.minusSeconds(30)));
        confirmed(resolution(flowId, pairId, "status", NOW.minusSeconds(20)));
        confirmed(resolution(flowId, pairId, "status", NOW.minusSeconds(10)));
        confirmed(resolution(flowId, pairId, "title", NOW.minusSeconds(10)));

        FlowHealth row = health(flowId);

        assertThat(row.worstMasterField()).isEqualTo("status");
        assertThat(row.worstMasterFieldEvents()).isEqualTo(3);
        assertThat(row.masterEvents()).isEqualTo(4);
        assertThat(row.masterAlertEventsPerField()).isEqualTo(2);
        assertThat(row.masterAlertWindow()).isEqualTo("P7D");
        assertThat(row.masterAlertExceeded())
                .as("three events of one field over a threshold of two")
                .isTrue();
    }

    @Test
    @DisplayName("OCC-2: at the threshold is not above it")
    void atTheThresholdIsNotAboveIt() {
        UUID flowId = flowWith("\"master\": {\"side\": \"B\","
                + " \"alert\": {\"eventsPerField\": 2, \"window\": \"P7D\"}},");
        UUID pairId = newPair(flowId);
        confirmed(resolution(flowId, pairId, "status", NOW.minusSeconds(30)));
        confirmed(resolution(flowId, pairId, "status", NOW.minusSeconds(20)));

        assertThat(health(flowId).masterAlertExceeded()).isFalse();
    }

    @Test
    @DisplayName("OCC-2: rows outside the window are not counted")
    void rowsOutsideTheWindowAreNotCounted() {
        UUID flowId = flowWith("\"master\": {\"side\": \"B\","
                + " \"alert\": {\"eventsPerField\": 1, \"window\": \"PT1H\"}},");
        UUID pairId = newPair(flowId);
        confirmed(resolution(flowId, pairId, "status", NOW.minus(Duration.ofHours(3))));
        confirmed(resolution(flowId, pairId, "status", NOW.minus(Duration.ofHours(2))));
        confirmed(resolution(flowId, pairId, "status", NOW.minusSeconds(60)));

        FlowHealth row = health(flowId);

        assertThat(row.masterEvents()).isEqualTo(1);
        assertThat(row.masterAlertExceeded()).isFalse();
    }

    @Test
    @DisplayName("OCC-2.2: with no threshold the counts are filled, over all time, and the flag is false")
    void noThresholdCountsAndRaisesNoFlag() {
        UUID flowId = flowWith("\"master\": {\"side\": \"B\"},");
        UUID pairId = newPair(flowId);
        confirmed(resolution(flowId, pairId, "status", NOW.minus(Duration.ofDays(400))));
        confirmed(resolution(flowId, pairId, "status", NOW.minusSeconds(60)));

        FlowHealth row = health(flowId);

        assertThat(row.masterEvents()).isEqualTo(2);
        assertThat(row.worstMasterFieldEvents()).isEqualTo(2);
        assertThat(row.masterAlertEventsPerField()).isNull();
        assertThat(row.masterAlertExceeded()).isFalse();
    }

    @Test
    @DisplayName("CR-8.2, CR-14.3: unconfirmed rows are left out and a carried deletion is one event")
    void unconfirmedRowsAndDeletionsAreCountedInEvents() {
        UUID flowId = flowWith("");
        UUID pairId = newPair(flowId);
        UUID deleted = newPair(flowId);
        journal.record(dsl(), resolution(flowId, pairId, "status", NOW.minusSeconds(60)));
        List<DiscardedValue> destroyed = List.of(
                DiscardedValue.discardedByMasterDeletion(flowId, TASK, deleted, "title",
                        TextNode.valueOf("x"), NOW.minusSeconds(30)),
                DiscardedValue.discardedByMasterDeletion(flowId, TASK, deleted, "status",
                        TextNode.valueOf("y"), NOW.minusSeconds(30)));
        destroyed.forEach(row -> journal.record(dsl(), row));
        journal.confirm(dsl(), destroyed);
        journal.record(dsl(), DiscardedValue.replayStopped(flowId, TASK, pairId, "title",
                NOW.minusSeconds(10)));

        FlowHealth row = health(flowId);

        assertThat(row.masterEvents())
                .as("a stopped batch and one carried deletion of a two-field record: two events")
                .isEqualTo(2);
        assertThat(row.worstMasterField())
                .as("a deletion is an event of the record and not of a field, as in the runbook")
                .isEqualTo("title");
        assertThat(row.worstMasterFieldEvents()).isEqualTo(1);
    }

    @Test
    @DisplayName("OCC-2: a field a cross-flow lookup drives is out of the count (D103)")
    void aCrossFlowLookupFieldIsOutOfTheCount() {
        UUID flowId = flowWith("");
        UUID pairId = newPair(flowId);
        confirmed(resolution(flowId, pairId, "owner", NOW.minusSeconds(60)));
        confirmed(resolution(flowId, pairId, "status", NOW.minusSeconds(60)));

        FlowHealth row = health(flowId);

        assertThat(row.masterEvents()).isEqualTo(1);
        assertThat(row.worstMasterField()).isEqualTo("status");
    }

    @Test
    @DisplayName("Task 2.5: the view's numbers and the runbook's SQL agree on the same rows")
    void theViewAndTheRunbookAgree() {
        UUID flowId = flowWith("");
        UUID pairId = newPair(flowId);
        UUID deleted = newPair(flowId);
        confirmed(resolution(flowId, pairId, "status", NOW.minusSeconds(60)));
        confirmed(resolution(flowId, pairId, "status", NOW.minusSeconds(50)));
        journal.record(dsl(), resolution(flowId, pairId, "title", NOW.minusSeconds(40)));
        confirmed(DiscardedValue.discardedByMasterDeletion(flowId, TASK, deleted, "title",
                TextNode.valueOf("x"), NOW.minusSeconds(30)));

        FlowHealth row = health(flowId);
        var byField = RunbookCounts.resolutionsByField(dsl(), flowId);

        assertThat(row.worstMasterFieldEvents()).isEqualTo(byField.values().iterator().next());
        assertThat(row.worstMasterField()).isEqualTo(byField.keySet().iterator().next());
        assertThat(row.masterEvents()).isEqualTo(
                byField.values().stream().mapToLong(Long::longValue).sum()
                        + RunbookCounts.deletionsCarried(dsl(), flowId));
    }

    @Test
    @DisplayName("OCC-6.1: restores of every reason, over all time when no window is declared")
    void restoresOfEveryReasonAreCounted() {
        UUID flowId = flowWith("\"master\": {\"side\": \"B\"},");
        restore(flowId, "MASTER_RESTORE", NOW.minus(Duration.ofDays(400)));
        restore(flowId, "MASTER_RESTORE", NOW.minusSeconds(60));
        restore(flowId, "RECORD_RETURNED", NOW.minusSeconds(30));

        assertThat(health(flowId).restores()).isEqualTo(3);
    }

    @Test
    @DisplayName("OCC-6: restores are counted over master.alert.window where it is declared")
    void restoresAreCountedOverTheDeclaredWindow() {
        UUID flowId = flowWith("\"master\": {\"side\": \"B\","
                + " \"alert\": {\"eventsPerField\": 5, \"window\": \"P1D\"}},");
        restore(flowId, "MASTER_RESTORE", NOW.minus(Duration.ofDays(3)));
        restore(flowId, "RECORD_RETURNED", NOW.minusSeconds(30));

        assertThat(health(flowId).restores()).isEqualTo(1);
    }

    @Test
    @DisplayName("OCC-2: a flow with no document reads, rather than taking the whole view down")
    void aFlowWithNoDocumentReads() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);

        FlowHealth row = health(flowId);

        assertThat(row.masterEvents()).isZero();
        assertThat(row.worstMasterField()).isNull();
        assertThat(row.masterAlertExceeded()).isFalse();
    }

    @Test
    @DisplayName("OCC-2: an alert out of the database's range, stored past the save path, reads as no threshold")
    void anAlertOutOfRangeReadsAsNoThreshold() {
        for (String alert : List.of(
                "{\"eventsPerField\": 3000000000, \"window\": \"P7D\"}",
                "{\"eventsPerField\": 2.5, \"window\": \"P7D\"}",
                "{\"eventsPerField\": 5, \"window\": \"P3000000D\"}",
                "{\"eventsPerField\": 5, \"window\": \"P9999999999D\"}",
                "{\"eventsPerField\": 5, \"window\": \"PT99999999999999999999H\"}")) {
            UUID flowId = flowWith("\"master\": {\"side\": \"B\", \"alert\": " + alert + "},");
            UUID pairId = newPair(flowId);
            confirmed(resolution(flowId, pairId, "status", NOW.minusSeconds(60)));

            FlowHealth row = health(flowId);

            assertThat(row.masterAlertEventsPerField()).as(alert).isNull();
            assertThat(row.masterAlertExceeded()).as(alert).isFalse();
            assertThat(row.masterEvents()).as(alert).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("OCC-2: the largest threshold and window the section takes are read")
    void theLargestAlertTheSectionTakesIsRead() {
        UUID flowId = flowWith("\"master\": {\"side\": \"B\", \"alert\":"
                + " {\"eventsPerField\": 2147483647, \"window\": \"P999999DT999999H999999M999999S\"}},");
        UUID pairId = newPair(flowId);
        confirmed(resolution(flowId, pairId, "status", NOW.minusSeconds(60)));

        FlowHealth row = health(flowId);

        assertThat(row.masterAlertEventsPerField()).isEqualTo(Integer.MAX_VALUE);
        assertThat(row.masterAlertWindow()).isEqualTo("P999999DT999999H999999M999999S");
        assertThat(row.masterEvents()).isEqualTo(1);
    }

    @Test
    @DisplayName("DEC-8, D153: what an operator's decision destroyed counts in neither the view nor the runbook")
    void anOperatorsDecisionIsNotAMasterResolution() {
        UUID flowId = flowWith("\"master\": {\"side\": \"B\","
                + " \"alert\": {\"eventsPerField\": 1, \"window\": \"P7D\"}},");
        UUID pairId = newPair(flowId);
        confirmed(DiscardedValue.chosenByAnOperator(
                flowId, TASK, pairId, "status", TextNode.valueOf("v"), NOW.minusSeconds(30)));
        confirmed(DiscardedValue.chosenByAnOperator(
                flowId, TASK, pairId, "status", TextNode.valueOf("w"), NOW.minusSeconds(20)));
        confirmed(DiscardedValue.discardedByAnOperatorsDeletion(
                flowId, TASK, pairId, "status", TextNode.valueOf("x"), NOW.minusSeconds(10)));
        confirmed(DiscardedValue.discardedByAnOperatorsDeletion(
                flowId, TASK, pairId, "title", TextNode.valueOf("y"), NOW.minusSeconds(10)));

        FlowHealth row = health(flowId);

        assertThat(row.masterEvents())
                .as("the count measures how often the rule outweighs somebody's work; a person's"
                        + " decision folded into it would distort it as a lookup recomputation"
                        + " would (D73, D103)")
                .isZero();
        assertThat(row.worstMasterField()).isNull();
        assertThat(row.masterAlertExceeded()).isFalse();
        assertThat(RunbookCounts.resolutionsByField(dsl(), flowId)).isEmpty();
        assertThat(RunbookCounts.deletionsCarried(dsl(), flowId)).isZero();
        assertThat(DiscardedValueRows.of(dsl(), pairId))
                .as("and the journal keeps them all the same: it is the one copy of what was lost")
                .hasSize(4);
    }

    private void confirmed(DiscardedValue row) {
        journal.record(dsl(), row);
        journal.confirm(dsl(), List.of(row));
    }

    private static DiscardedValue resolution(UUID flowId, UUID pairId, String field, Instant at) {
        return DiscardedValue.resolvedByMaster(flowId, TASK, pairId, field, TextNode.valueOf("v"), at);
    }

    private static void restore(UUID flowId, String reason, Instant at) {
        dsl().insertInto(FORMER_EXTERNAL_ID)
                .set(FORMER_EXTERNAL_ID.ID, UUID.randomUUID())
                .set(FORMER_EXTERNAL_ID.FLOW_ID, flowId)
                .set(FORMER_EXTERNAL_ID.SELECTION, TASK)
                .set(FORMER_EXTERNAL_ID.PAIR_ID, UUID.randomUUID())
                .set(FORMER_EXTERNAL_ID.SIDE, "A")
                .set(FORMER_EXTERNAL_ID.EXTERNAL_ID, "OLD-" + UUID.randomUUID())
                .set(FORMER_EXTERNAL_ID.AT, at.atOffset(ZoneOffset.UTC))
                .set(FORMER_EXTERNAL_ID.REASON, reason)
                .execute();
    }

    private static FlowHealth health(UUID flowId) {
        return new FlowHealthRead().of(dsl()).stream()
                .filter(row -> row.flowId().equals(flowId))
                .findFirst().orElseThrow();
    }

    /** A flow whose document carries {@code master} as given and a cross-flow field {@code owner}. */
    private static UUID flowWith(String master) {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        new FlowConfigRepository().save(dsl(), flowId, json("{" + master
                + "\"sides\": {\"A\": {\"connector\": \"sferaTasks\", \"own\": true},"
                + " \"B\": {\"connector\": \"msTfs\"}},"
                + " \"selections\": {\"task\": {\"mappings\": {"
                + "  \"A\": {\"canonFields\": {\"owner\": {\"kind\": \"crossFlowLookup\"},"
                + "                          \"status\": {\"kind\": \"scalar\"}}},"
                + "  \"B\": {\"canonFields\": {\"status\": {\"kind\": \"scalar\"}}}}}}}"), 0);
        return flowId;
    }

    private static UUID newPair(UUID flowId) {
        return new EntityPairRepository().createPending(dsl(),
                new EntityPairIdentity(flowId, TASK, null, "EXT-" + UUID.randomUUID()), NOW).id();
    }

    private static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }

    private static JsonNode json(String text) {
        try {
            return MAPPER.readTree(text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

}
