package org.tasksyncronizer.api.fieldcatalog;


import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * Что поверхность отвечает на чтение каталога полей одной системы (FLD-1,
 * FLD-2, FLD-3, FLD-4.2).
 *
 * <p>Исходов три, и все три — <b>ответы</b>, а не отказы: отсутствие каталога
 * есть нормальное состояние развёртывания (FLD-1), а негодный каталог — факт о
 * нём же. Поэтому состояние стоит в теле, а не в коде ответа: код говорил бы
 * «запрос не выполнен» о запросе, который выполнен.
 *
 * @param connector                 система, о полях которой спрашивали
 * @param state                     {@code READ}, {@code NOT_DECLARED} или
 *                                  {@code UNREADABLE} — вызывающий ветвится по
 *                                  этому значению, а не по пустоте перечня
 * @param origin                    откуда снят перечень; только у прочитанного
 * @param capturedOn                когда снят, по ISO-8601; только у
 *                                  прочитанного. Строкой, а не {@code
 *                                  LocalDate}: форма ответа не должна зависеть
 *                                  от того, как в этом развёртывании настроен
 *                                  сериализатор — дата, уехавшая в массив из
 *                                  трёх чисел, читается подсказкой как
 *                                  отсутствующая подпись
 * @param verifiedAgainstLiveSystem всегда {@code false} (FLD-4.2): платформа не
 *                                  читает схему внешней системы и не может
 *                                  подтвердить ни одного имени. Значение, а не
 *                                  примечание в документации, потому что
 *                                  пометку обязана нести каждая подсказка
 *                                  (UI-13), а не тот, кто её пишет
 * @param fields                    поля системы; пусто, если каталога нет или
 *                                  он не прочитан
 * @param detail                    почему каталог не прочитан; только у
 *                                  {@code UNREADABLE}
 */
public record FieldCatalogView(
        String connector,
        String state,
        String origin,
        @Schema(type = "string", format = "date") String capturedOn,
        boolean verifiedAgainstLiveSystem,
        List<CatalogField> fields,
        String detail) {

    public static FieldCatalogView of(String connector, FieldCatalogOutcome outcome) {
        return switch (outcome) {
            case FieldCatalogOutcome.Read read -> {
                FieldCatalog catalog = read.catalog();
                yield new FieldCatalogView(connector, "READ", catalog.origin(),
                        catalog.capturedOn().toString(), false, catalog.fields(), null);
            }
            case FieldCatalogOutcome.NotDeclared ignored ->
                    new FieldCatalogView(connector, "NOT_DECLARED", null, null, false, List.of(), null);
            case FieldCatalogOutcome.Unreadable unreadable ->
                    new FieldCatalogView(connector, "UNREADABLE", null, null, false, List.of(),
                            unreadable.detail());
        };
    }
}
