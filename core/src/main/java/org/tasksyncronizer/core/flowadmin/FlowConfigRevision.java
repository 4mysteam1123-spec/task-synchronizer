package org.tasksyncronizer.core.flowadmin;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Одно принятое сохранение документа потока (FAPI-8): документ, версия,
 * которую он получил, и время.
 *
 * <p>Учётной записи здесь нет намеренно. История существует ради одной
 * операции — вернуть перезаписанный документ; кто именно его перезаписал, —
 * вопрос операторского журнала ({@code operation_log}, D72), который
 * принадлежит {@code operator-console}, и строить его второй экземпляр раньше
 * владельца запрещено тем же правилом, которым запрещено второе хранилище
 * инцидентов.
 */
public record FlowConfigRevision(UUID flowId, long version, JsonNode document, Instant createdAt) {

    public FlowConfigRevision {
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(document, "document");
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
