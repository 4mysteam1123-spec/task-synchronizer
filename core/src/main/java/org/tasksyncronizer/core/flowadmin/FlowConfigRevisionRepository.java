package org.tasksyncronizer.core.flowadmin;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.JSONB;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.FlowConfigRevision.FLOW_CONFIG_REVISION;

/**
 * Append-only история принятых сохранений документа потока (FAPI-8).
 *
 * <p>Пополняется одним событием — принятым сохранением. Ни переходы состояния,
 * ни отклонённые попытки (их не было) сюда не попадают: это не операторский
 * журнал, а способ вернуть перезаписанный документ и подать его снова.
 *
 * <p>Принимает {@link DSLContext} вызывающего каждым методом, а не держит свой:
 * запись в историю ложится в ту же единицу работы, что и само сохранение, — а
 * контекст, связанный при конструировании, выпустил бы её через другое
 * соединение, и история пополнилась бы сохранением, которое затем откатилось.
 */
public final class FlowConfigRevisionRepository {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Clock clock;

    public FlowConfigRevisionRepository(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Записывает принятое сохранение.
     *
     * @throws org.jooq.exception.IntegrityConstraintViolationException если эта
     *         версия у этого потока уже записана — история append-only, и
     *         вторая запись одной версии означала бы потерянное сохранение
     */
    public void record(DSLContext dsl, UUID flowId, long version, JsonNode document) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(document, "document");
        dsl.insertInto(FLOW_CONFIG_REVISION)
                .set(FLOW_CONFIG_REVISION.FLOW_ID, flowId)
                .set(FLOW_CONFIG_REVISION.VERSION, version)
                .set(FLOW_CONFIG_REVISION.DOCUMENT, toJsonb(document))
                .set(FLOW_CONFIG_REVISION.CREATED_AT, OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                .execute();
    }

    /** Документ этой версии, или пусто, если такой версии у потока нет. */
    public Optional<FlowConfigRevision> find(DSLContext dsl, UUID flowId, long version) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(flowId, "flowId");
        return dsl.select(FLOW_CONFIG_REVISION.DOCUMENT, FLOW_CONFIG_REVISION.CREATED_AT)
                .from(FLOW_CONFIG_REVISION)
                .where(FLOW_CONFIG_REVISION.FLOW_ID.eq(flowId))
                .and(FLOW_CONFIG_REVISION.VERSION.eq(version))
                .fetchOptional()
                .map(record -> new FlowConfigRevision(
                        flowId, version, readTree(record.value1()), instantOf(record.value2())));
    }

    /** Версии документа этого потока, от новой к старой. */
    public List<FlowConfigRevisionSummary> versionsOf(DSLContext dsl, UUID flowId) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(flowId, "flowId");
        return dsl.select(FLOW_CONFIG_REVISION.VERSION, FLOW_CONFIG_REVISION.CREATED_AT)
                .from(FLOW_CONFIG_REVISION)
                .where(FLOW_CONFIG_REVISION.FLOW_ID.eq(flowId))
                .orderBy(FLOW_CONFIG_REVISION.VERSION.desc())
                .fetch(record -> new FlowConfigRevisionSummary(record.value1(), instantOf(record.value2())));
    }

    private static Instant instantOf(OffsetDateTime at) {
        return at.toInstant();
    }

    private static JSONB toJsonb(JsonNode document) {
        try {
            return JSONB.valueOf(MAPPER.writeValueAsString(document));
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static JsonNode readTree(JSONB jsonb) {
        try {
            return MAPPER.readTree(jsonb.data());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
