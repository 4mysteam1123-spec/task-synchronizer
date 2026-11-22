package org.tasksyncronizer.core.operatorconsole;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.Record;
import org.tasksyncronizer.core.pair.PairState;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.tasksyncronizer.core.jooq.tables.VFlowHealth.V_FLOW_HEALTH;

/**
 * Здоровье всех потоков развёртывания — <b>одним</b> запросом к
 * {@code v_flow_health} (OPS-20).
 *
 * <p>Читает представление, а не пересобирает его содержимое: представление —
 * это то же, что читает пришедший с {@code psql} (OPS-1, OPS-13), и запрос,
 * сложенный здесь заново, дал бы второй ответ на тот же вопрос. По той же
 * причине здесь нет ни одного вычисления сверх чтения: строка отдаётся такой,
 * какой её видит представление.
 *
 * <p>Чтение остаётся чтением: пуловое соединение, никакого advisory lock
 * потока (D34) и ни одной записи.
 */
public final class FlowHealthRead {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** По строке на поток развёртывания; развёртывание без потоков — пустой перечень. */
    public List<FlowHealth> of(DSLContext dsl) {
        List<FlowHealth> health = new ArrayList<>();
        for (Record row : dsl.selectFrom(V_FLOW_HEALTH).orderBy(V_FLOW_HEALTH.FLOW_ID)) {
            health.add(new FlowHealth(
                    row.get(V_FLOW_HEALTH.FLOW_ID),
                    row.get(V_FLOW_HEALTH.NAME),
                    stringsOf(row.get(V_FLOW_HEALTH.SIDE_CONNECTORS)),
                    stringsOf(row.get(V_FLOW_HEALTH.SELECTION_KEYS)),
                    row.get(V_FLOW_HEALTH.DESIRED_STATE),
                    count(row.get(V_FLOW_HEALTH.CONFIG_VERSION)),
                    count(row.get(V_FLOW_HEALTH.INCIDENTS_OPEN)),
                    count(row.get(V_FLOW_HEALTH.INCIDENTS_OPEN_FLOW_LEVEL)),
                    count(row.get(V_FLOW_HEALTH.CAUSES_OPEN)),
                    // NULL здесь означает «не открыто ни одной причины», и ноль
                    // говорит ровно это же — в отличие от порога, где пустое
                    // значение и число означают разное (OPS-20.2).
                    count(row.get(V_FLOW_HEALTH.WORST_CAUSE_PAIRS)),
                    row.get(V_FLOW_HEALTH.THRESHOLD_PAIRS_PER_CAUSE),
                    count(row.get(V_FLOW_HEALTH.DECISIONS_PENDING)),
                    count(row.get(V_FLOW_HEALTH.PAIRS)),
                    pairsByState(row),
                    count(row.get(V_FLOW_HEALTH.RECORDS_READ)),
                    count(row.get(V_FLOW_HEALTH.RECORDS_WRITTEN)),
                    count(row.get(V_FLOW_HEALTH.SIDES_DRAINED)),
                    count(row.get(V_FLOW_HEALTH.SIDES_WITH_PROGRESS)),
                    moment(row.get(V_FLOW_HEALTH.OLDEST_WATERMARK)),
                    moment(row.get(V_FLOW_HEALTH.LAST_POLLED_AT)),
                    Boolean.TRUE.equals(row.get(V_FLOW_HEALTH.STOPPED_BY_PLATFORM)),
                    moment(row.get(V_FLOW_HEALTH.LEAST_RECENTLY_POLLED_AT)),
                    count(row.get(V_FLOW_HEALTH.MASTER_EVENTS)),
                    row.get(V_FLOW_HEALTH.WORST_MASTER_FIELD),
                    count(row.get(V_FLOW_HEALTH.WORST_MASTER_FIELD_EVENTS)),
                    row.get(V_FLOW_HEALTH.MASTER_ALERT_EVENTS_PER_FIELD),
                    row.get(V_FLOW_HEALTH.MASTER_ALERT_WINDOW),
                    Boolean.TRUE.equals(row.get(V_FLOW_HEALTH.MASTER_ALERT_EXCEEDED)),
                    count(row.get(V_FLOW_HEALTH.RESTORES))));
        }
        return health;
    }

    /**
     * Раскладка по всем семи состояниям D12, включая нулевые.
     *
     * <p>Ключ, пропущенный из-за нуля, читается как «такого состояния не
     * бывает», а не как «таких пар нет», — и колонка, которой нет, на экране
     * неотличима от колонки, которую забыли.
     */
    private static Map<String, Long> pairsByState(Record row) {
        Map<String, Long> byState = new LinkedHashMap<>();
        for (PairState state : PairState.values()) {
            byState.put(state.name(), count(switch (state) {
                case PENDING -> row.get(V_FLOW_HEALTH.PAIRS_PENDING);
                case SYNCED -> row.get(V_FLOW_HEALTH.PAIRS_SYNCED);
                case SKIPPED -> row.get(V_FLOW_HEALTH.PAIRS_SKIPPED);
                case DEFERRED -> row.get(V_FLOW_HEALTH.PAIRS_DEFERRED);
                case ERROR -> row.get(V_FLOW_HEALTH.PAIRS_ERROR);
                case NEEDS_ATTENTION -> row.get(V_FLOW_HEALTH.PAIRS_NEEDS_ATTENTION);
                case DELETED -> row.get(V_FLOW_HEALTH.PAIRS_DELETED);
            }));
        }
        return byState;
    }

    private static long count(Number value) {
        return value == null ? 0L : value.longValue();
    }

    private static Instant moment(OffsetDateTime moment) {
        return moment == null ? null : moment.toInstant();
    }

    /**
     * Перечень строк из массива jsonb, каким его собрало представление.
     *
     * <p>Порядок берётся как есть: он и есть тот порядок, в котором составные
     * ярлыка видит оболочка над самим документом, а переупорядочивание здесь
     * было бы вторым решением о том, как поток называется.
     */
    private static List<String> stringsOf(JSONB array) {
        if (array == null || array.data() == null) {
            return List.of();
        }
        JsonNode parsed;
        try {
            parsed = MAPPER.readTree(array.data());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (!parsed.isArray()) {
            return List.of();
        }
        List<String> values = new ArrayList<>();
        parsed.forEach(element -> {
            if (element.isTextual()) {
                values.add(element.textValue());
            }
        });
        return List.copyOf(values);
    }
}
