package org.tasksyncronizer.core.conflictresolution;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.CapturedLogs;
import org.tasksyncronizer.core.changeapplication.DiscardedValue;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 2.4 (OCC-2): the tick that confirms an event after which a field's count
 * over the window is above the declared threshold writes one {@code WARN} —
 * naming the flow, the field, the count and the threshold, never a value — and
 * nothing else: no incident, no stop, and nothing at or below the threshold.
 */
class MasterAlertWarningTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.SECONDS);
    private static final String SECRET_VALUE = "what the slave held";

    private final MasterTieBreak rule =
            new MasterTieBreak(new DiscardedValueRepository(Clock.fixed(NOW, ZoneOffset.UTC)));

    @Test
    @DisplayName("OCC-2.1: the event that takes a field above the threshold is warned about, once")
    void theEventAboveTheThresholdWritesOneWarn() {
        UUID flowId = flowWithAlert(1);
        UUID pairId = newPair(flowId);

        List<ILoggingEvent> first = resolveAndConfirm(flowId, pairId, NOW.minusSeconds(20));
        List<ILoggingEvent> second = resolveAndConfirm(flowId, pairId, NOW.minusSeconds(10));

        assertThat(warnings(first)).as("one event over a threshold of one is at it, not above").isEmpty();
        assertThat(warnings(second)).hasSize(1);
        String line = warnings(second).getFirst().getFormattedMessage();
        assertThat(line).contains(flowId.toString()).contains("status").contains("2").contains("1");
        assertThat(line).as("business values are never logged").doesNotContain(SECRET_VALUE);
    }

    @Test
    @DisplayName("OCC-2.2: with no threshold declared nothing is warned about")
    void noThresholdNoWarn() {
        UUID flowId = flow("\"master\": {\"side\": \"B\"},");
        UUID pairId = newPair(flowId);
        resolveAndConfirm(flowId, pairId, NOW.minusSeconds(20));

        assertThat(warnings(resolveAndConfirm(flowId, pairId, NOW.minusSeconds(10)))).isEmpty();
    }

    @Test
    @DisplayName("OCC-2: a stopped batch is an event of the same count, written confirmed")
    void aStoppedBatchAboveTheThresholdIsWarnedAbout() {
        UUID flowId = flowWithAlert(1);
        UUID pairId = newPair(flowId);
        resolveAndConfirm(flowId, pairId, NOW.minusSeconds(20));

        List<ILoggingEvent> logs = CapturedLogs.of(MasterTieBreak.class, () -> rule.recordDiscarded(
                dsl(), DiscardedValue.replayStopped(flowId, TASK, pairId, "status", NOW.minusSeconds(5))));

        assertThat(warnings(logs)).hasSize(1);
    }

    @Test
    @DisplayName("OCC-2: a master's win on a link field, confirmed by the link pass, is counted and warned about")
    void aLinkWinConfirmedByThePassIsWarnedAbout() {
        UUID flowId = flowWithAlert(1);
        UUID pairId = newPair(flowId);
        resolveAndConfirm(flowId, pairId, NOW.minusSeconds(20));
        rule.recordDiscarded(dsl(), DiscardedValue.resolvedByMaster(
                flowId, TASK, pairId, "status", TextNode.valueOf(SECRET_VALUE), NOW.minusSeconds(10)));

        List<ILoggingEvent> logs = CapturedLogs.of(MasterTieBreak.class,
                () -> rule.confirmed(dsl(), pairId, Set.of("status")));

        assertThat(warnings(logs)).hasSize(1);
    }

    @Test
    @DisplayName("OCC-2: a confirmation that confirmed nothing new says nothing")
    void aRepeatedConfirmationIsQuiet() {
        UUID flowId = flowWithAlert(1);
        UUID pairId = newPair(flowId);
        resolveAndConfirm(flowId, pairId, NOW.minusSeconds(20));
        DiscardedValue row = DiscardedValue.resolvedByMaster(
                flowId, TASK, pairId, "status", TextNode.valueOf(SECRET_VALUE), NOW.minusSeconds(10));
        rule.recordDiscarded(dsl(), row);
        rule.confirmDiscarded(dsl(), List.of(row));

        List<ILoggingEvent> again = CapturedLogs.of(MasterTieBreak.class,
                () -> rule.confirmed(dsl(), pairId, Set.of("status")));

        assertThat(warnings(again)).isEmpty();
    }

    private List<ILoggingEvent> resolveAndConfirm(UUID flowId, UUID pairId, Instant at) {
        DiscardedValue row = DiscardedValue.resolvedByMaster(
                flowId, TASK, pairId, "status", TextNode.valueOf(SECRET_VALUE), at);
        rule.recordDiscarded(dsl(), row);
        return CapturedLogs.of(MasterTieBreak.class, () -> rule.confirmDiscarded(dsl(), List.of(row)));
    }

    @Test
    @DisplayName("OCC-2: an alert out of the database's range does not take the confirming tick down")
    void anAlertOutOfRangeDoesNotFailTheConfirmation() {
        UUID flowId = flow("\"master\": {\"side\": \"B\","
                + " \"alert\": {\"eventsPerField\": 3000000000, \"window\": \"P3000000D\"}},");
        UUID pairId = newPair(flowId);
        resolveAndConfirm(flowId, pairId, NOW.minusSeconds(20));

        assertThat(warnings(resolveAndConfirm(flowId, pairId, NOW.minusSeconds(10)))).isEmpty();
    }

    private static List<ILoggingEvent> warnings(List<ILoggingEvent> logs) {
        return logs.stream().filter(event -> event.getLevel() == Level.WARN).toList();
    }

    private static UUID flowWithAlert(int eventsPerField) {
        return flow("\"master\": {\"side\": \"B\", \"alert\": {\"eventsPerField\": "
                + eventsPerField + ", \"window\": \"P7D\"}},");
    }

    private static UUID flow(String master) {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        try {
            new FlowConfigRepository().save(dsl(), flowId, MAPPER.readTree("{" + master
                    + "\"sides\": {\"A\": {\"connector\": \"sferaTasks\", \"own\": true},"
                    + " \"B\": {\"connector\": \"msTfs\"}}, \"selections\": {\"task\": {}}}"), 0);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        return flowId;
    }

    private static UUID newPair(UUID flowId) {
        return new EntityPairRepository().createPending(dsl(),
                new EntityPairIdentity(flowId, TASK, null, "EXT-" + UUID.randomUUID()), NOW).id();
    }

    private static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }
}
