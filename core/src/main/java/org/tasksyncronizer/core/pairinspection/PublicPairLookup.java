package org.tasksyncronizer.core.pairinspection;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.Record3;
import org.tasksyncronizer.core.flowadmin.FlowState;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.Flow.FLOW;

/**
 * Поиск пары по системе и идентификатору — для других сервисов организации
 * (PUB-3 — PUB-6).
 *
 * <p><b>Только на стороне названной системы.</b> Консольный поиск ищет номер
 * на обеих сторонах (INSP-1), и сервису это не годится: его {@code 42} находил
 * бы чужую пару, где {@code 42} — номер второй системы. Какой коннектор
 * обслуживает сторону, записано только в документе потока, и читается оно
 * через конверт, а не jsonb-путём в SQL: второй читатель формы конверта
 * сломался бы на переименовании ключа молча — пустым списком, который здесь
 * законный ответ.
 *
 * <p>Цена — второй запрос, читающий документ и состояние каждого
 * <em>различного</em> найденного потока; верхняя граница — число потоков
 * развёртывания. Прямо из {@code flow}, как у {@link PairCards}, а не через
 * репозитории документа и состояния: оба умеют писать, а эта способность не
 * называет ни одного типа, которым можно записать (INSP-14).
 *
 * <p>Инцидентов не читает (PUB-6): их текст — для оператора, и разбор за
 * консолью (N8). Лока потока не берёт (D34, PUB-8): здесь нет ни одной записи.
 */
public final class PublicPairLookup {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final DSLContext dsl;

    public PublicPairLookup(DSLContext dsl) {
        this.dsl = Objects.requireNonNull(dsl, "dsl");
    }

    /**
     * Пары всех потоков, у которых на стороне коннектора {@code system} стоит
     * {@code identifier}, по порядку потоков.
     *
     * <p>Проверять, известна ли система развёртыванию, — дело вызывающего: здесь
     * неизвестное имя просто ничего не находит.
     */
    public List<PublicPairMatch> find(String system, String identifier) {
        Objects.requireNonNull(system, "system");
        String wanted = Objects.requireNonNull(identifier, "identifier").strip();
        if (wanted.isEmpty()) {
            return List.of();
        }
        List<PairsNamingIdentifier.Row> rows = PairsNamingIdentifier.fetch(dsl, wanted);
        Map<UUID, FlowFacts> flows = factsOf(rows);
        List<PublicPairMatch> matches = new ArrayList<>();
        for (PairsNamingIdentifier.Row row : rows) {
            FlowFacts facts = flows.get(row.flowId());
            if (facts == null) {
                continue;
            }
            boolean onA = wanted.equals(row.externalIdA()) && system.equals(facts.connectorA());
            boolean onB = wanted.equals(row.externalIdB()) && system.equals(facts.connectorB());
            if (!onA && !onB) {
                continue;
            }
            matches.add(new PublicPairMatch(row.flowId(), facts.state(), row.state(),
                    row.stateEnteredAt(), List.of(
                            new SystemId(facts.connectorA(), row.externalIdA()),
                            new SystemId(facts.connectorB(), row.externalIdB()))));
        }
        return matches;
    }

    /**
     * Потока без документа в ответе нет: неизвестно, чьи номера стоят на его
     * сторонах, и отдать такую пару значило бы угадать систему.
     */
    private Map<UUID, FlowFacts> factsOf(List<PairsNamingIdentifier.Row> rows) {
        Set<UUID> flowIds = new LinkedHashSet<>();
        rows.forEach(row -> flowIds.add(row.flowId()));
        Map<UUID, FlowFacts> facts = new HashMap<>();
        if (flowIds.isEmpty()) {
            return facts;
        }
        for (Record3<UUID, org.jooq.JSONB, String> flow : dsl.select(FLOW.ID, FLOW.CONFIG, FLOW.STATE)
                .from(FLOW)
                .where(FLOW.ID.in(flowIds))
                .and(FLOW.CONFIG.isNotNull())) {
            JsonNode document = readTree(flow.value2().data());
            facts.put(flow.value1(), new FlowFacts(FlowState.valueOf(flow.value3()),
                    FlowConfigEnvelope.connectorOf(document, SideLabel.A),
                    FlowConfigEnvelope.connectorOf(document, SideLabel.B)));
        }
        return facts;
    }

    private static JsonNode readTree(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("a stored flow document is not JSON", e);
        }
    }

    private record FlowFacts(FlowState state, String connectorA, String connectorB) {
    }
}
