package org.tasksyncronizer.api.publicapi;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import org.tasksyncronizer.core.pairinspection.SystemId;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

/**
 * Номер записи в одной системе на проводе (PUB-4).
 *
 * <p>{@code id} включается и пустым: сторона без номера остаётся в ответе с
 * {@code null}, а пропавшее поле читалось бы так же, как пропавшая система.
 * Явно, а не по умолчанию объектного преобразователя: настройка развёртывания,
 * опускающая {@code null}, сломала бы это обещание молча.
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
@Schema(name = "SystemRecordId")
public record SystemIdView(
        @Schema(requiredMode = REQUIRED, description = "Имя коннектора, под которым развёртывание"
                + " обслуживает систему")
        String system,
        @Schema(requiredMode = REQUIRED, types = {"string", "null"},
                description = "Номер записи в этой системе; `null`, пока запись в ней не создана")
        String id) {

    static SystemIdView of(SystemId id) {
        return new SystemIdView(id.system(), id.id());
    }
}
