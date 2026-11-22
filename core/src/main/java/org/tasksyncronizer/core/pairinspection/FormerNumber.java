package org.tasksyncronizer.core.pairinspection;

import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.pair.RestoreReason;

import java.time.Instant;
import java.util.Objects;

/**
 * Один прежний номер пары — номер записи, которую платформа пересоздала на этой
 * стороне под другим (INSP-17, RST-6).
 *
 * <p>Из журнала прежних номеров, а не вычисленное: оболочка показывает ответ
 * поверхности и не выводит прежние номера ни из инцидентов, ни из истории
 * документа (UI-27, D135).
 *
 * @param side       сторона, где была запись
 * @param externalId номер, которого у записи больше нет
 * @param at         момент перепривязки
 * @param reason     правило master (`MASTER_RESTORE`) или возвращение записи под
 *                   надгробие (`RECORD_RETURNED`)
 */
public record FormerNumber(SideLabel side, String externalId, Instant at, RestoreReason reason) {

    public FormerNumber {
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(externalId, "externalId");
        Objects.requireNonNull(at, "at");
        Objects.requireNonNull(reason, "reason");
    }
}
