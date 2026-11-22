package org.tasksyncronizer.core.coverage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.orchestration.FlowLock;
import org.tasksyncronizer.core.orchestration.FlowRepository;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Правило AGENTS.md: всё, что меняет строки {@code entity_pair} потока,
 * выполняется под его advisory lock (D34). Проход покрытия — очередное
 * намеренное исключение, и его основание не «замок не тот», а «менять нечего»:
 * проход не изменяет ни одной пары (COV-2.2, COV-11).
 *
 * <p>Проверяется, а не только записывается, ровно потому же, почему проверяются
 * пять его соседей: «взять лок и здесь тоже» выглядит очевидным приведением к
 * единообразию, а ущерб виден только отсюда — лок держится всю длительность
 * задания, и страница перечисления вставала бы в очередь за чужим тактом
 * развёртывания.
 */
class CoveragePassTakesNoFlowLockTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant NOON = Instant.parse("2026-09-15T12:00:00Z");

    private static final String DOCUMENT = """
            {"sides": {"A": {"connector": "sferaTasks", "own": true},
                       "B": {"connector": "someTracker"}},
             "selections": {"task": {"mappings": {
                "A": {"enumMap": {}, "canonFields": {"title": {"kind": "scalar"}},
                      "read": {}, "write": {"title": "name"}},
                "B": {"enumMap": {}, "canonFields": {"title": {"kind": "scalar"}},
                      "read": {"title": "summary"}, "write": {}}}}}}""";

    private DSLContext dsl;
    private MappingCoverage coverage;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        InMemoryConnector tracker = InMemoryConnector.builder().build().seedAll(List.of(
                new ExternalEntity("EXT-1", NOON, false, document("{\"summary\": \"an issue\"}"))));
        coverage = new MappingCoverage(
                dsl,
                new FlowConfigRepository(),
                new CoveragePassRepository(),
                Connectors.of(Map.of(
                        "sferaTasks", InMemoryConnector.builder().build(),
                        "someTracker", tracker)),
                RunningFlows.none(),
                CoverageUsers.empty(),
                CoverageDictionaries.none(),
                CrossFlowValueSource.noSubscriptions(),
                new CoverageBudget(100, Duration.ofSeconds(30)),
                Clock.fixed(NOON, ZoneOffset.UTC));
    }

    @Test
    @DisplayName("COV-2.2: страница перечисления читается, пока такт потока держит advisory lock")
    void aPageIsReadWhileARunningBatchHoldsTheFlowsLock() throws Exception {
        // Строка потока нужна: ключ лока — её, и без неё тест был бы зелёным,
        // ничего не заперев.
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl).create(flowId);
        new FlowConfigRepository().save(dsl, flowId, document(DOCUMENT), 0);
        CoverageUnit unit = new CoverageUnit(flowId, "task", SideLabel.B, MappingCoverage.DEFAULT_SCOPE);
        coverage.start(unit);

        CountDownLatch lockHeld = new CountDownLatch(1);
        CountDownLatch releaseLock = new CountDownLatch(1);
        AtomicReference<Boolean> ranUnderLock = new AtomicReference<>();

        Thread batch = new Thread(() -> ranUnderLock.set(new FlowLock(dataSource())
                .tryRunExclusively(flowId, locked -> {
                    lockHeld.countDown();
                    try {
                        releaseLock.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                })));
        batch.start();

        try {
            assertThat(lockHeld.await(30, TimeUnit.SECONDS)).isTrue();

            AtomicReference<CoverageOutcome> outcome = new AtomicReference<>();
            Thread operator = new Thread(() -> outcome.set(coverage.page(unit)));
            operator.start();
            operator.join(Duration.ofSeconds(20));

            assertThat(operator.isAlive())
                    .as("страница, ожидающая лока потока, всё ещё выполнялась бы здесь")
                    .isFalse();
            assertThat(outcome.get())
                    .as("накопление — собственная таблица прохода, и пишется она мимо лока"
                            + " ровно потому, что ни одной пары проход не трогает")
                    .isInstanceOf(CoverageOutcome.Paged.class);
        } finally {
            releaseLock.countDown();
            batch.join();
        }

        assertThat(ranUnderLock.get()).isTrue();
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
