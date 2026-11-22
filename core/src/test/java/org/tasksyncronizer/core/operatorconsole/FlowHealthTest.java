package org.tasksyncronizer.core.operatorconsole;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.pair.InMemoryDeferredOperations;
import org.tasksyncronizer.core.pair.MutableClock;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Здоровье потоков развёртывания — одно чтение, по строке на поток (OPS-20).
 *
 * <p>Собранное браузером из чтений по потоку было бы вторым определением того,
 * что считать открытым (OPS-1), и разошлось бы с представлением при первой
 * правке любого из них; кроме того, два поля этой строки по одному потоку
 * недостижимы вовсе — порог живёт в конфигурационном документе, который
 * отдаётся целиком, а непринятых решений не отдаёт ни один адрес.
 */
class FlowHealthTest extends AbstractOperatorConsolePostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant NOON = Instant.parse("2026-09-05T12:00:00Z");

    private final MutableClock clock = new MutableClock(NOON);
    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final PairLifecycle lifecycle =
            new PairLifecycle(clock, new InMemoryDeferredOperations());
    private final FlowHealthRead read = new FlowHealthRead();

    /**
     * OPS-20.1: одно чтение отвечает про всё развёртывание, и число открытых
     * инцидентов в строке — то же, что ответило бы представление по этому
     * потоку. Именно это равенство и есть смысл требования: два определения
     * «открытого» расходятся молча.
     */
    @Test
    void oneReadAnswersForEveryFlowAndItsCountMatchesTheView() {
        UUID flowId = newFlow();
        new FlowConfigRepository().save(dsl(), flowId, document(), 0);
        UUID pairId = newPair(flowId, "OWN-1");
        canonize(pairId);
        lifecycle.transition(dsl(), pairId, PairState.SYNCED);
        lifecycle.transition(dsl(), pairId, PairState.NEEDS_ATTENTION);
        raise(flowId, pairId, "titel");

        FlowHealth row = rowOf(flowId);

        Long fromTheView = dsl()
                .fetchSingle("select incidents_open from v_flow_health where flow_id = ?", flowId)
                .get(0, Long.class);
        assertThat(row.incidentsOpen()).isEqualTo(fromTheView);
        assertThat(row.incidentsOpen()).isEqualTo(1L);
        assertThat(row.incidentsOpenFlowLevel()).isZero();
        assertThat(row.causesOpen()).isEqualTo(1L);
        assertThat(row.worstCausePairs()).isEqualTo(1L);
        assertThat(row.desiredState()).isEqualTo("STOPPED");
        assertThat(row.pairsByState()).containsEntry(PairState.NEEDS_ATTENTION.name(), 1L);
        assertThat(row.decisionsPending()).isZero();
    }

    /**
     * OPS-20.2: «порог не объявлен» отличимо от любого числа. Пустое значение,
     * читаемое как «порог большой», сообщало бы обратное тому, что происходит:
     * такой поток не останавливается платформой ни при каком числе инцидентов
     * (D131).
     */
    @Test
    void aFlowWithNoThresholdIsDistinguishableFromAnyNumber() {
        UUID declared = newFlow();
        new FlowConfigRepository().save(dsl(), declared, document(), 0);
        UUID undeclared = newFlow();
        new FlowConfigRepository().save(dsl(), undeclared, documentWithoutThreshold(), 0);

        assertThat(rowOf(declared).thresholdPairsPerCause()).isEqualTo(2);
        assertThat(rowOf(undeclared).thresholdPairsPerCause()).isNull();
    }

    /**
     * OPS-20.3: развёртывание без потоков отвечает пустым перечнем, а не
     * отказом.
     *
     * <p>Опустошение идёт в транзакции, которая откатывается: контейнер
     * Postgres один на весь прогон, и вычищенное здесь насовсем унесло бы
     * фикстуры соседних тестов — молча и в зависимости от порядка запуска.
     */
    @Test
    void aDeploymentWithNoFlowsAnswersAnEmptyListRatherThanRefusing() {
        assertThatThrownBy(() -> dsl().transaction(configuration -> {
            DSLContext tx = DSL.using(configuration);
            tx.execute("truncate flow cascade");

            assertThat(read.of(tx)).isEmpty();

            throw new RollbackAfterAssertion();
        })).isInstanceOf(RollbackAfterAssertion.class);
    }

    /** Откат транзакции, в которой проверялось опустошённое развёртывание. */
    private static final class RollbackAfterAssertion extends RuntimeException {
    }

    /**
     * OPS-20.4: безымянный поток отдаёт составные ярлыка, и показывающей
     * стороне их хватает — документ она не читает.
     */
    @Test
    void anUnnamedFlowCarriesTheConstituentsOfItsLabel() {
        UUID unnamed = newFlow();
        new FlowConfigRepository().save(dsl(), unnamed, document(), 0);

        FlowHealth row = rowOf(unnamed);

        assertThat(row.name()).isNull();
        assertThat(row.sideConnectors()).containsExactly("own-system", "jira");
        assertThat(row.selectionKeys()).containsExactly(TASK);
    }

    /** Имя, заданное человеком, приезжает той же строкой (FAPI-17, UI-22). */
    @Test
    void aNamedFlowCarriesItsName() {
        UUID named = newFlow();
        new FlowConfigRepository().save(dsl(), named, document(), 0);
        dsl().execute("update flow set name = ? where id = ?", "Продукты", named);

        assertThat(rowOf(named).name()).isEqualTo("Продукты");
    }

    /**
     * Поток, заведённый и не сконфигурированный, — строка без составных, а не
     * отказ на всё развёртывание: перечень падал бы целиком из-за одного
     * потока, до которого ещё не дошли руки.
     */
    @Test
    void aFlowWithNoDocumentIsARowWithNoConstituents() {
        UUID bare = newFlow();

        FlowHealth row = rowOf(bare);

        assertThat(row.sideConnectors()).isEmpty();
        assertThat(row.selectionKeys()).isEmpty();
        assertThat(row.thresholdPairsPerCause()).isNull();
    }

    /**
     * UI-16.2: остановка ПО ПОРОГУ отличима от обычной остановки.
     *
     * <p>Читается из журнала — из записи, которую платформа делает, останавливая
     * поток сама (OPS-12.1), — а не выводится сравнением худшей причины с
     * порогом. Сравнение соврало бы на потоке, который оператор остановил сам,
     * когда порог заодно достигнут: строка сказала бы, что поток остановила
     * платформа, а «запустить и посмотреть» дало бы прямо противоположное.
     */
    @Test
    void aFlowTheePlatformStoppedIsDistinguishableFromOneAnOperatorStopped() {
        UUID byPlatform = newFlow();
        journal(byPlatform, "FLOW_STARTED", NOON);
        journal(byPlatform, "FLOW_STOPPED_BY_PLATFORM", NOON.plusSeconds(60));
        UUID byOperator = newFlow();
        journal(byOperator, "FLOW_STARTED", NOON);
        journal(byOperator, "FLOW_STOPPED", NOON.plusSeconds(60));
        UUID neverStopped = newFlow();

        assertThat(rowOf(byPlatform).stoppedByPlatform()).isTrue();
        assertThat(rowOf(byOperator).stoppedByPlatform()).isFalse();
        assertThat(rowOf(neverStopped).stoppedByPlatform()).isFalse();
    }

    /**
     * Поток, который платформа останавливала, а оператор запустил снова, —
     * обычный поток: читается ПОСЛЕДНЕЕ действие над состоянием, а не наличие
     * платформенной остановки где-то в истории.
     */
    @Test
    void aFlowStartedAgainAfterAPlatformStopIsNotAPlatformStop() {
        UUID flowId = newFlow();
        journal(flowId, "FLOW_STOPPED_BY_PLATFORM", NOON);
        journal(flowId, "FLOW_STARTED", NOON.plusSeconds(60));
        dsl().execute("update flow set state = 'ACTIVE' where id = ?", flowId);

        assertThat(rowOf(flowId).stoppedByPlatform()).isFalse();
    }

    @Test
    @DisplayName("CD-20.3: замороженная вотермарка неопрашиваемой стороны не делает поток отстающим")
    void theFrozenWatermarkOfAnUnpolledSideIsNotTheFlowsOldest() {
        UUID polledBoth = newFlow();
        new FlowConfigRepository().save(dsl(), polledBoth, document(), 0);
        UUID ownUnpolled = newFlow();
        new FlowConfigRepository().save(dsl(), ownUnpolled, read(document().toString()
                .replace("\"own\":true}", "\"own\":true,\"polled\":false}")), 0);
        for (UUID flowId : List.of(polledBoth, ownUnpolled)) {
            watermarkOn(flowId, SideLabel.A, NOON.minus(Duration.ofDays(30)));
            watermarkOn(flowId, SideLabel.B, NOON);
        }

        assertThat(rowOf(polledBoth).oldestWatermark())
                .as("у потока, опрашивающего обе стороны, самая ранняя отметка — своей стороны,"
                        + " как и прежде")
                .isEqualTo(NOON.minus(Duration.ofDays(30)));
        assertThat(rowOf(ownUnpolled).oldestWatermark())
                .as("строка приостановленного перечисления сохранена (CD-20.2), но отставанием"
                        + " потока не является: иначе он выглядел бы безнадёжно отстающим")
                .isEqualTo(NOON);
    }

    /**
     * #90. «Когда поток последний раз опрашивался» отвечало максимумом по
     * сторонам, так что сторона, чей такт падает каждый интервал, пряталась за
     * соседней, которая опрашивается исправно. Самый давний опрос по
     * опрашиваемым сторонам — то, что говорит «здесь кто-то отстал».
     */
    @Test
    @DisplayName("#90: самый давний опрос по опрашиваемым сторонам не прячется за самым свежим")
    void theLeastRecentlyPolledSideIsNotHiddenByTheOthers() {
        UUID flowId = newFlow();
        new FlowConfigRepository().save(dsl(), flowId, document(), 0);
        watermarkOn(flowId, SideLabel.A, NOON, NOON.minus(Duration.ofMinutes(40)));
        watermarkOn(flowId, SideLabel.B, NOON, NOON);

        FlowHealth row = rowOf(flowId);
        assertThat(row.lastPolledAt()).isEqualTo(NOON);
        assertThat(row.leastRecentlyPolledAt()).isEqualTo(NOON.minus(Duration.ofMinutes(40)));
    }

    @Test
    @DisplayName("#90, CD-20.3: замороженная строка неопрашиваемой стороны отставшим опросом не является")
    void theFrozenRowOfAnUnpolledSideIsNotTheLeastRecentlyPolled() {
        UUID flowId = newFlow();
        new FlowConfigRepository().save(dsl(), flowId, read(document().toString()
                .replace("\"own\":true}", "\"own\":true,\"polled\":false}")), 0);
        watermarkOn(flowId, SideLabel.A, NOON, NOON.minus(Duration.ofDays(30)));
        watermarkOn(flowId, SideLabel.B, NOON, NOON);

        assertThat(rowOf(flowId).leastRecentlyPolledAt()).isEqualTo(NOON);
    }

    private void watermarkOn(UUID flowId, SideLabel side, Instant value) {
        watermarkOn(flowId, side, value, value);
    }

    private void watermarkOn(UUID flowId, SideLabel side, Instant value, Instant polledAt) {
        new org.tasksyncronizer.core.changedetection.WatermarkRepository().advance(dsl(), flowId, TASK, side,
                org.tasksyncronizer.core.changedetection.PollMergeCycle.DEFAULT_SCOPE,
                org.tasksyncronizer.core.connector.ScopeDescriptor.everything(), value, polledAt);
    }

    private void journal(UUID flowId, String action, Instant at) {
        dsl().execute("insert into operator_journal (id, flow_id, at, action)"
                        + " values (?, ?, ?::timestamptz, ?)",
                UUID.randomUUID(), flowId, at.toString(), action);
    }

    private FlowHealth rowOf(UUID flowId) {
        return read.of(dsl()).stream()
                .filter(row -> row.flowId().equals(flowId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no health row for " + flowId));
    }

    private void raise(UUID flowId, UUID pairId, String field) {
        incidents.raise(dsl(), RaisedIncident.onPair(
                flowId, TASK, pairId, SideLabel.A, "OWN-1", null,
                IncidentDetail.of(IncidentClassifier.FIELD_MISSING, Map.of("nativeField", field))),
                clock.instant());
    }

    private static JsonNode document() {
        return read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {}},
                 "incidentThreshold": {"pairsPerCause": 2}}""");
    }

    private static JsonNode documentWithoutThreshold() {
        return read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {}}}""");
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
