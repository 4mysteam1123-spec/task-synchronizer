package org.tasksyncronizer.core.flowadmin;

import java.time.Instant;
import java.util.Objects;

/**
 * Строка перечня версий документа потока — без самого документа.
 *
 * <p>Отдельный тип, а не {@link FlowConfigRevision} с пустым документом:
 * перечень версий читается, чтобы <em>выбрать</em> версию, и отдавать вместе с
 * ним все документы потока означало бы тянуть всю его историю ради одного
 * числа.
 */
public record FlowConfigRevisionSummary(long version, Instant createdAt) {

    public FlowConfigRevisionSummary {
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
