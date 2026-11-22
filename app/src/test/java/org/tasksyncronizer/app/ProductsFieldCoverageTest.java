package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * TSP-2, TSP-3, TSP-20 for the {@code Products} team project: the checks live
 * in {@link FieldCoverageTest}, and this class says which flow they are aimed
 * at.
 */
class ProductsFieldCoverageTest extends FieldCoverageTest {

    @Override
    ObjectNode readDocument() {
        return ShippedFlow.productsDocument();
    }

    @Override
    String readReadme() {
        return ShippedFlow.flowReadme();
    }

    @Override
    String selection() {
        return ShippedFlow.SELECTION;
    }

    /** The registry codes of the seven cards of the {@code Products} project. */
    @Override
    Set<String> selectionCards() {
        return Set.of("PRD", "MAJ", "PRL", "APP", "MST", "CRT", "SRV");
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
                "status", "TSP-4: ключ таблицы статусов составной, «тип/статус», потому что"
                        + " одна и та же строка статуса у разных типов означает разное —"
                        + " выражение чтения берёт `System.WorkItemType` вместе"
                        + " с `System.State`",
                "reason", "TSMR-6: причина объявляется рабочим процессом карточки, то есть"
                        + " принадлежит типу так же, как статус; голый ключ свёл бы причины"
                        + " разных типов в одну строку справочника пары",
                "product", "TSMR-6: справочник принадлежит паре коннекторов, и под этим кодом"
                        + " она ведёт больше одного перечня значений — тот же ключ, что"
                        + " и у потока `Monorepo`, иначе строки одного не годятся другому");
    }

    /** 157 rows, listed beside the document rather than derived at run time. */
    @Override
    Optional<String> attributesToCreate() {
        return Optional.of(ShippedFlow.attributesToCreate());
    }
}
