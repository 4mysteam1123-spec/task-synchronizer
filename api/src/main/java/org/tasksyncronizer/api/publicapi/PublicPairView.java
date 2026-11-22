package org.tasksyncronizer.api.publicapi;

import com.fasterxml.jackson.annotation.JsonFormat;
import io.swagger.v3.oas.annotations.media.Schema;
import org.tasksyncronizer.core.flowadmin.FlowState;
import org.tasksyncronizer.core.pair.PairState;
import org.tasksyncronizer.core.pairinspection.PublicPairMatch;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

/**
 * Одна найденная пара на проводе (PUB-4).
 *
 * <p>Метки сторон, идентификатора пары, выборки и инцидентов здесь нет по
 * построению, а не аннотацией над полной записью (design Р6). {@code ids} — в
 * порядке сторон, но порядок контрактом не обещается, а имя системы в нём не
 * обязано быть уникальным (PUB-4.6).
 *
 * <p><b>Оба состояния описаны в контракте строкой, а не {@code enum}.</b>
 * Перечисление в схеме закрыто: клиент, порождённый по нему, отвергает
 * значение, которого там нет, а новое значение состояния PUB-7 называет
 * совместимым изменением версии. Известные значения поэтому перечислены в
 * описании поля, и {@code PublicApiDescriptionTest} сверяет перечень с
 * {@link FlowState} и {@link PairState}: появилось значение — допишите его сюда.
 */
@Schema(name = "RecordPair")
public record PublicPairView(
        @Schema(requiredMode = REQUIRED, description = "Поток, в котором запись спарена")
        UUID flowId,
        @Schema(requiredMode = REQUIRED, implementation = String.class,
                description = "Желаемое состояние потока: `ACTIVE` или `STOPPED`. У остановленного"
                        + " потока нет тактов, и его пара не синхронизируется, в каком бы состоянии"
                        + " ни была. " + OPEN_SET)
        FlowState flowState,
        @Schema(requiredMode = REQUIRED, implementation = String.class,
                description = "Состояние пары как есть: `PENDING`, `SYNCED`, `NEEDS_ATTENTION`,"
                        + " `DEFERRED`, `DELETED`, `ERROR`, `SKIPPED`. " + OPEN_SET)
        PairState pairState,
        @Schema(requiredMode = REQUIRED, description = "Момент, с которого пара в этом состоянии")
        @JsonFormat(shape = JsonFormat.Shape.STRING) Instant stateEnteredAt,
        @Schema(requiredMode = REQUIRED,
                description = "Номера записи по системам — по одному на сторону потока. Имя системы"
                        + " в перечне не обязано быть уникальным, порядок не обещается")
        List<SystemIdView> ids) {

    private static final String OPEN_SET = "Множество значений расширяется без смены версии:"
            + " клиент обязан принимать значение, которого не знает.";

    static PublicPairView of(PublicPairMatch match) {
        return new PublicPairView(match.flowId(), match.flowState(), match.pairState(),
                match.stateEnteredAt(), match.ids().stream().map(SystemIdView::of).toList());
    }
}
