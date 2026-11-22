package org.tasksyncronizer.api.dryrun;

import org.tasksyncronizer.api.fieldcatalog.CatalogField;
import org.tasksyncronizer.api.fieldcatalog.FieldCatalog;
import org.tasksyncronizer.api.fieldcatalog.FieldCatalogOutcome;

import java.util.Objects;

/**
 * Пометка нативного имени по каталогу полей — <b>пометка, а не вердикт</b>
 * (DRY-12, D134).
 *
 * <p>Каталог есть операторский артефакт: файл, снятый с какой-то установки в
 * какой-то момент. Имя, которого в нём нет, остаётся обычным именем — прогон от
 * этого не становится неуспешным, и нарушения документа не возникает. Поэтому
 * пометка обязана говорить <em>о каталоге</em> и о дате его снятия, а не о
 * системе: платформа не читает схем внешних систем и утверждений о том, какие
 * поля там есть, делать не может.
 *
 * <p>Четыре состояния, и все четыре различимы. «Каталога нет» — нормальное
 * состояние развёртывания; «каталог не прочитан» — факт о каталоге; «имени в
 * каталоге нет» и «имя есть» ведут аналитика в разные стороны, а слитые вместе
 * дают уверенное «поля нет» на пустом месте.
 *
 * @param origin     откуда снят каталог; только когда он прочитан
 * @param capturedOn когда снят, по ISO-8601; только когда он прочитан
 */
public record NativeFieldMark(String nativeField, State state, String origin, String capturedOn) {

    public enum State {

        /** Для этой системы каталог не объявлен. */
        CATALOG_NOT_DECLARED,

        /** Каталог объявлен и не прочитан — это не то же самое, что «поля нет». */
        CATALOG_UNREADABLE,

        IN_CATALOG,

        /** Имени в каталоге нет. Обычное имя, сохраняемое как любое другое. */
        NOT_IN_CATALOG
    }

    public NativeFieldMark {
        Objects.requireNonNull(nativeField, "nativeField");
        Objects.requireNonNull(state, "state");
    }

    /** Накладывается <b>поверх</b> посчитанного ответа, а не внутри движка. */
    static NativeFieldMark of(String nativeField, FieldCatalogOutcome catalog) {
        return switch (catalog) {
            case FieldCatalogOutcome.NotDeclared ignored ->
                    new NativeFieldMark(nativeField, State.CATALOG_NOT_DECLARED, null, null);
            case FieldCatalogOutcome.Unreadable ignored ->
                    new NativeFieldMark(nativeField, State.CATALOG_UNREADABLE, null, null);
            case FieldCatalogOutcome.Read read -> {
                FieldCatalog declared = read.catalog();
                boolean known = declared.fields().stream()
                        .map(CatalogField::nativeField)
                        .anyMatch(nativeField::equals);
                yield new NativeFieldMark(nativeField,
                        known ? State.IN_CATALOG : State.NOT_IN_CATALOG,
                        declared.origin(), declared.capturedOn().toString());
            }
        };
    }
}
