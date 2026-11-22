package org.tasksyncronizer.core.initialload;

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
 * An external system holding a fixed set of records, handed out one page at a
 * time, recording how the load asked for them.
 *
 * <p>A fake rather than a mock: what these tests are about is which page the
 * next batch asks for after a restart, and that is a claim about state carried
 * across two calls — a stubbed return value cannot express it.
 */
final class PagedFakeConnector implements Connector {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final List<List<ExternalEntity>> pages;
    private final List<Optional<PageCursor>> cursorsAskedFor = new ArrayList<>();
    private final List<Instant> sinceAskedFor = new ArrayList<>();

    private PagedFakeConnector(List<List<ExternalEntity>> pages) {
        this.pages = pages;
    }

    /** As {@link #holding}, with each record carrying {@code keyPrefix + n} as its {@code key}. */
    static PagedFakeConnector holdingKeyed(int total, int pageSize, String keyPrefix) {
        return holdingKeyedAs(total, pageSize, "key", keyPrefix);
    }

    /** As {@link #holdingKeyed}, under a native field name of the test's choosing. */
    static PagedFakeConnector holdingKeyedAs(int total, int pageSize, String field, String keyPrefix) {
        PagedFakeConnector connector = holding(total, pageSize);
        int n = 0;
        for (List<ExternalEntity> page : connector.pages) {
            for (ExternalEntity entity : page) {
                ((com.fasterxml.jackson.databind.node.ObjectNode) entity.nativePayload())
                        .put(field, keyPrefix + ++n);
            }
        }
        return connector;
    }

    /** {@code pageSize} records per page, {@code total} records in all. */
    static PagedFakeConnector holding(int total, int pageSize) {
        List<List<ExternalEntity>> pages = new ArrayList<>();
        List<ExternalEntity> current = new ArrayList<>();
        for (int i = 1; i <= total; i++) {
            current.add(new ExternalEntity(
                    "EXT-" + i,
                    Instant.parse("2026-01-01T00:00:00Z"),
                    false,
                    MAPPER.createObjectNode().put("summary", "record " + i)));
            if (current.size() == pageSize) {
                pages.add(List.copyOf(current));
                current.clear();
            }
        }
        if (!current.isEmpty()) {
            pages.add(List.copyOf(current));
        }
        return new PagedFakeConnector(pages);
    }

    List<Optional<PageCursor>> cursorsAskedFor() {
        return List.copyOf(cursorsAskedFor);
    }

    List<Instant> sinceAskedFor() {
        return List.copyOf(sinceAskedFor);
    }

    @Override
    public Page<ExternalEntity> listChanged(ScopeDescriptor scope, Instant since, Optional<PageCursor> cursor) {
        cursorsAskedFor.add(cursor);
        sinceAskedFor.add(since);

        int index = cursor.map(value -> Integer.parseInt(value.value())).orElse(0);
        List<ExternalEntity> items = pages.get(index);
        return index + 1 < pages.size()
                ? Page.of(items, new PageCursor(String.valueOf(index + 1)))
                : Page.last(items);
    }

    @Override
    public ConnectorCapabilities capabilities() {
        return ConnectorCapabilities.builder().partialUpdate(PartialUpdateSupport.supported()).build();
    }

    @Override
    public void checkAccess() {
    }

    @Override
    public Page<String> listIds(ScopeDescriptor scope, Optional<PageCursor> cursor) {
        throw new UnsupportedOperationException("the load pages through listChanged, not listIds");
    }

    @Override
    public Optional<ExternalEntity> get(String id) {
        return Optional.empty();
    }

    @Override
    public String create(EntityDraft draft) {
        throw new UnsupportedOperationException("not exercised here");
    }

    @Override
    public void update(String id, EntityPatch patch) {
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
