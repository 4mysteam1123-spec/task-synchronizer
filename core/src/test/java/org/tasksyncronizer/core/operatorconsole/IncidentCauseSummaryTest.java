package org.tasksyncronizer.core.operatorconsole;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.ExecuteContext;
import org.jooq.ExecuteListener;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.jooq.impl.DefaultConfiguration;
import org.jooq.impl.DefaultExecuteListenerProvider;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.orchestration.UnknownFlowException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Сводка открытых инцидентов потока по причинам — одно чтение, посчитанное
 * базой (OPS-23).
 *
 * <p>Итог по классификатору нельзя сложить из строк причин: одна пара бывает
 * задета несколькими причинами одного классификатора, и сумма завысит число
 * молча. Поэтому здесь проверяется не только «что пришло», но и то, что
 * пришедшие числа не сходятся с суммой строк там, где сходиться не должны.
 */
class IncidentCauseSummaryTest extends AbstractOperatorConsolePostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant NOON = Instant.parse("2026-09-05T12:00:00Z");

    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final IncidentCauseSummaryRead read = new IncidentCauseSummaryRead();

    /** OPS-23.1: три значения — три строки причин, итог посчитан базой. */
    @Test
    void threeUnmappedValuesAreThreeCausesUnderOneTotal() {
        UUID flowId = configuredFlow(document());
        for (int i = 0; i < 3; i++) {
            unmapped(flowId, newPair(flowId, "V1-" + i), "Blocker", NOON);
        }
        for (int i = 0; i < 2; i++) {
            unmapped(flowId, newPair(flowId, "V2-" + i), "Trivial", NOON);
        }
        unmapped(flowId, newPair(flowId, "V3-0"), "Minor", NOON);

        IncidentCauseSummary summary = read.of(dsl(), flowId);

        assertThat(summary.classifiers()).singleElement().satisfies(total -> {
            assertThat(total.classifier()).isEqualTo(IncidentClassifier.VALUE_NOT_MAPPED);
            assertThat(total.pairs()).isEqualTo(6);
            assertThat(total.causes()).isEqualTo(3);
            assertThat(total.flowLevelIncidents()).isZero();
            assertThat(total.rows())
                    .extracting(cause -> cause.detail().fields().get("value"))
                    .as("ordered by pairs, most first")
                    .containsExactly("Blocker", "Trivial", "Minor");
            assertThat(total.rows())
                    .extracting(IncidentCauseSummary.Cause::pairs)
                    .containsExactly(3L, 2L, 1L);
        });
    }

    /**
     * OPS-23.2: пара, разошедшаяся по двум полям, считается каждой строкой
     * причины и один раз итогом. Сумма строк дала бы два — и это ровно то
     * завышение, ради которого итог считает база.
     */
    @Test
    void aPairUnderTwoCausesOfOneClassifierIsCountedOnceByTheTotal() {
        UUID flowId = configuredFlow(document());
        UUID pairId = newPair(flowId, "OWN-1");
        diverged(flowId, pairId, "priority", NOON);
        diverged(flowId, pairId, "status", NOON);

        IncidentCauseSummary summary = read.of(dsl(), flowId);

        assertThat(summary.classifiers()).singleElement().satisfies(total -> {
            assertThat(total.pairs()).isEqualTo(1);
            assertThat(total.causes()).isEqualTo(2);
            assertThat(total.rows()).extracting(IncidentCauseSummary.Cause::pairs)
                    .containsExactly(1L, 1L);
        });
    }

    /** OPS-23.3: расхождение по полю — одна строка с полем и числом пар. */
    @Test
    void aDivergenceIsReadAsAField() {
        UUID flowId = configuredFlow(document());
        for (int i = 0; i < 4; i++) {
            diverged(flowId, newPair(flowId, "OWN-" + i), "priority", NOON);
        }

        IncidentCauseSummary summary = read.of(dsl(), flowId);

        assertThat(summary.classifiers()).singleElement()
                .satisfies(total -> assertThat(total.rows()).singleElement().satisfies(cause -> {
                    assertThat(cause.classifier()).isEqualTo(IncidentClassifier.BOTH_SIDES_DIVERGED);
                    assertThat(cause.detail().fields()).containsEntry("canonField", "priority");
                    assertThat(cause.pairs()).isEqualTo(4);
                    assertThat(cause.occurrences()).isEqualTo(4);
                    assertThat(cause.level()).isEqualTo(IncidentLevel.PAIR);
                }));
    }

    /**
     * OPS-23.4: строка сводки связывается со строками списка отпечатком, и
     * различных пар среди строк с этим отпечатком столько же, сколько
     * называет строка сводки.
     */
    @Test
    void aSummaryRowAndTheIncidentsBearingItsFingerprintAgree() {
        UUID flowId = configuredFlow(document());
        UUID first = newPair(flowId, "OWN-1");
        UUID second = newPair(flowId, "OWN-2");
        diverged(flowId, first, "priority", NOON);
        diverged(flowId, second, "priority", NOON);
        diverged(flowId, second, "status", NOON);
        unmapped(flowId, first, "Blocker", NOON);

        IncidentCauseSummary summary = read.of(dsl(), flowId);
        List<SyncIncident> open = incidents.open(dsl(), flowId);

        List<IncidentCauseSummary.Cause> causes = summary.classifiers().stream()
                .flatMap(total -> total.rows().stream())
                .toList();
        assertThat(causes).hasSize(3).allSatisfy(cause -> assertThat(open.stream()
                        .filter(incident -> incident.classifier() == cause.classifier())
                        .filter(incident -> incident.detail().fingerprint()
                                .equals(cause.detail().fingerprint()))
                        .map(SyncIncident::pairId)
                        .distinct()
                        .count())
                .as("pairs of %s", cause.detail())
                .isEqualTo(cause.pairs()));
    }

    /** OPS-23.5: «порог не объявлен» отличимо от любого числа. */
    @Test
    void anUndeclaredThresholdIsDistinguishableFromAnyNumber() {
        UUID declared = configuredFlow(document());
        UUID undeclared = configuredFlow(documentWithoutThreshold());

        assertThat(read.of(dsl(), declared).threshold()).isEqualTo(2);
        assertThat(read.of(dsl(), undeclared).threshold()).isNull();
    }

    /**
     * OPS-23.6: инцидент без пары — причина уровня потока, а не причина,
     * задевшая ноль пар; итог называет его число.
     */
    @Test
    void anIncidentWithNoPairIsAFlowLevelCause() {
        UUID flowId = configuredFlow(document());
        denied(flowId, "403", NOON);

        IncidentCauseSummary summary = read.of(dsl(), flowId);

        assertThat(summary.classifiers()).singleElement().satisfies(total -> {
            assertThat(total.classifier()).isEqualTo(IncidentClassifier.PERMISSION_DENIED);
            assertThat(total.pairs()).isZero();
            assertThat(total.flowLevelIncidents()).isEqualTo(1);
            assertThat(total.rows()).singleElement()
                    .satisfies(cause -> assertThat(cause.level()).isEqualTo(IncidentLevel.FLOW));
        });
    }

    /** OPS-23.7: у существующего потока без открытого — пустая сводка с порогом. */
    @Test
    void aFlowWithNothingOpenAnswersAnEmptySummaryWithItsThreshold() {
        UUID flowId = configuredFlow(document());
        UUID pairId = newPair(flowId, "OWN-1");
        diverged(flowId, pairId, "priority", NOON);
        incidents.closeFor(dsl(), flowId, List.of(pairId), NOON.plusSeconds(2), NOON.plusSeconds(1));

        IncidentCauseSummary summary = read.of(dsl(), flowId);

        assertThat(summary.flowId()).isEqualTo(flowId);
        assertThat(summary.threshold()).isEqualTo(2);
        assertThat(summary.classifiers()).isEmpty();
    }

    /** OPS-23.7, вторая половина: неизвестный поток — отказ, отличимый от пустой сводки. */
    @Test
    void anUnknownFlowIsRefusedRatherThanAnsweredEmpty() {
        UUID nobody = UUID.randomUUID();

        assertThatThrownBy(() -> read.of(dsl(), nobody))
                .isInstanceOf(UnknownFlowException.class);
    }

    /**
     * OPS-23.8: классификатор с инцидентом уровня потока стоит раньше
     * классификатора, задевшего много пар, — при объявленном пороге он
     * останавливает поток при любом числе пар (OPS-11.3).
     */
    @Test
    void aFlowLevelClassifierComesBeforeOneHoldingManyPairs() {
        UUID flowId = configuredFlow(document());
        for (int i = 0; i < 5; i++) {
            unmapped(flowId, newPair(flowId, "OWN-" + i), "Blocker", NOON);
        }
        denied(flowId, "403", NOON);

        IncidentCauseSummary summary = read.of(dsl(), flowId);

        assertThat(summary.classifiers())
                .extracting(IncidentCauseSummary.ClassifierCauses::classifier)
                .containsExactly(IncidentClassifier.PERMISSION_DENIED, IncidentClassifier.VALUE_NOT_MAPPED);
    }

    /**
     * Внутри классификатора причина уровня потока стоит раньше причин уровня
     * пары (design Р6), хоть пар у неё и ноль.
     */
    @Test
    void withinAClassifierTheFlowLevelCauseComesFirst() {
        UUID flowId = configuredFlow(document());
        for (int i = 0; i < 3; i++) {
            UUID pairId = newPair(flowId, "OWN-" + i);
            incidents.raise(dsl(), RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.B, "OWN-" + i, null,
                    IncidentDetail.of(IncidentClassifier.PERMISSION_DENIED,
                            Map.of("statusCode", "403", "errorType", "WorkItemDenied"))), NOON);
        }
        denied(flowId, "401", NOON);

        IncidentCauseSummary summary = read.of(dsl(), flowId);

        assertThat(summary.classifiers()).singleElement().satisfies(total -> {
            assertThat(total.rows()).extracting(IncidentCauseSummary.Cause::level)
                    .containsExactly(IncidentLevel.FLOW, IncidentLevel.PAIR);
            assertThat(total.pairs()).isEqualTo(3);
            assertThat(total.flowLevelIncidents()).isEqualTo(1);
        });
    }

    /**
     * OPS-23.9: одна деталь на обоих уровнях — одна строка {@code PAIR},
     * инцидент уровня потока назван итогом, и классификатор поднят.
     */
    @Test
    void oneDetailOnBothLevelsIsOnePairRowWithTheFlowLevelIncidentInTheTotal() {
        UUID flowId = configuredFlow(document());
        IncidentDetail sameDetail = IncidentDetail.of(IncidentClassifier.PERMISSION_DENIED,
                Map.of("statusCode", "403", "errorType", "Forbidden"));
        incidents.raise(dsl(), RaisedIncident.onPair(flowId, TASK, newPair(flowId, "OWN-1"), SideLabel.B,
                "OWN-1", null, sameDetail), NOON);
        incidents.raise(dsl(), RaisedIncident.onFlow(flowId, sameDetail), NOON);
        for (int i = 0; i < 4; i++) {
            unmapped(flowId, newPair(flowId, "V-" + i), "Blocker", NOON);
        }

        IncidentCauseSummary summary = read.of(dsl(), flowId);

        assertThat(summary.classifiers())
                .extracting(IncidentCauseSummary.ClassifierCauses::classifier)
                .containsExactly(IncidentClassifier.PERMISSION_DENIED, IncidentClassifier.VALUE_NOT_MAPPED);
        assertThat(summary.classifiers().get(0)).satisfies(total -> {
            assertThat(total.flowLevelIncidents()).isEqualTo(1);
            assertThat(total.pairs()).isEqualTo(1);
            assertThat(total.rows()).singleElement().satisfies(cause -> {
                assertThat(cause.level()).isEqualTo(IncidentLevel.PAIR);
                assertThat(cause.pairs()).isEqualTo(1);
                assertThat(cause.occurrences()).isEqualTo(2);
            });
        });
    }

    /**
     * Строки причин, итог и порог описывают один момент (OPS-23): инцидент,
     * поднятый тактом между двумя запросами чтения, не попадает ни в одно из
     * чисел. Под уровнем по умолчанию каждый оператор брал бы свой снимок, и
     * итог назвал бы пару, которой нет ни в одной строке (design Р2).
     */
    @Test
    void anIncidentRaisedBetweenTheStatementsOfOneReadReachesNoneOfItsNumbers() {
        UUID flowId = configuredFlow(document());
        diverged(flowId, newPair(flowId, "OWN-1"), "priority", NOON);
        UUID latecomer = newPair(flowId, "OWN-2");

        AtomicBoolean raised = new AtomicBoolean();
        ExecuteListener raiseMidRead = new ExecuteListener() {
            @Override
            public void executeEnd(ExecuteContext ctx) {
                if (ctx.sql() != null && ctx.sql().contains("v_incidents_by_cause")
                        && raised.compareAndSet(false, true)) {
                    // Своим соединением из пула, с автокоммитом, — как такт на
                    // другом узле.
                    unmapped(flowId, latecomer, "Blocker", NOON.plusSeconds(1));
                }
            }
        };
        DSLContext listened = DSL.using(new DefaultConfiguration()
                .set(dataSource())
                .set(SQLDialect.POSTGRES)
                .set(new DefaultExecuteListenerProvider(raiseMidRead)));

        IncidentCauseSummary summary = read.of(listened, flowId);

        assertThat(raised).as("the incident was raised in the middle of the read").isTrue();
        assertThat(summary.classifiers())
                .extracting(IncidentCauseSummary.ClassifierCauses::classifier)
                .as("the latecomer is in none of the numbers of a read that began before it")
                .containsExactly(IncidentClassifier.BOTH_SIDES_DIVERGED);
        assertThat(read.of(dsl(), flowId).classifiers())
                .as("and is in the next read")
                .hasSize(2);
    }

    /**
     * Design Р2: «один момент» и «чтение остаётся чтением» — это то, что видит
     * сама база изнутри транзакции, а не то, что написано в коде: уровень
     * {@code repeatable read} и {@code read only}. И соединение после чтения
     * такое, каким его дали, — иначе уровень и {@code read only} достались бы
     * следующему, кто возьмёт это соединение из пула.
     *
     * <p>Состояние соединения читается до его возврата в пул, потому что пул
     * сбрасывает его сам: проверяется, что его не оставило чтение.
     */
    @Test
    void theReadIsRepeatableReadAndReadOnlyAndLeavesTheConnectionAsItFoundIt() throws SQLException {
        UUID flowId = configuredFlow(document());
        diverged(flowId, newPair(flowId, "OWN-1"), "priority", NOON);

        try (Connection connection = dataSource().getConnection()) {
            AtomicReference<List<Object>> inside = new AtomicReference<>();
            ExecuteListener observe = new ExecuteListener() {
                @Override
                public void executeEnd(ExecuteContext ctx) {
                    if (inside.get() == null) {
                        inside.set(transactionCharacteristics(DSL.using(ctx.connection(), SQLDialect.POSTGRES)));
                    }
                }
            };

            read.of(DSL.using(new DefaultConfiguration()
                    .set(connection)
                    .set(SQLDialect.POSTGRES)
                    .set(new DefaultExecuteListenerProvider(observe))), flowId);

            assertThat(inside.get())
                    .as("inside the read")
                    .containsExactly("repeatable read", "on");
            assertThat(connection.getAutoCommit()).isTrue();
            assertThat(connection.isReadOnly()).isFalse();
            assertThat(transactionCharacteristics(DSL.using(connection, SQLDialect.POSTGRES)))
                    .as("the connection after the read, before the pool resets anything")
                    .containsExactly("read committed", "off");
        }
    }

    private static List<Object> transactionCharacteristics(DSLContext on) {
        return on.fetchSingle("select current_setting('transaction_isolation'),"
                + " current_setting('transaction_read_only')").intoList();
    }

    /**
     * Design Р5: порог читается одной колонкой {@code v_flow_health}, и
     * подзапросы невыбранных колонок из плана уходят. Если план их содержит,
     * представление переопределили так, что его уже нельзя развернуть, — и это
     * повод пересмотреть Р5, а не тихо читать порог из документа.
     */
    @Test
    void readingTheThresholdPlansNoneOfTheHealthViewsSubqueries() {
        UUID flowId = configuredFlow(document());

        String plan = dsl().explain(IncidentCauseSummaryRead.thresholdQuery(dsl(), flowId)).plan();

        assertThat(plan).doesNotContain("SubPlan").doesNotContain("InitPlan");
    }

    private UUID configuredFlow(JsonNode document) {
        UUID flowId = newFlow();
        new FlowConfigRepository().save(dsl(), flowId, document, 0);
        return flowId;
    }

    private void unmapped(UUID flowId, UUID pairId, String value, Instant at) {
        incidents.raise(dsl(), RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.B, "OWN", null,
                IncidentDetail.of(IncidentClassifier.VALUE_NOT_MAPPED,
                        Map.of("value", value, "canonField", "priority", "nativeField", "Priority"))), at);
    }

    private void diverged(UUID flowId, UUID pairId, String canonField, Instant at) {
        incidents.raise(dsl(), RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.A, "OWN", null,
                IncidentDetail.of(IncidentClassifier.BOTH_SIDES_DIVERGED,
                        Map.of("canonField", canonField))), at);
    }

    /**
     * Task 5.5 (CR-13.2, OPS-7.2): два остатка на <b>одном</b> поле — две
     * причины, не одна.
     *
     * <p>Оператору по ним идти в разные места: одна пара ждёт другую
     * способность (capability), другая — человека, и различать их текстом
     * нельзя, потому что текст входит в отпечаток (OPS-4). Сложенные в одну
     * причину, они дали бы один ряд сводки, один порог над ними и ни одного
     * признака того, что половина пар под ним не чинится ничем.
     */
    @Test
    void twoResidualReasonsOnOneFieldAreTwoCauses() {
        UUID flowId = configuredFlow(document());
        UUID waitingForADeletion = newPair(flowId, "OWN-1");
        UUID waitingForAPerson = newPair(flowId, "OWN-2");
        divergedBecause(flowId, waitingForADeletion, "title", "MasterWinsByAbsence", NOON);
        divergedBecause(flowId, waitingForAPerson, "title", "NoMasterDeclared", NOON);

        IncidentCauseSummary summary = read.of(dsl(), flowId);

        assertThat(summary.classifiers()).singleElement().satisfies(total -> {
            assertThat(total.classifier()).isEqualTo(IncidentClassifier.BOTH_SIDES_DIVERGED);
            assertThat(total.causes())
                    .as("одно поле, но две причины: поле называет, о чём расхождение, а причина"
                            + " остатка — что с ним делать")
                    .isEqualTo(2);
            assertThat(total.rows())
                    .extracting(cause -> cause.detail().fields().get("errorType"))
                    .containsExactlyInAnyOrder("MasterWinsByAbsence", "NoMasterDeclared");
            assertThat(total.rows())
                    .extracting(cause -> cause.detail().fingerprint())
                    .as("отпечатки различны — именно этим порог считает их врозь (OPS-11)")
                    .doesNotHaveDuplicates();
            assertThat(total.pairs()).isEqualTo(2);
        });
    }

    private void divergedBecause(
            UUID flowId, UUID pairId, String canonField, String errorType, Instant at) {

        incidents.raise(dsl(), RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.A, "OWN", null,
                IncidentDetail.of(IncidentClassifier.BOTH_SIDES_DIVERGED,
                        Map.of("canonField", canonField, "errorType", errorType))), at);
    }

    private void denied(UUID flowId, String statusCode, Instant at) {
        incidents.raise(dsl(), RaisedIncident.onFlow(flowId, IncidentDetail.of(
                IncidentClassifier.PERMISSION_DENIED, Map.of("statusCode", statusCode))), at);
    }

    private static JsonNode document() {
        return json("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {}},
                 "incidentThreshold": {"pairsPerCause": 2}}""");
    }

    private static JsonNode documentWithoutThreshold() {
        return json("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {}}}""");
    }

    private static JsonNode json(String text) {
        try {
            return MAPPER.readTree(text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
