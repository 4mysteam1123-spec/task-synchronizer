package org.tasksyncronizer.core.pairinspection;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.tasksyncronizer.core.operatorconsole.SyncIncident;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Ответ поиска по идентификатору (INSP-1 — INSP-4).
 *
 * <p>Отдаётся целиком, страниц нет: верхняя граница результата — потоки
 * развёртывания на две стороны, то есть десятки, и курсор здесь стоил бы
 * дороже, чем экономил. Именно поэтому {@link #total()} — это размер списка, а
 * не отдельное число: они не могут разойтись, потому что отдано всё.
 *
 * <p>{@code searchedIn} и {@code limitations} в ответе всегда, а не только
 * когда ничего не нашлось: «нашлось три» без них читается как «их три», хотя
 * четвёртая новость могла быть в инциденте уровня потока, которого этот поиск
 * не видит по построению.
 *
 * @param readAt момент чтения из базы — половина карточки датируется своей
 *               отметкой, и поиск тоже (INSP-10)
 */
public record PairSearchResult(
        String identifier,
        List<PairMatch> pairs,
        List<SyncIncident> incidents,
        Set<SearchedIn> searchedIn,
        Set<SearchLimitation> limitations,
        Instant readAt) {

    public PairSearchResult {
        Objects.requireNonNull(identifier, "identifier");
        pairs = List.copyOf(Objects.requireNonNull(pairs, "pairs"));
        incidents = List.copyOf(Objects.requireNonNull(incidents, "incidents"));
        searchedIn = Set.copyOf(Objects.requireNonNull(searchedIn, "searchedIn"));
        limitations = Set.copyOf(Objects.requireNonNull(limitations, "limitations"));
        Objects.requireNonNull(readAt, "readAt");
    }

    /**
     * Сколько пар найдено — ровно столько, сколько отдано.
     *
     * <p>Число называется, потому что молчание о полноте на экране поиска
     * читается как полнота (INSP-2); совпадение с длиной списка — свойство
     * отсутствия страниц, и когда страницы понадобятся, разойдутся именно эти
     * два числа.
     *
     * <p>Помечено для сериализации явно: у record'а Jackson выкладывает
     * компоненты, а не выведенные методы, — то есть без пометки число не
     * доехало бы до экрана вовсе, и молчание о полноте вернулось бы тем самым
     * путём, который это требование закрывает. Тот же приём и по той же
     * причине, что у {@code IncidentDetail}.
     */
    @JsonProperty("total")
    public int total() {
        return pairs.size();
    }
}
