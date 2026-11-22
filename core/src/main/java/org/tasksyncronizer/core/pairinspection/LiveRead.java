package org.tasksyncronizer.core.pairinspection;

import org.tasksyncronizer.core.conflictconsole.PairComparison;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Что живые системы ответили на одно действие оператора (INSP-8).
 *
 * <p>Действие одно и читает <b>обе</b> стороны — смысл в том, чтобы увидеть их
 * рядом, — а исходы независимы: отказ одной стороны не выбрасывает результат
 * другой. Тот же довод, по которому лента прогона отдаёт посчитанное и называет
 * отказ на своей ревизии (DRY-10).
 *
 * @param readAt момент обращения к системам — <b>своя</b> отметка времени, не
 *               общая с хранимой половиной карточки: половины набираются в
 *               разные моменты, и одна отметка соврала бы про обе (INSP-10)
 * @param comparison что сравнение этих двух ответов со снапшотом заключает по
 *               каждому полю и что сделает с ним такт (OCC-5) — посчитано из
 *               этих же двух ответов, без третьего чтения и без единой записи
 */
public record LiveRead(
        UUID pairId, SideRead sideA, SideRead sideB, Instant readAt, PairComparison comparison) {

    public LiveRead {
        Objects.requireNonNull(pairId, "pairId");
        Objects.requireNonNull(sideA, "sideA");
        Objects.requireNonNull(sideB, "sideB");
        Objects.requireNonNull(readAt, "readAt");
        Objects.requireNonNull(comparison, "comparison");
    }
}
