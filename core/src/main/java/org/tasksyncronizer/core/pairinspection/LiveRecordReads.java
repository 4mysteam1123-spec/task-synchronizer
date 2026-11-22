package org.tasksyncronizer.core.pairinspection;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.Record;
import org.tasksyncronizer.core.conflictconsole.ComparisonOfALiveRead;
import org.tasksyncronizer.core.conflictconsole.PairComparison;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.CredentialRefusedException;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.PermissionDeniedException;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR;
import static org.tasksyncronizer.core.jooq.tables.Flow.FLOW;

/**
 * Читает обе стороны пары в живых системах — <b>отдельным действием
 * оператора</b> (INSP-8).
 *
 * <p>Не при открытии карточки, и это про доступность, а не про вежливость.
 * Карточку открывают чаще всего тогда, когда что-то сломалось, и сломано
 * нередко именно чтение: отозванные права, лежащая система. Открытие, идущее в
 * обе системы, падало бы ровно на том случае, ради которого его открыли.
 *
 * <p>Пользуется <b>только читающими</b> вызовами контракта (INSP-14) и ничего
 * не пишет — ни во внешние системы, ни в базу платформы. Собственного
 * ограничителя частоты не заводит: одно действие человека — два чтения, меньше,
 * чем делает один такт, а лимиты внешней системы обслуживает существующая
 * обёртка вызовов коннектора.
 *
 * <p>Лока потока не берёт (D34): читать мимо лока безопасно ровно потому, что
 * записи нет.
 */
public final class LiveRecordReads {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final DSLContext dsl;
    private final Connectors connectors;
    private final Clock clock;
    private final ComparisonOfALiveRead comparison;

    public LiveRecordReads(DSLContext dsl, Connectors connectors) {
        this(dsl, connectors, Clock.systemUTC());
    }

    public LiveRecordReads(DSLContext dsl, Connectors connectors, Clock clock) {
        this(dsl, connectors, clock, ComparisonOfALiveRead.none());
    }

    /**
     * @param comparison what the two answers are handed to, to be compared with
     *                   the snapshot (OCC-5). The same two reads, not a third:
     *                   the comparison is a reading of what was read here
     */
    public LiveRecordReads(
            DSLContext dsl, Connectors connectors, Clock clock, ComparisonOfALiveRead comparison) {

        this.dsl = Objects.requireNonNull(dsl, "dsl");
        this.connectors = Objects.requireNonNull(connectors, "connectors");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.comparison = Objects.requireNonNull(comparison, "comparison");
    }

    /** @return исходы по обеим сторонам, или пусто — такой пары нет */
    public Optional<LiveRead> of(UUID pairId) {
        Objects.requireNonNull(pairId, "pairId");
        return dsl.select(ENTITY_PAIR.EXTERNAL_ID_A, ENTITY_PAIR.EXTERNAL_ID_B, FLOW.CONFIG)
                .from(ENTITY_PAIR)
                .join(FLOW).on(FLOW.ID.eq(ENTITY_PAIR.FLOW_ID))
                .where(ENTITY_PAIR.ID.eq(pairId))
                .fetchOptional()
                .map(row -> read(pairId, row));
    }

    private LiveRead read(UUID pairId, Record row) {
        JSONB config = row.get(FLOW.CONFIG);
        JsonNode document = config == null ? MAPPER.createObjectNode() : readTree(config.data());
        FlowConfigEnvelope envelope = FlowConfigEnvelope.of(document);
        SideRead a = readSide(envelope, SideLabel.A, row.get(ENTITY_PAIR.EXTERNAL_ID_A));
        SideRead b = readSide(envelope, SideLabel.B, row.get(ENTITY_PAIR.EXTERNAL_ID_B));
        return new LiveRead(pairId, a, b, clock.instant(), compared(pairId, a, b));
    }

    /**
     * Обе стороны — сравнению, и сторона, не ответившая записью, названа своим
     * исходом: сравнение с отсутствующим углом выдало бы каждое поле за
     * движение другой стороны (OCC-5.3).
     */
    private PairComparison compared(UUID pairId, SideRead a, SideRead b) {
        Map<SideLabel, ExternalEntity> answered = new EnumMap<>(SideLabel.class);
        Map<SideLabel, String> unanswered = new EnumMap<>(SideLabel.class);
        for (SideRead read : new SideRead[] {a, b}) {
            switch (read) {
                case SideRead.Answered answer -> answered.put(answer.side(), new ExternalEntity(
                        answer.externalId(), answer.updatedAt(), false, answer.payload()));
                case SideRead.EmptyAnswer empty -> unanswered.put(empty.side(), "EMPTY_ANSWER");
                case SideRead.AccessDenied denied -> unanswered.put(denied.side(), "ACCESS_DENIED");
                case SideRead.SystemUnavailable down -> unanswered.put(down.side(), "SYSTEM_UNAVAILABLE");
                case SideRead.CounterpartNotCreated none ->
                        unanswered.put(none.side(), "COUNTERPART_NOT_CREATED");
                case SideRead.UnservedConnector unserved ->
                        unanswered.put(unserved.side(), "UNSERVED_CONNECTOR");
            }
        }
        return comparison.of(pairId, answered, unanswered);
    }

    /**
     * Исход одной стороны, посчитанный так, чтобы отказ другой на него не
     * влиял: каждая сторона читается своим вызовом и своим {@code try}.
     */
    private SideRead readSide(FlowConfigEnvelope envelope, SideLabel side, String externalId) {
        if (externalId == null) {
            // Двойника нет — читать нечего. Это не отказ системы и не пустой
            // ответ: система об этой записи не спрашивалась вовсе (INSP-8.2).
            return new SideRead.CounterpartNotCreated(side);
        }
        String connectorName = envelope.connectorOf(side);
        Optional<Connector> connector = connectors.byName(connectorName);
        if (connector.isEmpty()) {
            return new SideRead.UnservedConnector(side, connectorName);
        }
        try {
            return connector.get().get(externalId)
                    .map(entity -> answered(side, externalId, entity))
                    .orElseGet(() -> new SideRead.EmptyAnswer(side, externalId));
        } catch (PermissionDeniedException | CredentialRefusedException e) {
            // Никогда не отсутствие записи (CONN-21): это единственный неверный
            // ответ, который контракт допускает и который дошёл бы до оператора
            // связной новостью «записи больше нет».
            return new SideRead.AccessDenied(side, externalId, messageOf(e));
        } catch (ConnectorException e) {
            return new SideRead.SystemUnavailable(side, externalId, messageOf(e));
        }
    }

    private static SideRead answered(SideLabel side, String externalId, ExternalEntity entity) {
        return new SideRead.Answered(side, externalId, entity.updatedAt(), entity.nativePayload());
    }

    private static String messageOf(RuntimeException refusal) {
        return refusal.getMessage() == null
                ? refusal.getClass().getSimpleName()
                : refusal.getMessage();
    }

    private static JsonNode readTree(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
