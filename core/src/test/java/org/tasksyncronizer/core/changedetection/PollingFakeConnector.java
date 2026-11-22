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
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.tasksyncronizer.core.connector.CommentDraft;
import org.tasksyncronizer.core.connector.CommentPresence;
import org.tasksyncronizer.core.connector.ExternalComment;

/**
 * An external system whose records carry distinct modification times, answering
 * {@code listChanged} the way the contract requires a connector to (D40, D119):
 * ascending {@code updated_at}, {@code id} as tiebreak, one page at a time,
 * everything at or after {@code since}.
 *
 * <p>A fake rather than a mock. What these tests are about is which window the
 * <em>next</em> cycle asks for after this one committed — a claim about state
 * carried between two calls, which a stubbed return value cannot express — and
 * the ordering guarantee itself, which a mock would simply assert away.
 */
final class PollingFakeConnector implements Connector {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Map<String, ExternalEntity> entities = new LinkedHashMap<>();
    private final List<Instant> sinceAskedFor = new ArrayList<>();
    private final List<ScopeDescriptor> scopesAskedFor = new ArrayList<>();
    private final int pageSize;
    private final boolean idCursorPagination;
    private boolean readsRefused;
    private int readsIssued;

    private PollingFakeConnector(int pageSize, boolean idCursorPagination) {
        this.pageSize = pageSize;
        this.idCursorPagination = idCursorPagination;
    }

    static PollingFakeConnector empty() {
        return new PollingFakeConnector(50, true);
    }

    static PollingFakeConnector paging(int pageSize) {
        return new PollingFakeConnector(pageSize, true);
    }

    /** A connector that cannot promise a deterministic {@code id} tiebreak (D119). */
    static PollingFakeConnector withoutIdCursorPagination() {
        return new PollingFakeConnector(50, false);
    }

    /** Adds or replaces one record, as an edit in the external system would. */
    PollingFakeConnector holding(String id, Instant updatedAt) {
        entities.put(id, new ExternalEntity(
                id, updatedAt, false, MAPPER.createObjectNode().put("summary", id)));
        return this;
    }

    /** As {@link #holding}, with a {@code status} a skip rule can be written against. */
    PollingFakeConnector holdingWithStatus(String id, Instant updatedAt, String status) {
        entities.put(id, new ExternalEntity(id, updatedAt, false,
                MAPPER.createObjectNode().put("summary", id).put("status", status)));
        return this;
    }

    /**
     * A tombstone: the record is still enumerated by {@code listChanged}, and it
     * says it is gone. What a system that keeps deletion markers reports, and the
     * documented place it reports them.
     */
    PollingFakeConnector holdingTombstone(String id, Instant updatedAt) {
        entities.put(id, new ExternalEntity(
                id, updatedAt, true, MAPPER.createObjectNode().put("summary", id)));
        return this;
    }

    /** Removes a record outright, as a hard delete in the source would. */
    PollingFakeConnector nolongerHolding(String id) {
        entities.remove(id);
        return this;
    }

    /**
     * Makes single-record reads fail, as a system that is up for listings and
     * refusing reads would — the shape a transient fault takes on the sweep's
     * one call.
     */
    PollingFakeConnector refusingReads() {
        this.readsRefused = true;
        return this;
    }

    /** How many single-record reads this system was asked for. */
    int readsIssued() {
        return readsIssued;
    }

    List<Instant> sinceAskedFor() {
        return List.copyOf(sinceAskedFor);
    }

    List<ScopeDescriptor> scopesAskedFor() {
        return List.copyOf(scopesAskedFor);
    }

    @Override
    public ConnectorCapabilities capabilities() {
        return ConnectorCapabilities.builder()
                .partialUpdate(PartialUpdateSupport.supported())
                .supportsIdCursorPagination(idCursorPagination)
                .build();
    }

    @Override
    public void checkAccess() {
    }

    @Override
    public Page<ExternalEntity> listChanged(
            ScopeDescriptor scope, Instant since, Optional<PageCursor> cursor) {

        if (cursor.isEmpty()) {
            sinceAskedFor.add(since);
            scopesAskedFor.add(scope);
        }
        List<ExternalEntity> changed = entities.values().stream()
                .filter(entity -> !entity.updatedAt().isBefore(since))
                .sorted(Comparator.comparing(ExternalEntity::updatedAt).thenComparing(ExternalEntity::id))
                .toList();

        int from = cursor.map(c -> Integer.parseInt(c.value())).orElse(0);
        int to = Math.min(from + pageSize, changed.size());
        List<ExternalEntity> page = changed.subList(from, to);
        return to < changed.size() ? Page.of(page, new PageCursor(String.valueOf(to))) : Page.last(page);
    }

    @Override
    public Page<String> listIds(ScopeDescriptor scope, Optional<PageCursor> cursor) {
        return Page.last(List.copyOf(entities.keySet()));
    }

    @Override
    public Optional<ExternalEntity> get(String id) {
        readsIssued++;
        if (readsRefused) {
            throw new IllegalStateException("this external system is refusing reads");
        }
        return Optional.ofNullable(entities.get(id));
    }

    @Override
    public String create(EntityDraft draft) {
        throw new UnsupportedOperationException("this fake is the source side, never the target");
    }

    @Override
    public void update(String id, EntityPatch patch) {
        throw new UnsupportedOperationException(
                "CD-19: the cycle writes nothing to the counterpart of an already-paired record");
    }

    @Override
    public void delete(String id) {
        throw new UnsupportedOperationException("deletion belongs to `deletions` (D14)");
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
