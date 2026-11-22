package org.tasksyncronizer.core.initialload;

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
import org.tasksyncronizer.core.connector.RevisionRef;
import org.tasksyncronizer.core.connector.ScopeDescriptor;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.tasksyncronizer.core.connector.CommentDraft;
import org.tasksyncronizer.core.connector.CommentPresence;
import org.tasksyncronizer.core.connector.ExternalComment;

/**
 * Any connector, plus a record of the scopes it was handed.
 *
 * <p>A decorator rather than a second scope-honouring fake: what a pass hands
 * its connector is the thing under test here, and how a system understands a
 * scope is {@link org.tasksyncronizer.core.connector.InMemoryConnector}'s
 * already — including the D98 refusal of a scope it cannot honour. Two fakes
 * with two grammars means the refusal contract can be fixed in one and stay
 * broken in the other, which is exactly what happened while both existed.
 *
 * <p>Recording is the whole addition: a pass that handed a connector the wrong
 * side's expression, or none at all, has no other symptom — it returns records,
 * and every assertion about them passes.
 */
final class ScopeRecordingConnector implements Connector {

    private final Connector delegate;
    private final List<ScopeDescriptor> scopesAskedFor = new ArrayList<>();

    ScopeRecordingConnector(Connector delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    /** Every scope this connector was enumerated with, in order. */
    List<ScopeDescriptor> scopesAskedFor() {
        return List.copyOf(scopesAskedFor);
    }

    @Override
    public Page<ExternalEntity> listChanged(ScopeDescriptor scope, Instant since, Optional<PageCursor> cursor) {
        scopesAskedFor.add(scope);
        return delegate.listChanged(scope, since, cursor);
    }

    @Override
    public Page<String> listIds(ScopeDescriptor scope, Optional<PageCursor> cursor) {
        scopesAskedFor.add(scope);
        return delegate.listIds(scope, cursor);
    }

    // ------------------------------------------------- plain delegation below

    @Override
    public ConnectorCapabilities capabilities() {
        return delegate.capabilities();
    }

    @Override
    public void checkAccess() {
        delegate.checkAccess();
    }

    @Override
    public Optional<ExternalEntity> get(String id) {
        return delegate.get(id);
    }

    @Override
    public String create(EntityDraft draft) {
        return delegate.create(draft);
    }

    @Override
    public void update(String id, EntityPatch patch) {
        delegate.update(id, patch);
    }

    @Override
    public void delete(String id) {
        delegate.delete(id);
    }

    @Override
    public List<RevisionRef> listRevisions(String id, Optional<String> sinceRevision) {
        return delegate.listRevisions(id, sinceRevision);
    }

    @Override
    public ExternalEntity getAtRevision(String id, String revision) {
        return delegate.getAtRevision(id, revision);
    }

    @Override
    public AttachmentContent downloadAttachment(String attachmentId) {
        return delegate.downloadAttachment(attachmentId);
    }

    @Override
    public AttachmentRef uploadAttachment(String entityId, AttachmentUpload upload) {
        return delegate.uploadAttachment(entityId, upload);
    }

    @Override
    public CommentPresence commentPresence(ExternalEntity entity) {
        return delegate.commentPresence(entity);
    }

    @Override
    public List<ExternalComment> listComments(String entityId) {
        return delegate.listComments(entityId);
    }

    @Override
    public ExternalComment addComment(String entityId, CommentDraft draft) {
        return delegate.addComment(entityId, draft);
    }

}
