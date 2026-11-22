package org.tasksyncronizer.api.fieldcatalog;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/**
 * Каталог нативных полей одной системы — артефакт, объявленный развёртыванием
 * и подписанный тем, кто его снял (FLD-1, FLD-3).
 *
 * <p><b>Каталог ничего не утверждает о живой системе.</b> Платформа её схему не
 * читает (D9 и D10 сняты изменением {@code drop-schema-discovery}) и сверить
 * перечень ей не с чем. Отсюда обязательная подпись: каталог описывает
 * состояние <em>какой-то</em> инсталляции на <em>какой-то</em> момент, и без
 * этих двух фактов подсказка из него неотличима от знания платформы о целевой
 * системе — знания, которого у платформы нет.
 *
 * @param connector  имя коннектора в этом развёртывании, то есть то, чем
 *                   сторона потока названа в конверте (D79)
 * @param origin     откуда снят перечень, свободной формой
 * @param capturedOn когда снят
 * @param fields     поля системы; пустой перечень — законный каталог
 */
public record FieldCatalog(String connector, String origin, LocalDate capturedOn, List<CatalogField> fields) {

    public FieldCatalog {
        Objects.requireNonNull(connector, "connector");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(capturedOn, "capturedOn");
        fields = List.copyOf(Objects.requireNonNull(fields, "fields"));
    }
}
