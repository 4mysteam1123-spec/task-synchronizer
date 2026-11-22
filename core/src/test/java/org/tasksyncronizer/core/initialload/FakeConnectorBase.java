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
import org.tasksyncronizer.core.connector.PartialUpdateSupport;
import org.tasksyncronizer.core.connector.ScopeDescriptor;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.tasksyncronizer.core.connector.CommentDraft;
import org.tasksyncronizer.core.connector.CommentPresence;
import org.tasksyncronizer.core.connector.ExternalComment;

/**
 * The parts of the contract a test's fake external system does not care about.
 *
 * <p>Every method a subclass leaves alone throws rather than answering
 * plausibly: a test that reaches one of them is exercising something it did not
 * mean to, and an empty answer would hide that.
 */
abstract class FakeConnectorBase implements Connector {

    @Override
    public ConnectorCapabilities capabilities() {
        return ConnectorCapabilities.builder().partialUpdate(PartialUpdateSupport.supported()).build();
    }

    @Override
    public void checkAccess() {
        // These fakes stand in for a reachable system; a load only ever runs
        // against one whose activation already asked.
    }

    @Override
    public Page<ExternalEntity> listChanged(ScopeDescriptor scope, Instant since, Optional<PageCursor> cursor) {
        throw new UnsupportedOperationException("this fake is not paged");
    }

    @Override
    public Page<String> listIds(ScopeDescriptor scope, Optional<PageCursor> cursor) {
        throw new UnsupportedOperationException("the load pages through listChanged");
    }

    @Override
    public Optional<ExternalEntity> get(String id) {
        throw new UnsupportedOperationException("not exercised here");
    }

    @Override
    public String create(EntityDraft draft) {
        throw new UnsupportedOperationException("not exercised here");
    }

    @Override
    public void update(String id, EntityPatch patch) {
        throw new UnsupportedOperationException("not exercised here");
    }

    @Override
    public void delete(String id) {
    }

    @Override
    public AttachmentContent downloadAttachment(String attachmentId) {
        throw new UnsupportedOperationException("not exercised here");
    }

    @Override
    public AttachmentRef uploadAttachment(String entityId, AttachmentUpload upload) {
        throw new UnsupportedOperationException("not exercised here");
    }

    @Override
    public CommentPresence commentPresence(ExternalEntity entity) {
        throw new UnsupportedOperationException("not exercised here");
    }

    @Override
    public List<ExternalComment> listComments(String entityId) {
        throw new UnsupportedOperationException("not exercised here");
    }

    @Override
    public ExternalComment addComment(String entityId, CommentDraft draft) {
        throw new UnsupportedOperationException("not exercised here");
    }

}
