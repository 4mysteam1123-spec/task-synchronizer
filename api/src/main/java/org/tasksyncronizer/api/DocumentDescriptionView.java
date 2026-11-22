package org.tasksyncronizer.api;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

/**
 * Что поверхность отвечает на чтение описания конфигурационного документа
 * (FAPI-15).
 *
 * @param schema               одна JSON Schema документа целиком: конверт со
 *                             вставленными схемами зарегистрированных секций
 * @param nativeFieldLocations образцы указателей (JSON Pointer) на места, где
 *                             ожидается нативное имя поля внешней системы, с
 *                             {@code {side}} на положении метки стороны потока
 *                             и {@code *} на положении, имя которого заранее не
 *                             известно. Выведены из пометок в самих схемах
 *                             секций (FC-9), а не объявлены здесь: место, где
 *                             описана форма секции, ровно одно
 */
public record DocumentDescriptionView(JsonNode schema, List<String> nativeFieldLocations) {
}
