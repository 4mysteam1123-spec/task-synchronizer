package org.tasksyncronizer.api.dryrun;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.mapping.Resolution;

/**
 * Чем разрешилось значение — соответствием канонического поля, записью реестра
 * личностей или значением из снимка другого потока (DRY-4).
 *
 * <p>Вид с явным {@code kind}, а не голая запись: три случая сериализуются в
 * похожие объекты, и вызывающий, ветвящийся по набору полей, ошибётся молча.
 *
 * @param canonField код канонического поля, через соответствия которого
 *                   резолвилось значение, — только у {@code ENUM_ROW}. Имя
 *                   таблицы снято вместе с самими именованными таблицами
 *                   (D136): адрес соответствия — код поля
 * @param matchType  по какой личности матчили — только у {@code USER_IDENTITY}
 */
public record ResolutionView(
        String kind,
        String from,
        String to,
        boolean reversed,
        String canonField,
        String matchType,
        String sourceFlow,
        String sourceSelection,
        String sourcePath,
        JsonNode join) {

    static ResolutionView of(Resolution resolution) {
        return switch (resolution) {
            case Resolution.EnumRow row -> new ResolutionView("ENUM_ROW",
                    row.from(), row.to(), row.reversed(), row.canonField(), null, null, null, null, null);
            case Resolution.UserIdentity identity -> new ResolutionView("USER_IDENTITY",
                    identity.from(), identity.to(), identity.reversed(), null, identity.matchType(),
                    null, null, null, null);
            case Resolution.CrossFlowValue value -> new ResolutionView("CROSS_FLOW_VALUE",
                    null, null, false, null, null,
                    value.flow(), value.selection(), value.path(), value.join());
        };
    }
}
