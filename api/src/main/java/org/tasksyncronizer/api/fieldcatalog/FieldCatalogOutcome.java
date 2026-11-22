package org.tasksyncronizer.api.fieldcatalog;

import java.util.Objects;

/**
 * Чем ответило чтение каталога системы — <b>тремя</b> различимыми исходами, а
 * не двумя (FLD-2).
 *
 * <p>Средний исход — не педантизм: «в этой системе нет такого поля» и «я не
 * смог прочитать перечень» ведут аналитика в разные стороны, а тихо
 * приравненные друг к другу они дают уверенное «поля нет» на пустом месте.
 * Именно поэтому негодный каталог не сворачивается в пустой перечень.
 */
public sealed interface FieldCatalogOutcome {

    /** Каталог для этой системы не объявлен — нормальное состояние (FLD-1). */
    record NotDeclared() implements FieldCatalogOutcome {

        public static final NotDeclared INSTANCE = new NotDeclared();
    }

    /** Каталог прочитан. */
    record Read(FieldCatalog catalog) implements FieldCatalogOutcome {

        public Read {
            Objects.requireNonNull(catalog, "catalog");
        }
    }

    /**
     * Каталог объявлен, но прочитать его не удалось, и причина названа.
     *
     * <p>Развёртывание это не останавливает и на потоки не влияет: подсказка —
     * вспомогательная вещь, и упавшая из-за неё синхронизация была бы
     * несоразмерным отказом.
     */
    record Unreadable(String detail) implements FieldCatalogOutcome {

        public Unreadable {
            Objects.requireNonNull(detail, "detail");
        }
    }
}
