package org.tasksyncronizer.core.pairinspection;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.guardrail.ProductionSources;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Исследование пары не пишет ничего — ни в базу платформы, ни во внешние
 * системы (INSP-13, INSP-14). Проверяется поиском по исходникам, потому что
 * наблюдать тут нечего: запись, нарушившая правило, прошла бы все остальные
 * тесты дерева.
 *
 * <p>Запрет не гигиена. Экран, показывающий пару целиком, — самое соблазнительное
 * место для кнопки «разорвать»: {@code entity_pair} это единственная запись о
 * том, что с чем спарено, восстановить её из двух систем нечем, а следующая
 * загрузка создаст вторую копию записи — без единого отказа, потому что со
 * стороны платформы это обычное первое создание (F13).
 */
class InspectionWritesNothingTest {

    /**
     * По импортам: каждый из этих типов живёт в другом пакете и без импорта не
     * используется — тогда как сами слова стоят в прозе, объясняющей, почему
     * ничего этого здесь нет.
     *
     * <p>{@code DSLContext} в этот список не входит и войти не может: карточка
     * собирается из хранимого, то есть читает. Что здесь запрещено — это типы,
     * которые <em>умеют писать</em>: подъём инцидента, переход пары, вставка
     * решения, запись снапшота, журнал оператора.
     */
    private static final Pattern REACHES_FOR_A_WRITER = Pattern.compile(
            "^import .*\\.(IncidentIntake|PairLifecycle|EntityPairRepository"
                    + "|EntityPairSnapshotRepository|ResolutionRepository|OperatorJournal"
                    + "|WatermarkRepository|LoadProgressRepository|PendingOperations"
                    + "|LinkAttachmentRepository|UserMappingRepository|FlowStateRepository);",
            Pattern.MULTILINE);

    /** Пишущие вызовы jOOQ, написанные прямо здесь. */
    private static final Pattern WRITES_WITH_JOOQ =
            Pattern.compile("\\bdsl\\s*\\.\\s*(insertInto|update|delete|deleteFrom|mergeInto)\\b");

    /** Пишущие методы контракта коннектора (D8). */
    private static final Pattern WRITES_THROUGH_A_CONNECTOR =
            Pattern.compile("\\.(create|update|delete|uploadAttachment|deleteAttachment)\\s*\\(");

    @Test
    @DisplayName("INSP-14: ни одного типа, которым можно записать")
    void nothingInTheCapabilityNamesAWriterOfAnything() {
        assertThat(ProductionSources.matching(inspection(), REACHES_FOR_A_WRITER)).isEmpty();
    }

    @Test
    @DisplayName("INSP-14: ни одного пишущего запроса, написанного здесь")
    void nothingInTheCapabilityWritesThroughJooq() {
        assertThat(ProductionSources.matching(inspection(), WRITES_WITH_JOOQ)).isEmpty();
    }

    @Test
    @DisplayName("INSP-13/INSP-14: живое чтение пользуется только читающими вызовами контракта")
    void nothingInTheCapabilityCallsAWritingConnectorMethod() {
        assertThat(ProductionSources.matching(inspection(), WRITES_THROUGH_A_CONNECTOR))
                .as("одно действие оператора над парой, дошедшее сюда, необратимо: пара"
                        + " постоянна (F13), а решение оператора уже имеет единственный путь")
                .isEmpty();
    }

    /**
     * Нативное тело чужой записи возвращается как есть (INSP-8, по образцу
     * DRY-13), и цена этому — что оно не должно попасть в журнал службы, где
     * переживёт запрос и расширит круг видящих его. Строчка логирования выглядит
     * при этом совершенно обычной.
     */
    @Test
    @DisplayName("Ни одна половина способности не заводит журнала, в котором осело бы тело записи")
    void neitherHalfDeclaresALoggerToLeaveTheRecordIn() {
        List<Path> offenders = ProductionSources.matching(
                ProductionSources.all().filter(path ->
                        isTheInspection(path) || isTheInspectionSurface(path)),
                Pattern.compile("^import org\\.slf4j\\.", Pattern.MULTILINE));

        assertThat(offenders).isEmpty();
    }

    @Test
    void theCapabilitySourcesWereActuallyFound() {
        assertThat(inspection().toList())
                .as("страж, обошедший пустое множество файлов, зелен не по той причине")
                .isNotEmpty();
    }

    private static java.util.stream.Stream<Path> inspection() {
        return ProductionSources.all().filter(InspectionWritesNothingTest::isTheInspection);
    }

    private static boolean isTheInspection(Path path) {
        return path.toString().replace('\\', '/')
                .contains("/core/src/main/java/org/tasksyncronizer/core/pairinspection/");
    }

    private static boolean isTheInspectionSurface(Path path) {
        return path.toString().replace('\\', '/')
                .contains("/api/src/main/java/org/tasksyncronizer/api/pairinspection/");
    }
}
