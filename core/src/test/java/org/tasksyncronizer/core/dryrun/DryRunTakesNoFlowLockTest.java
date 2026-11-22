package org.tasksyncronizer.core.dryrun;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.links.LinkResolver;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.orchestration.FlowLock;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Правило AGENTS.md: всё, что меняет строки {@code entity_pair} потока,
 * выполняется под его advisory lock (D34). Пробный прогон — намеренное
 * исключение, как и операции поверхности управления: он не меняет ни одной пары
 * (DRY-1.2).
 *
 * <p>Проверяется, а не только записывается, потому что «взять лок и здесь тоже»
 * выглядит очевидным приведением к единообразию, — а ущерб виден только здесь:
 * лок держится всю длительность задания, и прогон вставал бы в очередь за
 * работающим циклом ровно тогда, когда аналитик правит документ работающего
 * потока и запускает прогон чаще всего.
 */
class DryRunTakesNoFlowLockTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String DOCUMENT = """
            {"sides": {"A": {"connector": "sferaTasks", "own": true},
                       "B": {"connector": "someTracker"}},
             "selections": {"task": {"mappings": {
                "A": {"canonFields": {"title": {"kind": "scalar"}},
                      "read": {}, "write": {"title": "name"}},
                "B": {"canonFields": {"title": {"kind": "scalar"}},
                      "read": {"title": "summary"}, "write": {}}}}}}""";

    private DSLContext dsl;
    private MappingDryRun dryRun;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        Connector tracker = InMemoryConnector.builder().build().seedAll(List.of(
                new ExternalEntity("EXT-1", Instant.parse("2026-09-06T00:00:00Z"), false,
                        document("{\"summary\": \"an issue\"}"))));
        LinkResolver resolver = new LinkResolver(new EntityPairRepository());
        dryRun = new MappingDryRun(
                Connectors.of(Map.of(
                        "sferaTasks", InMemoryConnector.builder().build(),
                        "someTracker", tracker)),
                DryRunUsers.empty(),
                // The store's own reads take no flow lock either (D34); this
                // test's subject is the connection, and an empty dictionary
                // keeps the subject to one thing.
                DryRunDictionaries.none(),
                (flowId, side, links) -> resolver.classify(dsl, flowId, side, links),
                CrossFlowValueSource.noSubscriptions());
    }

    @Test
    @DisplayName("DRY-1.2: прогон выполняется, пока такт потока держит advisory lock")
    void theRunCompletesWhileARunningBatchHoldsTheFlowsLock() throws Exception {
        // A flow row, because the lock key is that row's: without one there is
        // nothing to be exclusive on, and the test would pass by locking nothing.
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl).create(flowId);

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

            AtomicReference<DryRunOutcome> outcome = new AtomicReference<>();
            Thread analyst = new Thread(() -> outcome.set(dryRun.run(new DryRunRequest(
                    flowId, document(), "task", SideLabel.B, RecordUnderTest.byId("EXT-1")))));
            analyst.start();
            analyst.join(Duration.ofSeconds(20));

            assertThat(analyst.isAlive())
                    .as("прогон, ожидающий лока потока, всё ещё выполнялся бы здесь")
                    .isFalse();
            assertThat(outcome.get())
                    .as("резолюция связей читает entity_pair мимо лока — это безопасно ровно"
                            + " потому, что прогон в него не пишет")
                    .isInstanceOf(DryRunOutcome.Computed.class);
        } finally {
            releaseLock.countDown();
            batch.join();
        }

        assertThat(ranUnderLock.get()).isTrue();
    }

    private static JsonNode document() {
        return document(DOCUMENT);
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
