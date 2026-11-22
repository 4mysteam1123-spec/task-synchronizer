package org.tasksyncronizer.core.connector;

import java.util.Objects;

/**
 * The external system refused a <b>modifying</b> write because it has no record
 * with that identifier (CONN-23, D76).
 *
 * <p><b>It means "there is no target", never "the target was deleted."</b> A
 * connector is not obliged to tell those apart and in general cannot: both
 * systems this repository connects answer a write to a deleted identifier and
 * to one that never existed alike, and one of them answers a work item whose
 * team project is gone under the same status (TFS-21). The verdict about a
 * deletion is the core's, and it is reached by reconciling the pair — this
 * refusal only names a reason to reconcile it (DEL-8).
 *
 * <p><b>Permanent, which is why it is a plain {@link ConnectorException}.</b>
 * Classified as transient it would be retried through every tier of D35 against
 * a record that is not coming back; left unclassified it would travel to the
 * path that parks a pair under a cause about something else.
 *
 * <p><b>{@code delete} never raises it, and cannot.</b> For a deletion "there is
 * no record" is the goal reached rather than the goal missed, and idempotence
 * (D4, F9) is released only by a declared {@code supportsDeletion: false}
 * (CONN-23.4). Raised there it would put a pair on an addressed reconciliation
 * at the very moment the platform had carried its deletion through.
 *
 * <p><b>A refusal by credentials is never this.</b> CONN-21 is not weakened in
 * any degree by this type: read as an absent target, a refusal a system gives an
 * unauthenticated request would say that every record behind it had vanished —
 * one at a time, as each pair's write is attempted.
 *
 * @param id the identifier the system was asked to write to, as the core
 *           supplied it — so the pair the addressed reconciliation is about can
 *           be named without parsing a message
 */
public class TargetMissingException extends ConnectorException {

    private final transient String id;

    public TargetMissingException(String id, String message) {
        super(message);
        this.id = Objects.requireNonNull(id, "id");
    }

    public TargetMissingException(String id, String message, Throwable cause) {
        super(message, cause);
        this.id = Objects.requireNonNull(id, "id");
    }

    /** The identifier the write was addressed to. */
    public String id() {
        return id;
    }
}
