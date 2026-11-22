package org.tasksyncronizer.core.revisionreplay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.tasksyncronizer.core.connector.AttachmentContent;
import org.tasksyncronizer.core.connector.AttachmentRef;
import org.tasksyncronizer.core.connector.AttachmentUpload;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ConnectorCapabilities;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.EntityDraft;
import org.tasksyncronizer.core.connector.EntityPatch;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.connector.Page;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.PartialUpdateSupport;
import org.tasksyncronizer.core.connector.RevisionRef;
import org.tasksyncronizer.core.connector.ScopeDescriptor;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.tasksyncronizer.core.connector.CommentDraft;
import org.tasksyncronizer.core.connector.CommentPresence;
import org.tasksyncronizer.core.connector.ExternalComment;

/**
 * An external system that keeps a per-entity history, as {@code
 * supportsRevisions} promises — an ordinary store for everything else.
 *
 * <p>A source rather than a target: what a test drives it for is the history it
 * hands back and the anchors it is asked for, and the states it serves per
 * revision are the only thing the replay can be judged against.
 */
final class HistoryKeepingConnector implements Connector {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant DAWN = Instant.parse("2026-09-01T00:00:00Z");

    private final InMemoryConnector store = InMemoryConnector.builder().build();
    /** Per entity, its revisions in chronological order and the state at each. */
    private final Map<String, Map<String, JsonNode>> history = new LinkedHashMap<>();
    private final List<Optional<String>> anchorsAskedFor = new ArrayList<>();

    /** Whether a connector that cannot filter server-side is being simulated. */
    private boolean servesTheWholeHistory;

    /** What the system answers when asked for a history at all, if it refuses. */
    private RuntimeException historyRefusal;

    /**
     * Appends one revision and makes its state the entity's current one, which
     * is what an edit in an external system does.
     */
    HistoryKeepingConnector revise(String id, String revision, JsonNode state) {
        history.computeIfAbsent(id, key -> new LinkedHashMap<>()).put(revision, state);
        store.seed(id, DAWN.plusSeconds(60L * history.get(id).size()), state);
        return this;
    }

    /**
     * As a system that serves the records and refuses their history behaves —
     * an integration account short of one right, which is the ordinary way this
     * happens.
     */
    HistoryKeepingConnector refusingTheHistory(RuntimeException refusal) {
        this.historyRefusal = refusal;
        return this;
    }

    /** As a system whose API offers no {@code sinceRevision} filter behaves (D110). */
    HistoryKeepingConnector servingTheWholeHistory() {
        servesTheWholeHistory = true;
        return this;
    }

    /**
     * Drops every revision before {@code revision} from the entity's history, as
     * a system that prunes its audit trail does — leaving an anchor the platform
     * still holds and the source no longer does (CONN-16.3).
     */
    HistoryKeepingConnector forgetHistoryBefore(String id, String revision) {
        Map<String, JsonNode> kept = new LinkedHashMap<>();
        boolean reached = false;
        for (Map.Entry<String, JsonNode> each : history.getOrDefault(id, Map.of()).entrySet()) {
            reached = reached || each.getKey().equals(revision);
            if (reached) {
                kept.put(each.getKey(), each.getValue());
            }
        }
        history.put(id, kept);
        return this;
    }

    List<Optional<String>> anchorsAskedFor() {
        return List.copyOf(anchorsAskedFor);
    }

    static JsonNode payload(String summary, String state) {
        try {
            return MAPPER.readTree("""
                    {"summary": "%s", "state": "%s"}""".formatted(summary, state));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public ConnectorCapabilities capabilities() {
        return ConnectorCapabilities.builder()
                .partialUpdate(PartialUpdateSupport.supported())
                .supportsRevisions(true)
                .build();
    }

    @Override
    public List<RevisionRef> listRevisions(String id, Optional<String> sinceRevision) {
        if (historyRefusal != null) {
            throw historyRefusal;
        }
        anchorsAskedFor.add(sinceRevision);
        List<String> revisions = new ArrayList<>(history.getOrDefault(id, Map.of()).keySet());
        if (sinceRevision.isPresent() && !servesTheWholeHistory) {
            int at = revisions.indexOf(sinceRevision.get());
            if (at < 0) {
                // CONN-16.3: an anchor the system no longer holds is a
                // non-transient refusal, never an empty answer.
                throw new ConnectorException(
                        "revision '" + sinceRevision.get() + "' is not part of " + id + "'s history");
            }
            revisions = revisions.subList(at + 1, revisions.size());
        }
        List<RevisionRef> refs = new ArrayList<>();
        for (String revision : revisions) {
            refs.add(new RevisionRef(revision, DAWN.plusSeconds(60L * (refs.size() + 1))));
        }
        return refs;
    }

    @Override
    public ExternalEntity getAtRevision(String id, String revision) {
        JsonNode state = history.getOrDefault(id, Map.of()).get(revision);
        if (state == null) {
            throw new ConnectorException("revision '" + revision + "' of " + id + " is no longer held");
        }
        return new ExternalEntity(id, DAWN, false, state);
    }

    @Override
    public void checkAccess() {
        store.checkAccess();
    }

    @Override
    public Page<ExternalEntity> listChanged(
            ScopeDescriptor scope, Instant since, Optional<PageCursor> cursor) {
        return store.listChanged(scope, since, cursor);
    }

    @Override
    public Page<String> listIds(ScopeDescriptor scope, Optional<PageCursor> cursor) {
        return store.listIds(scope, cursor);
    }

    @Override
    public Optional<ExternalEntity> get(String id) {
        return store.get(id);
    }

    @Override
    public String create(EntityDraft draft) {
        return store.create(draft);
    }

    @Override
    public void update(String id, EntityPatch patch) {
        store.update(id, patch);
    }

    @Override
    public void delete(String id) {
        store.delete(id);
    }

    @Override
    public AttachmentContent downloadAttachment(String attachmentId) {
        return store.downloadAttachment(attachmentId);
    }

    @Override
    public AttachmentRef uploadAttachment(String entityId, AttachmentUpload upload) {
        return store.uploadAttachment(entityId, upload);
    }

    @Override
    public CommentPresence commentPresence(ExternalEntity entity) {
        return store.commentPresence(entity);
    }

    @Override
    public List<ExternalComment> listComments(String entityId) {
        return store.listComments(entityId);
    }

    @Override
    public ExternalComment addComment(String entityId, CommentDraft draft) {
        return store.addComment(entityId, draft);
    }

    List<EntityPatch> patchesReceived() {
        return store.patchesReceived();
    }
}
