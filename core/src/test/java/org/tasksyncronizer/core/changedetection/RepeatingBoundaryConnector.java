package org.tasksyncronizer.core.changedetection;

import com.fasterxml.jackson.databind.ObjectMapper;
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
 * An external system whose pages overlap by one record — the cursor points
 * <em>at</em> the last record of the previous page rather than past it, which is
 * what an inclusive keyset bound does.
 *
 * <p>The benign half of the page-boundary story (CD-10.2), and here so that it
 * cannot be confused with the other half: this connector keeps its ordering
 * promise and declares so.
 */
final class RepeatingBoundaryConnector implements Connector {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Instant updatedAt;

    RepeatingBoundaryConnector(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }

    @Override
    public ConnectorCapabilities capabilities() {
        return ConnectorCapabilities.builder()
                .partialUpdate(PartialUpdateSupport.supported())
                .supportsIdCursorPagination(true)
                .build();
    }

    @Override
    public void checkAccess() {
    }

    @Override
    public Page<ExternalEntity> listChanged(
            ScopeDescriptor scope, Instant since, Optional<PageCursor> cursor) {

        if (cursor.isEmpty()) {
            return Page.of(List.of(entity("EXT-1")), new PageCursor("EXT-1"));
        }
        // Inclusive of the anchor, so EXT-1 comes back a second time.
        return Page.last(List.of(entity("EXT-1"), entity("EXT-2")));
    }

    private ExternalEntity entity(String id) {
        return new ExternalEntity(id, updatedAt, false, MAPPER.createObjectNode().put("summary", id));
    }

    @Override
    public Page<String> listIds(ScopeDescriptor scope, Optional<PageCursor> cursor) {
        return Page.last(List.of("EXT-1", "EXT-2"));
    }

    @Override
    public Optional<ExternalEntity> get(String id) {
        return Optional.of(entity(id));
    }

    @Override
    public String create(EntityDraft draft) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void update(String id, EntityPatch patch) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void delete(String id) {
        throw new UnsupportedOperationException();
    }

    @Override
    public AttachmentContent downloadAttachment(String attachmentId) {
        throw new UnsupportedOperationException();
    }

    @Override
    public AttachmentRef uploadAttachment(String entityId, AttachmentUpload upload) {
        throw new UnsupportedOperationException();
    }

    @Override
    public CommentPresence commentPresence(ExternalEntity entity) {
        throw new UnsupportedOperationException();
    }

    @Override
    public List<ExternalComment> listComments(String entityId) {
        throw new UnsupportedOperationException();
    }

    @Override
    public ExternalComment addComment(String entityId, CommentDraft draft) {
        throw new UnsupportedOperationException();
    }

}
