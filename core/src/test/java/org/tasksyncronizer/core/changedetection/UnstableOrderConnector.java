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
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.tasksyncronizer.core.connector.CommentDraft;
import org.tasksyncronizer.core.connector.CommentPresence;
import org.tasksyncronizer.core.connector.ExternalComment;

/**
 * An external system that orders records sharing one {@code updated_at}
 * differently from one request to the next — the case
 * {@code supportsIdCursorPagination: false} exists to declare (D119).
 *
 * <p>Honest about it: {@link #capabilities()} says {@code false}. What it models
 * is the API, not a misbehaving connector — plenty of search-backed endpoints
 * page by offset over a result set they re-sort per request, and a connector
 * over one cannot make a promise its system does not keep.
 *
 * <p>Two records per page, and the second request rotates the order, so the
 * record that sat at the boundary is on neither page.
 */
final class UnstableOrderConnector implements Connector {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int PAGE_SIZE = 2;

    private final List<String> ids;
    private final Instant sharedUpdatedAt;
    private int requests;

    UnstableOrderConnector(List<String> ids, Instant sharedUpdatedAt) {
        this.ids = List.copyOf(ids);
        this.sharedUpdatedAt = sharedUpdatedAt;
    }

    @Override
    public ConnectorCapabilities capabilities() {
        return ConnectorCapabilities.builder()
                .partialUpdate(PartialUpdateSupport.supported())
                .supportsIdCursorPagination(false)
                .build();
    }

    @Override
    public void checkAccess() {
    }

    @Override
    public Page<ExternalEntity> listChanged(
            ScopeDescriptor scope, Instant since, Optional<PageCursor> cursor) {

        // The same set, re-sorted per request: the offset the previous page
        // handed back now indexes a different record.
        List<String> ordered = new ArrayList<>(ids);
        java.util.Collections.rotate(ordered, requests++);

        int from = cursor.map(c -> Integer.parseInt(c.value())).orElse(0);
        int to = Math.min(from + PAGE_SIZE, ordered.size());
        List<ExternalEntity> page = ordered.subList(from, to).stream().map(this::entity).toList();
        return to < ordered.size() ? Page.of(page, new PageCursor(String.valueOf(to))) : Page.last(page);
    }

    private ExternalEntity entity(String id) {
        return new ExternalEntity(id, sharedUpdatedAt, false,
                MAPPER.createObjectNode().put("summary", id));
    }

    @Override
    public Page<String> listIds(ScopeDescriptor scope, Optional<PageCursor> cursor) {
        return Page.last(ids);
    }

    @Override
    public Optional<ExternalEntity> get(String id) {
        return ids.contains(id) ? Optional.of(entity(id)) : Optional.empty();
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
