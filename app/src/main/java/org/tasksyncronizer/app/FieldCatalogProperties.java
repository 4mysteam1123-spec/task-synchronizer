package org.tasksyncronizer.app;

import java.nio.file.Path;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Где это развёртывание держит каталоги нативных полей (FLD-1).
 *
 * <p>Без значения по умолчанию, и это не забывчивость: каталог описывает
 * шаблоны какой-то инсталляции, значение по умолчанию сделало бы вид, что
 * платформа знает, где такое лежит. Не объявлено — каталога нет ни у одной
 * системы, и это нормальное состояние: развёртывание работает ровно как до
 * этой способности.
 *
 * @param directory каталог с файлами вида {@code <имя коннектора>.json}
 */
@ConfigurationProperties("tasksyncronizer.field-catalog")
record FieldCatalogProperties(Path directory) {
}
