package org.tasksyncronizer.api.publicapi;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Настройки публичной группы путей (PUB-1).
 *
 * <p>Собственная настройка, независимая от управления потоками и консоли:
 * публичная группа отдаётся другим сервисам без аутентификации (D148), и
 * открывать её вместе с чужой поверхностью значило бы открыть её там, где об
 * этом не просили.
 *
 * <p>Учётной записи у группы нет и не будет: её пути анонимны, а какие пути
 * анонимны, объявляет единственный модуль, владеющий цепочкой фильтров.
 *
 * @param enabled поднимать ли пути группы. По умолчанию нет: обновление версии
 *                само по себе нового открытого пути не добавляет (D125)
 */
@ConfigurationProperties(prefix = "tasksyncronizer.public-api")
public record PublicApiProperties(boolean enabled) {

    /** Настройка, которой публичная группа включается. */
    public static final String ENABLED_PROPERTY = "tasksyncronizer.public-api.enabled";
}
