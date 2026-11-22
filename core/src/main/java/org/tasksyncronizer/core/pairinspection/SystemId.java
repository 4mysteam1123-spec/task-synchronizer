package org.tasksyncronizer.core.pairinspection;

import java.util.Objects;

/**
 * Номер записи в одной системе потока (PUB-4).
 *
 * @param system имя коннектора, обслуживающего сторону, — то, чем сервис
 *               организации называет систему; метки стороны здесь нет, потому
 *               что она принадлежит потоку (D79)
 * @param id     идентификатор записи в этой системе, или {@code null}, если его
 *               ещё нет: сторона остаётся в ответе, потому что пропавший элемент
 *               читался бы как «эта система в потоке не участвует»
 */
public record SystemId(String system, String id) {

    public SystemId {
        Objects.requireNonNull(system, "system");
    }
}
