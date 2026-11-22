package org.tasksyncronizer.api.publicapi;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

/**
 * Ответ поиска пары для сервисов (PUB-4) — {@code v1}.
 *
 * <p>Собственный тип, а не запись ядра: форма на проводе — контракт версии
 * (PUB-7), и переименование компонента во внутреннем типе не должно молча
 * менять то, что читает чужой сервис. Страниц нет, поэтому {@code total} —
 * длина списка.
 *
 * <p>По той же причине имя схемы в описании контракта задано явно, а не взято у
 * класса: из него порождённый клиент называет свой класс, и переименование
 * класса здесь меняло бы код потребителя. Имена трёх схем ответа сверяет
 * {@code PublicApiDescriptionTest}.
 */
@Schema(name = "PairSearchResult")
public record PublicPairsView(
        @Schema(requiredMode = REQUIRED,
                description = "Найденные пары, упорядоченные по потоку; одна запись законно спарена"
                        + " в нескольких потоках")
        List<PublicPairView> pairs,
        @Schema(requiredMode = REQUIRED, description = "Число элементов `pairs`: страниц у ответа нет")
        int total) {

    static PublicPairsView of(List<PublicPairView> pairs) {
        return new PublicPairsView(List.copyOf(pairs), pairs.size());
    }
}
