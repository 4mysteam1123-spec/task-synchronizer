package org.tasksyncronizer.api.fieldcatalog;

import java.util.Objects;

/**
 * Одно поле в каталоге системы: как система его называет и как называют его
 * люди.
 *
 * <p>Значений здесь нет и быть не может (FLD-6): каталог описывает поля
 * системы, а не её записи, и подпадает под запрет D91 наравне с
 * конфигурационным документом.
 *
 * @param nativeField нативное имя, как его пишут в документе потока
 * @param title       человекочитаемое название; может отсутствовать —
 *                    перечень, снятый оттуда, где названий нет, остаётся
 *                    полезным перечнем имён
 */
public record CatalogField(String nativeField, String title) {

    public CatalogField {
        Objects.requireNonNull(nativeField, "nativeField");
    }
}
