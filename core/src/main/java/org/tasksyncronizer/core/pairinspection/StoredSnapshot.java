package org.tasksyncronizer.core.pairinspection;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.canon.SnapshotLinks;

import java.util.Map;
import java.util.Objects;

/**
 * Снапшот пары, как он лежит на её строке (INSP-5).
 *
 * <p>Безопасен по построению: поле, помеченное коннектором как несущее секрет,
 * в снапшот не попадает вовсе (D91), поэтому карточке нечего здесь вырезать.
 *
 * @param canonVersion версия канона, под которой снапшот записан. <b>Ноль
 *                     означает «не канонизировалась ни разу»</b>, а не «версия
 *                     ноль»: колонки снапшота NOT NULL и заводятся вместе с
 *                     парой, так что «есть ли снапшот» читается отсюда, а не по
 *                     наличию строки
 * @param links        канонические связи пары — последнее взаимно согласованное
 *                     состояние (CANON-10), целями-парами, а не
 *                     идентификаторами стороны. <b>«Не записаны» и «связей
 *                     нет» — разные факты</b>, и {@link SnapshotLinks#written()}
 *                     несёт ровно это: показанный пустым набором, первый из них
 *                     повторил бы ту самую ошибку, ради которой карточка
 *                     отказалась показывать пустые {@code version_a}/{@code
 *                     version_b} (INSP-5.3)
 */
public record StoredSnapshot(
        int canonVersion, Map<String, JsonNode> fields, SnapshotLinks links) {

    public StoredSnapshot {
        fields = Map.copyOf(Objects.requireNonNull(fields, "fields"));
        Objects.requireNonNull(links, "links");
    }

    /** Помечено, потому что производное у record'а иначе до браузера не доезжает. */
    @JsonProperty("linksWritten")
    public boolean linksWritten() {
        return links.written();
    }

    /** Помечено, потому что производное у record'а иначе до браузера не доезжает. */
    @JsonProperty("everCanonized")
    public boolean everCanonized() {
        return canonVersion > 0;
    }
}
