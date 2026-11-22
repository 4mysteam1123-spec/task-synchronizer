package org.tasksyncronizer.core.pairinspection;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.CredentialRefusedException;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.connector.PermissionDeniedException;
import org.tasksyncronizer.core.initialload.Connectors;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Живое чтение обеих сторон одним действием оператора, с независимыми исходами
 * (INSP-8, INSP-9).
 */
class LiveRecordReadTest extends AbstractPairInspectionPostgresTest {

    private static final String DOCUMENT = """
            {"sides": {"A": {"connector": "sferaTasks", "own": true},
                       "B": {"connector": "msTfs"}},
             "selections": {"task": {}}}""";

    private static final Instant SEEN = Instant.parse("2026-09-06T00:00:00Z");

    @Test
    @DisplayName("INSP-8.1: одна сторона ответила, другая отказала — обе видны")
    void oneSideRefusingDoesNotThrowAwayTheOther() {
        UUID flowId = newFlow(DOCUMENT);
        UUID pairId = newPair(flowId, "OWN-1", "WI-1");
        Connector own = InMemoryConnector.builder().build()
                .seedAll(List.of(new ExternalEntity("OWN-1", SEEN, false,
                        json("{\"name\": \"веха\"}"))));

        LiveRead read = readsWith(Map.of(
                "sferaTasks", own,
                "msTfs", refusing(new PermissionDeniedException("403 на чтении")))).of(pairId)
                .orElseThrow();

        assertThat(read.sideA()).isInstanceOf(SideRead.Answered.class);
        assertThat(((SideRead.Answered) read.sideA()).payload().path("name").asText())
                .isEqualTo("веха");
        assertThat(read.sideB()).isInstanceOf(SideRead.AccessDenied.class);
    }

    @Test
    @DisplayName("INSP-8: три различимых исхода на сторону")
    void thereAreThreeOutcomesAndTheyAreKeptApart() {
        UUID flowId = newFlow(DOCUMENT);
        UUID absent = newPair(flowId, "OWN-2", "WI-2");

        LiveRead read = readsWith(Map.of(
                "sferaTasks", InMemoryConnector.builder().build(),
                "msTfs", refusing(new ConnectorException("система не ответила")))).of(absent)
                .orElseThrow();

        assertThat(read.sideA()).isInstanceOf(SideRead.EmptyAnswer.class);
        assertThat(read.sideB()).isInstanceOf(SideRead.SystemUnavailable.class);
    }

    @Test
    @DisplayName("INSP-8/CONN-21: отказ по учётным данным — не отсутствие записи")
    void aCredentialRefusalIsNeverReadAsAnAbsentRecord() {
        UUID flowId = newFlow(DOCUMENT);
        UUID pairId = newPair(flowId, "OWN-3", "WI-3");

        LiveRead read = readsWith(Map.of(
                "sferaTasks", refusing(new CredentialRefusedException("404, а на деле 401")),
                "msTfs", InMemoryConnector.builder().build())).of(pairId).orElseThrow();

        assertThat(read.sideA())
                .as("отказ, прочитанный как отсутствие, доходит до оператора связной новостью"
                        + " «записи больше нет» (CONN-21)")
                .isInstanceOf(SideRead.AccessDenied.class);
    }

    @Test
    @DisplayName("INSP-8.2: двойника ещё нет — это не отказ системы")
    void aMissingCounterpartIsNotASystemsRefusal() {
        UUID flowId = newFlow(DOCUMENT);
        UUID pairId = newPair(flowId, "OWN-4", null);
        Connector own = InMemoryConnector.builder().build()
                .seedAll(List.of(new ExternalEntity("OWN-4", SEEN, false, json("{}"))));

        LiveRead read = readsWith(Map.of(
                "sferaTasks", own, "msTfs", InMemoryConnector.builder().build())).of(pairId)
                .orElseThrow();

        assertThat(read.sideA()).isInstanceOf(SideRead.Answered.class);
        assertThat(read.sideB()).isInstanceOf(SideRead.CounterpartNotCreated.class);
    }

    @Test
    @DisplayName("INSP-9.1: пустой ответ — «система вернула пусто», а не удаление")
    void anEmptyAnswerIsNeverCalledADeletion() {
        UUID flowId = newFlow(DOCUMENT);
        UUID pairId = newPair(flowId, "OWN-5", "WI-5");

        LiveRead read = readsWith(Map.of(
                "sferaTasks", InMemoryConnector.builder().build(),
                "msTfs", InMemoryConnector.builder().build())).of(pairId).orElseThrow();

        assertThat(read.sideA()).isInstanceOf(SideRead.EmptyAnswer.class);
        assertThat(SideRead.EmptyAnswer.class.getSimpleName().toUpperCase())
                .as("удаление платформа не обнаруживает вовсе: в обеих подключённых системах"
                        + " удалённая запись просто пропадает из выдачи")
                .doesNotContain("DELET");
    }

    @Test
    @DisplayName("Коннектора стороны развёртывание не обслуживает — сказано, а не молчание")
    void anUnservedConnectorIsItsOwnOutcome() {
        UUID flowId = newFlow(DOCUMENT);
        UUID pairId = newPair(flowId, "OWN-6", "WI-6");

        LiveRead read = readsWith(Map.of("sferaTasks", InMemoryConnector.builder().build()))
                .of(pairId).orElseThrow();

        assertThat(read.sideB()).isInstanceOf(SideRead.UnservedConnector.class);
    }

    @Test
    @DisplayName("Пары нет — читать нечего")
    void anUnknownPairReadsNothing() {
        assertThat(readsWith(Map.of()).of(UUID.randomUUID())).isEqualTo(Optional.empty());
    }

    private static LiveRecordReads readsWith(Map<String, Connector> connectors) {
        return new LiveRecordReads(dsl(), Connectors.of(connectors));
    }

    /** Коннектор, отказывающий на {@code get} — тем исключением, что ему дали. */
    private static Connector refusing(RuntimeException refusal) {
        return new RefusingConnector(refusal);
    }
}
