package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * TSMR-2 for the {@code Monorepo} team project: the same composition check as
 * the {@code Products} flow's, aimed at the seven cards of this project.
 *
 * <p><b>The selection is chosen by registry code, not by TFS type name</b>
 * (TSMR-2.1). Four of these seven types — {@code Task}, {@code Bug},
 * {@code Issue}, {@code Feature} — are described by a card in more than one
 * team project, and matched by name this check would pull in another project's
 * rows without reporting anything: a discrepancy to it is a <em>missing</em>
 * entry, and those rows would arrive looking genuine.
 */
class MonorepoFieldCoverageTest extends FieldCoverageTest {

    @Override
    ObjectNode readDocument() {
        return ShippedFlow.monorepoDocument();
    }

    @Override
    String readReadme() {
        return ShippedFlow.monorepoReadme();
    }

    @Override
    String selection() {
        return ShippedFlow.MONOREPO_SELECTION;
    }

    /** The registry codes of the seven cards of the {@code Monorepo} project. */
    @Override
    Set<String> selectionCards() {
        return Set.of("USR", "EPC", "SUP", "MONO_TSK", "MONO_BUG", "MONO_ISS", "MONO_FTR");
    }

    /**
     * Three fields assembled from the work item's relations collection rather
     * than from a card's {@code FIELDS} block — so the registry has no row for
     * any of them, by construction. Two are links; the third is the attachment
     * reference, which is not a link and is here for the same reason they are:
     * the registry parses {@code FIELDS}, and the attachment counters it does
     * carry ({@code System.AttachedFileCount}) were excluded from it by
     * decision 15, while the references themselves were never in it.
     *
     * <p>{@code duplicateTasks} reads the <b>forward</b> half of the pair and
     * only it. TFS keeps both ends of a duplicate — 3416 carries
     * {@code Duplicate-Forward} to 3415 and 3415 carries {@code Duplicate-Reverse}
     * back — while «Сфера»'s own {@code duplicates} is its own inverse and the
     * system writes the mirror itself. Reading the reverse half too would have
     * the second record write a relation that already exists, which «Сфера»
     * refuses with the whole patch rather than with that one element.
     */
    @Override
    Map<String, String> linksDeclared() {
        return Map.of(
                "relatedTasks", "TSP-8: связанные задачи собираются из коллекции связей"
                        + " (`System.LinkTypes.Related`), а не из блока полей карточки",
                "duplicateTasks", "TSMR-8: дубликаты собираются из коллекции связей"
                        + " (`System.LinkTypes.Duplicate-Forward`), а не из блока полей карточки;"
                        + " объявлено только прямое направление — обратную связь «Сфера»"
                        + " ставит сама",
                "attachments", "LINK-27: список ссылок на вложения собирается из коллекции"
                        + " связей (отношения `AttachedFile`), а не из блока полей карточки;"
                        + " счётчик `System.AttachedFileCount`, который карточка объявляет,"
                        + " из реестра изъят решением 15");
    }

    /**
     * {@code productLine} names a «Сфера» attribute that is a plain string, so
     * the document writes it {@code scalar} although the registry calls the
     * code {@code enum}.
     *
     * <p>Measured 2026-09-24. In TFS the field is free text in every card of
     * this selection — {@code <FIELD refname="KL.ProductLine" type="String"
     * …/>} self-closing, with neither {@code ALLOWEDVALUES} nor
     * {@code SUGGESTEDVALUES}, while {@code Severity} in the same card carries
     * a four-value {@code ALLOWEDVALUES}, so a list is visible there when there
     * is one. Work item 3531 carries {@code 'dfgdfg fgdf gdfgfd '}, typed by
     * hand down to the trailing space. The registry calls the code
     * {@code enum} because one card of the catalogue lists values ({@code appl}
     * — «b2b», «b2c»), which is a statement about the catalogue and not about
     * a selection.
     *
     * <p>What settles it is the receiving side, not TFS: «Сфера»'s
     * {@code productLine} was a {@code DICTIONARY} custom field, and such a
     * field refuses any value absent from its dictionary with {@code 400}
     * («does not match to custom field … type DICTIONARY») — measured, together
     * with the control that the same field takes a plain string the dictionary
     * <em>does</em> hold. A refusal by field drops the whole creation, so
     * {@code scalar} was the worse of the two until the attribute itself was
     * declared {@code STRING} in
     * {@code config/flows/sfera-tfs-monorepo/sfera-configuration.json}.
     */
    @Override
    Map<String, String> kindDifferingFromTheRegistry() {
        return Map.of("productLine", "атрибут-приёмник `productLine` в «Сфере» объявлен"
                + " `STRING`, а не справочником, поэтому адреса в справочнике пары у кода нет"
                + " вовсе; реестр зовёт его `enum` по карточке `appl`, которая говорит"
                + " о каталоге, а не о выборке");
    }

    @Override
    Map<String, String> compositeReads() {
        return Map.of(
                "status", "TSMR-3, TSP-4: семь типов этого проекта дают три статусные модели,"
                        + " и `Active`/`Closed` встречаются во всех трёх — ключ составной,"
                        + " «тип/статус»",
                "reason", "TSMR-6: перечни причин у типов этого проекта разные — 14 у `USR`,"
                        + " `EPC` и `MONO_FTR`, 8 у `SUP`, 16 у `MONO_TSK`, 19 у `MONO_BUG`,"
                        + " 3 у `MONO_ISS`, — и пересекаются по `New`, `Closed`, `Deferred`"
                        + " и ещё восьми строкам",
                "issueType", "TSMR-6: `SUP` берёт значения из своего перечня («Issue», «KB»,"
                        + " «Question»), а `MONO_ISS` — из глобального списка `Issue Type`;"
                        + " совпавшая строка означала бы в них разное",
                "product", "TSMR-6: шесть карточек выборки объявляют это поле, и `SUP` черпает"
                        + " значения из глобального списка `Initial Customer`, а остальные"
                        + " пять — из `Products`");
    }

    /**
     * One row, and the emptiness this flow used to assert is now false for a
     * reason it names: {@code KL.IsComponentWf} has a code of its own since
     * TSMR-7, and the analytical table knows no such attribute.
     */
    @Override
    Optional<String> attributesToCreate() {
        return Optional.of(ShippedFlow.monorepoAttributesToCreate());
    }
}
