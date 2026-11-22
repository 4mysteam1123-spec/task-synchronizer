package org.tasksyncronizer.api;

import org.tasksyncronizer.core.flowadmin.FlowConfigRevisionSummary;

import java.time.Instant;

/**
 * Строка перечня версий документа потока (FAPI-8) — без самого документа:
 * перечень читается, чтобы выбрать версию, и тянуть вместе с ним всю историю
 * потока ради одного числа незачем.
 */
public record RevisionView(long version, Instant createdAt) {

    static RevisionView of(FlowConfigRevisionSummary summary) {
        return new RevisionView(summary.version(), summary.createdAt());
    }
}
