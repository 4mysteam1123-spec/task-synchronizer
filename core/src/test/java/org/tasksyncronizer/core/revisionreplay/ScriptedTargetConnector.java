package org.tasksyncronizer.core.revisionreplay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.tasksyncronizer.core.connector.AttachmentContent;
import org.tasksyncronizer.core.connector.AttachmentRef;
import org.tasksyncronizer.core.connector.AttachmentUpload;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.CanonFieldChange;
import org.tasksyncronizer.core.connector.ConnectorCapabilities;
import org.tasksyncronizer.core.connector.EntityDraft;
import org.tasksyncronizer.core.connector.EntityPatch;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.connector.Page;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.ScopeDescriptor;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.tasksyncronizer.core.connector.CommentDraft;
import org.tasksyncronizer.core.connector.CommentPresence;
import org.tasksyncronizer.core.connector.ExternalComment;

/**
 * A receiving system that misbehaves on cue: somebody else edits a record
 * behind the platform's back after so many writes, or the system refuses the
 * write after so many.
 *
 * <p>One connector with two knobs rather than two connectors, because what each
 * of the two cases is about is the <em>same</em> moment in a batch reached in
 * two different ways — and the whole point of RR-4 is that the batch stops
 * identically for both.
 */
final class ScriptedTargetConnector implements Connector {

    private final InMemoryConnector store = InMemoryConnector.builder().build();

    private int updates;
    private int meddleAfter = -1;
    private Map<String, String> meddledValues = Map.of("name", "renamed by somebody else");
    private int refuseAfter = -1;
    private int vanishAfter = -1;
    private String refusedState;
    private RuntimeException refusal;

    /** A third party edits the record once this many writes have landed. */
    ScriptedTargetConnector meddleAfter(int writes) {
        this.meddleAfter = writes;
        return this;
    }

    /**
     * What that third party writes, by native field — the title by default.
     *
     * <p>More than one field because a stop is reported per <em>field</em>: a
     * meddler that only ever touched one could not tell a report that names the
     * field from one that names the set of them.
     */
    ScriptedTargetConnector meddlingWith(Map<String, String> values) {
        this.meddledValues = Map.copyOf(values);
        return this;
    }

    /** The system refuses every write past this many. */
    ScriptedTargetConnector refuseAfter(int writes, RuntimeException refusal) {
        this.refuseAfter = writes;
        this.refusal = refusal;
        return this;
    }

    /**
     * The record goes away once this many writes have landed — deleted in the
     * receiving system while a batch of its history was being carried to it.
     *
     * <p>Every later write is refused by the name CONN-23 gives that refusal,
     * and every read comes back empty: which is the pair of answers that lets
     * the core tell "there is no target" from "the target was deleted" — the
     * second is its own verdict to reach and never the connector's to claim.
     */
    ScriptedTargetConnector vanishAfter(int writes) {
        this.vanishAfter = writes;
        return this;
    }

    /** Whatever caused the refusals is gone, as an operator's fix makes it. */
    ScriptedTargetConnector stopRefusing() {
        this.refuseAfter = -1;
        this.refusedState = null;
        return this;
    }

    /**
     * A status model that has no such state: every write carrying it is refused,
     * however often it is tried (D115).
     */
    ScriptedTargetConnector refusingTheState(String state, RuntimeException refusal) {
        this.refusedState = state;
        this.refusal = refusal;
        return this;
    }

    List<EntityPatch> patchesReceived() {
        return store.patchesReceived();
    }

    @Override
    public void update(String id, EntityPatch patch) {
        if (vanishAfter >= 0 && updates >= vanishAfter) {
            store.delete(id);
        }
        if (refuseAfter >= 0 && updates >= refuseAfter) {
            throw refusal;
        }
        if (refusedState != null && carries(patch, refusedState)) {
            throw refusal;
        }
        store.update(id, patch);
        updates++;
        if (meddleAfter >= 0 && updates == meddleAfter) {
            ExternalEntity stored = store.get(id).orElseThrow();
            ObjectNode edited = ((ObjectNode) stored.nativePayload()).deepCopy();
            meddledValues.forEach(edited::put);
            store.seed(id, stored.updatedAt(), edited);
        }
    }

    @Override
    public ConnectorCapabilities capabilities() {
        return store.capabilities();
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
        return store.get(id).filter(entity -> !entity.deleted());
    }

    @Override
    public String create(EntityDraft draft) {
        return store.create(draft);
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

    private static boolean carries(EntityPatch patch, String state) {
        return patch.changes().stream()
                .anyMatch(change -> change instanceof CanonFieldChange.ResolvedValue value
                        && "status".equals(value.canonField())
                        && state.equals(value.nativeValue().asText()));
    }

    JsonNode stored(String id) {
        return store.get(id).orElseThrow().nativePayload();
    }
}
