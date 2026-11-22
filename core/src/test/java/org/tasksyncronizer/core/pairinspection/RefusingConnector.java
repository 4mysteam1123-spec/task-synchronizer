package org.tasksyncronizer.core.pairinspection;

import org.tasksyncronizer.core.connector.AttachmentContent;
import org.tasksyncronizer.core.connector.AttachmentRef;
import org.tasksyncronizer.core.connector.AttachmentUpload;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ConnectorCapabilities;
import org.tasksyncronizer.core.connector.EntityDraft;
import org.tasksyncronizer.core.connector.EntityPatch;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.Page;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.PartialUpdateSupport;
import org.tasksyncronizer.core.connector.ScopeDescriptor;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.tasksyncronizer.core.connector.CommentDraft;
import org.tasksyncronizer.core.connector.CommentPresence;
import org.tasksyncronizer.core.connector.ExternalComment;

/**
 * Система, отказывающая на чтении — тем отказом, который ей дали.
 *
 * <p>Всё, чего живое чтение делать не должно, здесь бросает: попадание в один
 * из этих методов означает, что исследование сделало то, чего ему нельзя, —
 * записало прежде всего (INSP-14).
 */
final class RefusingConnector implements Connector {

    private final RuntimeException refusal;

    RefusingConnector(RuntimeException refusal) {
        this.refusal = refusal;
    }

    @Override
    public ConnectorCapabilities capabilities() {
        return ConnectorCapabilities.builder()
                .partialUpdate(PartialUpdateSupport.supported())
                .build();
    }

    @Override
    public void checkAccess() {
    }

    @Override
    public Optional<ExternalEntity> get(String id) {
        throw refusal;
    }

    @Override
    public Page<ExternalEntity> listChanged(
            ScopeDescriptor scope, Instant since, Optional<PageCursor> cursor) {
        throw unexpected("listChanged");
    }

    @Override
    public Page<String> listIds(ScopeDescriptor scope, Optional<PageCursor> cursor) {
        throw unexpected("listIds");
    }

    @Override
    public String create(EntityDraft draft) {
        throw unexpected("create");
    }

    @Override
    public void update(String id, EntityPatch patch) {
        throw unexpected("update");
    }

    @Override
    public void delete(String id) {
        throw unexpected("delete");
    }

    @Override
    public AttachmentContent downloadAttachment(String attachmentId) {
        throw unexpected("downloadAttachment");
    }

    @Override
    public AttachmentRef uploadAttachment(String entityId, AttachmentUpload upload) {
        throw unexpected("uploadAttachment");
    }

    @Override
    public CommentPresence commentPresence(ExternalEntity entity) {
        throw unexpected("commentPresence");
    }

    @Override
    public List<ExternalComment> listComments(String entityId) {
        throw unexpected("listComments");
    }

    @Override
    public ExternalComment addComment(String entityId, CommentDraft draft) {
        throw unexpected("addComment");
    }

    private static AssertionError unexpected(String method) {
        return new AssertionError("исследование пары вызвало " + method
                + "; оно пользуется только читающими вызовами (INSP-14)");
    }
}
