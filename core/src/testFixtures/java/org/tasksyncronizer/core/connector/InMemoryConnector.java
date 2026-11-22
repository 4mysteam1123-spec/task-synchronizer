package org.tasksyncronizer.core.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

/**
 * A complete {@link Connector} backed by maps — for exercising core code that
 * has to drive <em>some</em> connector without dragging in an external system.
 *
 * <p>A fake, not a mock: it really stores what it is given and really answers
 * from what it stored, so a test asserts on observable outcomes rather than on
 * "was this method called". The one place it records interactions is
 * {@link #patchesReceived()}, because "what shape did {@code update} get"
 * <em>is</em> the D99/D104/D117 behavior under test.
 *
 * <p>Deliberately unremarkable: it patches field-by-field, pages
 * deterministically, and holds no credentials — the point is that core code
 * driving it looks the same as core code driving a real one.
 */
public final class InMemoryConnector implements Connector {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** The native field this system lists its attachment references under. */
    public static final String ATTACHMENTS_FIELD = "attachments";

    /**
     * The native field this system publishes its comment count under — the
     * cheap presence signal TFS' {@code System.CommentCount} is (CMT-7).
     *
     * <p>A payload <b>without</b> it is the other measured shape: sferaTasks'
     * paged projection carries no {@code comments} key at all, and a connector
     * reading that answers {@link CommentPresence#UNKNOWN} rather than
     * {@code NONE}.
     */
    public static final String COMMENT_COUNT_FIELD = "commentCount";

    private final ConnectorCapabilities capabilities;
    private final int pageSize;
    /** Ids this system serves by identifier and does not name in a listing. */
    private final Set<String> hiddenFromListings = new LinkedHashSet<>();

    /** Ids this system refuses to read, whatever it does with the rest. */
    private final Map<String, RuntimeException> refusedReads = new LinkedHashMap<>();
    private final Map<String, Integer> addressedReads = new java.util.concurrent.ConcurrentHashMap<>();

    /** Ids this system serves and refuses a write to, as if they were absent. */
    private final Set<String> refusedAsMissing = new LinkedHashSet<>();

    /** Ids this system serves exactly once more, and then no longer has. */
    private final Set<String> vanishingAfterARead = new LinkedHashSet<>();


    private final Map<String, ExternalEntity> entities = new LinkedHashMap<>();
    /** Flat, by attachment id: a blob belongs to this system, not to a record. */
    private final Map<String, StoredAttachment> attachments = new LinkedHashMap<>();
    /** Ids whose reference is served and whose content is not — a dangling reference. */
    private final Set<String> refusedDownloads = new LinkedHashSet<>();
    /** By entity id, oldest first — a comment belongs to a record here, as in both real systems. */
    private final Map<String, List<ExternalComment>> comments = new LinkedHashMap<>();
    private final AtomicInteger commentIds = new AtomicInteger();
    private final AtomicInteger commentCalls = new AtomicInteger();
    private final AtomicInteger commentReads = new AtomicInteger();
    private RuntimeException commentReadRefusal;
    private RuntimeException commentWriteRefusal;
    /** Armed once: the comment is written and the answer never arrives (CMT-9). */
    private RuntimeException nextCommentWriteLosesItsAnswer;
    private final List<EntityPatch> patchesReceived = new ArrayList<>();
    private final AtomicInteger createdIds = new AtomicInteger();
    private final AtomicInteger accessChecks = new AtomicInteger();

    private final AtomicInteger attachmentIds = new AtomicInteger();
    /** Every call of the two attachment methods, for "this tick asked nothing" (LINK-10.3). */
    private final AtomicInteger attachmentCalls = new AtomicInteger();
    private boolean declaresContentLength = true;
    private RuntimeException attachmentRefusal;
    private RuntimeException accessRefusal;

    /** What every listing raises from now on, or {@code null} while they answer. */
    private RuntimeException listingRefusal;
    private RuntimeException readRefusal;
    private RuntimeException refusalArmedByAWrite;

    private InMemoryConnector(Builder builder) {
        ConnectorCapabilities declared = builder.capabilities;
        // One place says what markup this system keeps a comment in: the
        // declaration. A fake whose comments carried one format while its
        // capabilities declared another would have the core write into it in
        // a format it does not hold, and a test of the translation would be
        // reading the fake's inconsistency rather than the core's behaviour.
        this.capabilities = builder.commentTextFormat == null
                ? declared
                : new ConnectorCapabilities(
                        declared.partialUpdate(), declared.supportsIdCursorPagination(),
                        declared.supportsRevisions(), declared.supportsDeletion(),
                        builder.commentTextFormat);
        this.pageSize = builder.pageSize;
    }

    /** How many of the next creations this system refuses, by name (CONN-26). */
    private final java.util.concurrent.atomic.AtomicInteger creationsToRefuse =
            new java.util.concurrent.atomic.AtomicInteger();

    /**
     * Refuses the next {@code count} creations with the named refusal a real
     * system's connector raises for a creation it did not take (CONN-26) —
     * nothing is written for them.
     */
    public InMemoryConnector refuseNextCreations(int count) {
        creationsToRefuse.set(count);
        return this;
    }

    /** Whether the next creation lands and then loses its answer. */
    private volatile boolean nextCreationLosesItsAnswer;

    /**
     * The next creation is written and then answered without an identifier —
     * the outcome only IL-8.2 describes: the record is there, and the failure
     * is not the named refusal, because the system did take the request
     * (CONN-26.3).
     */
    public InMemoryConnector answerNextCreationWithoutAnId() {
        this.nextCreationLosesItsAnswer = true;
        return this;
    }

    /**
     * Stops having {@code id} at all — {@code get} answers empty, as a system
     * does for a record it never held or no longer holds.
     */
    public InMemoryConnector forget(String id) {
        entities.remove(id);
        return this;
    }

    /** Takes every creation again, as a system does once the cause is fixed. */
    public InMemoryConnector acceptCreations() {
        creationsToRefuse.set(0);
        return this;
    }

    public static Builder builder() {
        return new Builder();
    }

    // ---------------------------------------------------------------- setup

    /** Puts an entity in the store as if the external system already had it. */
    public InMemoryConnector seed(String id, Instant updatedAt, JsonNode nativePayload) {
        entities.put(id, new ExternalEntity(id, updatedAt, false, nativePayload));
        return this;
    }

    /**
     * Makes {@code checkAccess} fail from now on, as a system that is down or
     * has stopped accepting this connector's credentials would (CONN-22).
     *
     * @param refusal what to raise — a {@link TransientConnectorException} for
     *                a system that is merely unreachable, a plain
     *                {@link ConnectorException} for a rejected credential
     */
    public InMemoryConnector refuseAccess(RuntimeException refusal) {
        this.accessRefusal = refusal;
        return this;
    }

    /**
     * Makes every listing fail from now on, as a system that has stopped
     * accepting this connector's credentials mid-enumeration would.
     *
     * <p>Separate from {@link #refuseAccess}, because a caller that enumerates
     * does not call {@code checkAccess} first: access is proved once, by
     * activation (CONN-22, FA-9), and a right may be taken away at any point
     * after it. That is the case CONN-21 is about and the one a coverage
     * enumeration must not read as an exhausted listing (COV-12.2).
     *
     * @param refusal what to raise — a {@link TransientConnectorException} for
     *                a system that is merely unreachable, a
     *                {@link CredentialRefusedException} for a rejected
     *                credential
     */
    public InMemoryConnector refuseListings(RuntimeException refusal) {
        this.listingRefusal = refusal;
        return this;
    }

    /** How many times {@code checkAccess} has been called. */
    public int accessChecks() {
        return accessChecks.get();
    }

    /** Every patch {@code update} has been handed, in order. */
    public List<EntityPatch> patchesReceived() {
        return List.copyOf(patchesReceived);
    }

    // ------------------------------------------------------------- contract

    @Override
    public ConnectorCapabilities capabilities() {
        return capabilities;
    }

    @Override
    public void checkAccess() {
        // Counted rather than silently passing: this fake has no wire for the
        // caller to watch, so the count is the only way a test can tell an
        // activation that asked from one that did not (FA-9.5).
        accessChecks.incrementAndGet();
        if (accessRefusal != null) {
            throw accessRefusal;
        }
    }

    @Override
    public Page<ExternalEntity> listChanged(ScopeDescriptor scope, Instant since, Optional<PageCursor> cursor) {
        if (listingRefusal != null) {
            throw listingRefusal;
        }
        List<ExternalEntity> changed = entities.values().stream()
                .filter(covered(scope))
                .filter(entity -> !entity.updatedAt().isBefore(since))
                .sorted((left, right) -> {
                    int byTime = left.updatedAt().compareTo(right.updatedAt());
                    return byTime != 0 ? byTime : left.id().compareTo(right.id());
                })
                .toList();
        return page(changed, cursor);
    }

    @Override
    public Page<String> listIds(ScopeDescriptor scope, Optional<PageCursor> cursor) {
        if (listingRefusal != null) {
            throw listingRefusal;
        }
        // A record this system considers deleted is not in a listing — which is
        // what makes reconciliation able to find one at all (D22). It is still
        // served by identifier, because a system that keeps tombstones answers
        // `get` with the entity and its flag set.
        return page(entities.values().stream()
                .filter(covered(scope))
                .filter(entity -> !entity.deleted())
                .map(ExternalEntity::id)
                .filter(id -> !hiddenFromListings.contains(id))
                .toList(), cursor);
    }

    /**
     * Makes reads of one record refuse while the rest of the system answers
     * normally — the shape TFS-21 measured: a work item whose team project was
     * deleted refuses a read under the same status as "no such work item", and
     * the record is still enumerated and still hydrated in a batch.
     */
    public InMemoryConnector refuseReadOf(String id, RuntimeException refusal) {
        refusedReads.put(id, refusal);
        return this;
    }

    /**
     * Makes every read refuse from the moment a write is first attempted.
     *
     * <p>For the third outcome of a <em>confirming</em> read (DEL-8.5): the
     * read that follows a refused write is the one under test, and a fixture
     * that refused reads from the start would fail the tick long before the
     * write — on the ordinary counterpart read — and never reach it. A refusal
     * concludes nothing about a deletion, and read as an absence it would report
     * a whole selection as vanished behind one revoked right (CONN-21, TFS-21).
     */
    public InMemoryConnector refuseReadsOnceAWriteIsAttempted(RuntimeException refusal) {
        this.refusalArmedByAWrite = refusal;
        return this;
    }

    /**
     * Makes a write to {@code id} answer "there is no such target" while the
     * system goes on serving the record by that id.
     *
     * <p>The case that separates the signal from the verdict (DEL-8.3): a
     * refusal means "there is no target", never "the target was deleted", and
     * only the confirming read can tell which — a replica behind, a right
     * scoped to writes, a record restored between two calls.
     */
    public InMemoryConnector refuseWriteAsIfTargetWereMissing(String id) {
        refusedAsMissing.add(id);
        return this;
    }

    /**
     * Stops this system naming {@code id} in a listing while it still serves the
     * record by that id.
     *
     * <p>Not a behaviour any external system has on purpose; it is what a
     * <em>race</em> looks like from the reading side, which is otherwise
     * impossible to stage against a fixture that answers every listing from one
     * page. A reconciliation pass runs for as long as it takes to read a side,
     * and the flow creates records on both sides throughout (F17), so a page
     * read early does not contain a record created after it — and the pair for
     * that record exists by the time the diff runs.
     */
    public InMemoryConnector hideFromListings(String id) {
        hiddenFromListings.add(id);
        return this;
    }

    /**
     * How many times {@code id} was read by address, refused reads included —
     * for a test whose claim is that a record was <em>not</em> read a second
     * time (CD-23.7), or not read at all (CD-23.6).
     */
    public int readsOf(String id) {
        return addressedReads.getOrDefault(id, 0);
    }

    /** Stops refusing reads of {@code id}: the refusal passed, as a transient one does. */
    public InMemoryConnector serveReadOf(String id) {
        refusedReads.remove(id);
        return this;
    }

    @Override
    public Optional<ExternalEntity> get(String id) {
        addressedReads.merge(id, 1, Integer::sum);
        if (readRefusal != null) {
            throw readRefusal;
        }
        RuntimeException perRecord = refusedReads.get(id);
        if (perRecord != null) {
            throw perRecord;
        }
        ExternalEntity entity = entities.get(id);
        if (entity != null && vanishingAfterARead.remove(id)) {
            // Served this once, and gone by the time anything acts on it.
            entities.remove(id);
        }
        return Optional.ofNullable(entity);
    }

    /**
     * Serves {@code id} once more and then stops having it — the race the
     * deletion signal exists for (DEL-8).
     *
     * <p>A tick reads the counterpart, finds the record, computes a patch for
     * it, and by the time the write goes out the record is gone. Nothing in the
     * contract can prevent that gap; what the platform does with it is reconcile
     * that one pair, in the same tick, and reach its verdict from the answer
     * rather than from the refusal.
     */
    public InMemoryConnector vanishAfterTheNextRead(String id) {
        vanishingAfterARead.add(id);
        return this;
    }

    @Override
    public String create(EntityDraft draft) {
        if (creationsToRefuse.getAndUpdate(left -> left > 0 ? left - 1 : 0) > 0) {
            // The named refusal of CONN-26, because a fake that answered a plain
            // ConnectorException here would let every core test of a refused
            // creation (IL-8.5, IL-21) pass against a connector that does not
            // classify at all.
            throw new CreateRefusedException("the in-memory system did not accept this creation");
        }
        String id = "NEW-" + createdIds.incrementAndGet();
        ObjectNode payload = MAPPER.createObjectNode();
        draft.values().forEach(value -> payload.set(value.nativeField(), value.nativeValue()));
        entities.put(id, new ExternalEntity(id, Instant.now(), false, payload));
        if (nextCreationLosesItsAnswer) {
            nextCreationLosesItsAnswer = false;
            throw new ConnectorException("the in-memory system took the creation and answered without an id");
        }
        return id;
    }

    @Override
    public void update(String id, EntityPatch patch) {
        // The named refusal of CONN-23, because a fake that answered a plain
        // ConnectorException here would let every core test of the deletion
        // signal (DEL-8) pass against a connector that does not classify at all.
        if (refusalArmedByAWrite != null) {
            readRefusal = refusalArmedByAWrite;
            refusalArmedByAWrite = null;
        }
        ExternalEntity existing = entities.get(id);
        if (existing == null || existing.deleted() || refusedAsMissing.contains(id)) {
            // A record this system considers deleted has no more of a write
            // target than one that never existed, and it answers alike — which
            // is exactly what CONN-23 says a connector may not try to tell
            // apart.
            throw new TargetMissingException(id, "No entity " + id + " to update");
        }
        patchesReceived.add(patch);

        // Field by field, never a wholesale replacement: fields the patch does
        // not mention keep whatever the external system had (D99).
        ObjectNode payload = existing.nativePayload().deepCopy();
        for (CanonFieldChange change : patch.changes()) {
            switch (change) {
                case CanonFieldChange.ResolvedValue value ->
                        payload.set(value.nativeField(), value.nativeValue());
                case CanonFieldChange.LinkSetChange links -> applyLinkSet(payload, links);
            }
        }
        entities.put(id, new ExternalEntity(id, Instant.now(), existing.deleted(), payload));
    }

    @Override
    public void delete(String id) {
        ExternalEntity existing = entities.get(id);
        if (existing == null) {
            return; // already gone; a retried tick must not fail here (D4)
        }
        entities.put(id, new ExternalEntity(id, Instant.now(), true, existing.nativePayload()));
    }

    /**
     * Addressed by the attachment's own id and by no entity (CONN-24): the
     * store is flat here because it is flat in both real systems — a
     * sferaTasks {@code storageId} and a TFS attachment GUID each name a blob,
     * not a blob on a record.
     */
    @Override
    public AttachmentContent downloadAttachment(String attachmentId) {
        attachmentCalls.incrementAndGet();
        StoredAttachment stored = attachments.get(attachmentId);
        if (stored == null) {
            // Not an empty answer: "there is no such content" is a refusal the
            // platform tells apart from "this record has no attachments"
            // (LINK-30.2, LINK-30.5), and a fake that answered emptily would
            // let a core test of that distinction pass against nothing.
            throw new TargetMissingException(attachmentId, "No attachment " + attachmentId);
        }
        if (refusedDownloads.contains(attachmentId)) {
            throw new TargetMissingException(attachmentId, "No attachment " + attachmentId);
        }
        return new AttachmentContent(
                declaresContentLength ? stored.content().length : -1,
                new ByteArrayInputStream(stored.content()));
    }

    /**
     * Uploads and attaches, in that order and as one call — the two-step shape
     * both real systems have, with the measured properties that matter to the
     * core kept: a <b>fresh id on every upload</b> (sferaTasks issues a new
     * random {@code storageId} for the same bytes, which is why identity is the
     * content hash and not the id, D17), attaching <b>appends</b> rather than
     * replaces, and attaching <b>moves the record's change time</b>, which is
     * what makes an added attachment visible to a poll at all.
     */
    @Override
    public AttachmentRef uploadAttachment(String entityId, AttachmentUpload upload) {
        attachmentCalls.incrementAndGet();
        require(entityId);
        if (attachmentRefusal != null) {
            throw attachmentRefusal;
        }
        byte[] content = readAll(upload.open());
        String id = "ATT-" + attachmentIds.incrementAndGet();
        AttachmentRef ref = new AttachmentRef(id, upload.fileName(), upload.contentType(), content.length, null);
        attachments.put(id, new StoredAttachment(ref, content));
        attach(entityId, ref);
        return ref;
    }

    /**
     * Puts the reference into the entity's own payload, under the native field
     * a {@code kind: attachmentRef} mapping reads — which is how the core
     * learns of an attachment at all now that listing them left the surface
     * (LINK-27).
     */
    private void attach(String entityId, AttachmentRef ref) {
        ExternalEntity existing = entities.get(entityId);
        ObjectNode payload = existing.nativePayload().deepCopy();
        ArrayNode refs = payload.withArray(ATTACHMENTS_FIELD);
        for (JsonNode present : refs) {
            if (ref.id().equals(present.path("id").asText())) {
                return; // attaching the same id twice is idempotent
            }
        }
        ObjectNode element = refs.addObject();
        element.put("id", ref.id());
        element.put("name", ref.fileName());
        element.put("contentType", ref.contentType());
        element.put("size", ref.sizeBytes());
        entities.put(entityId, new ExternalEntity(entityId, Instant.now(), existing.deleted(), payload));
    }

    /**
     * Read out of the payload the caller already has, with no call of any kind
     * (CONN-25.1, CONN-25.2).
     *
     * <p>Two measured shapes in one fake: a payload carrying
     * {@link #COMMENT_COUNT_FIELD} answers {@code NONE}/{@code PRESENT} off it
     * — TFS' {@code System.CommentCount} — and one that does not answers
     * {@code UNKNOWN}, which is sferaTasks' paged projection. A fake that
     * always knew would let a core test of «UNKNOWN is looked at, NONE is not»
     * pass against nothing.
     */
    @Override
    public CommentPresence commentPresence(ExternalEntity entity) {
        JsonNode count = entity.nativePayload().get(COMMENT_COUNT_FIELD);
        if (count == null || !count.isNumber()) {
            return CommentPresence.UNKNOWN;
        }
        return count.asInt() == 0 ? CommentPresence.NONE : CommentPresence.PRESENT;
    }

    @Override
    public List<ExternalComment> listComments(String entityId) {
        commentCalls.incrementAndGet();
        commentReads.incrementAndGet();
        if (commentReadRefusal != null) {
            throw commentReadRefusal;
        }
        if (!entities.containsKey(entityId)) {
            // CONN-23, and a signal rather than a verdict: the comment job puts
            // the pair-side aside until a poll delivers the record again.
            throw new TargetMissingException(entityId, "No entity " + entityId);
        }
        return List.copyOf(comments.getOrDefault(entityId, List.of()));
    }

    /**
     * Appends, with a <b>fresh identifier every time</b> and no identity of its
     * own for the text — both measured, in both systems: the same text posted
     * twice is two comments, and the author and time in the request are
     * ignored in favour of the integration account and «now» (CMT-1.2, CMT-5).
     *
     * <p>Adding one <b>moves the record's change time</b> and its count, which
     * is what makes a new comment visible to a poll at all (CMT-7).
     */
    @Override
    public ExternalComment addComment(String entityId, CommentDraft draft) {
        commentCalls.incrementAndGet();
        if (commentWriteRefusal != null) {
            throw commentWriteRefusal;
        }
        ExternalEntity existing = entities.get(entityId);
        if (existing == null || existing.deleted()) {
            throw new TargetMissingException(entityId, "No entity " + entityId);
        }
        ExternalComment written = new ExternalComment(
                "CMT-" + commentIds.incrementAndGet(),
                draft.text(),
                capabilities.commentTextFormat(),
                "integration-account",
                Instant.now());
        List<ExternalComment> onRecord = new ArrayList<>(comments.getOrDefault(entityId, List.of()));
        onRecord.add(written);
        comments.put(entityId, onRecord);
        ObjectNode payload = existing.nativePayload().deepCopy();
        if (payload.has(COMMENT_COUNT_FIELD)) {
            payload.put(COMMENT_COUNT_FIELD, onRecord.size());
        }
        entities.put(entityId, new ExternalEntity(entityId, Instant.now(), false, payload));
        if (nextCommentWriteLosesItsAnswer != null) {
            // Written, and the caller never finds out — the one window the
            // reservation exists for (CMT-9.1).
            RuntimeException lost = nextCommentWriteLosesItsAnswer;
            nextCommentWriteLosesItsAnswer = null;
            throw lost;
        }
        return written;
    }

    /** Puts a comment on a record as a person would, outside the platform. */
    public InMemoryConnector withComment(String entityId, String text, String authorLabel) {
        return withComment(entityId, text, authorLabel, Instant.now());
    }

    /** The same, written at a moment the test names — for what renders a time (CMT-5). */
    public InMemoryConnector withComment(String entityId, String text, String authorLabel, Instant createdAt) {
        ExternalEntity existing = entities.get(entityId);
        ExternalComment written = new ExternalComment(
                "CMT-" + commentIds.incrementAndGet(), text, capabilities.commentTextFormat(),
                authorLabel, createdAt);
        List<ExternalComment> onRecord = new ArrayList<>(comments.getOrDefault(entityId, List.of()));
        onRecord.add(written);
        comments.put(entityId, onRecord);
        if (existing != null) {
            ObjectNode payload = existing.nativePayload().deepCopy();
            if (payload.has(COMMENT_COUNT_FIELD)) {
                payload.put(COMMENT_COUNT_FIELD, onRecord.size());
            }
            entities.put(entityId, new ExternalEntity(entityId, Instant.now(), existing.deleted(), payload));
        }
        return this;
    }

    /** Removes one comment, as a person would — the count goes down with it. */
    public InMemoryConnector removeComment(String entityId, String commentId) {
        List<ExternalComment> kept = new ArrayList<>();
        for (ExternalComment present : comments.getOrDefault(entityId, List.of())) {
            if (!present.id().equals(commentId)) {
                kept.add(present);
            }
        }
        comments.put(entityId, kept);
        ExternalEntity existing = entities.get(entityId);
        if (existing != null && existing.nativePayload().has(COMMENT_COUNT_FIELD)) {
            ObjectNode payload = existing.nativePayload().deepCopy();
            payload.put(COMMENT_COUNT_FIELD, kept.size());
            entities.put(entityId, new ExternalEntity(
                    entityId, existing.updatedAt(), existing.deleted(), payload));
        }
        return this;
    }

    /** What this system holds on one record, for a test to compare against. */
    public List<ExternalComment> commentsOn(String entityId) {
        return List.copyOf(comments.getOrDefault(entityId, List.of()));
    }

    /** How many times the two calling comment methods have been called. */
    public int commentCalls() {
        return commentCalls.get();
    }

    /** How many times this system was asked what comments a record has — reads, never writes. */
    public int commentReads() {
        return commentReads.get();
    }

    /** Refuses every {@code listComments} with this, permanently. */
    public InMemoryConnector refuseCommentReads(RuntimeException refusal) {
        this.commentReadRefusal = refusal;
        return this;
    }

    /** Refuses every {@code addComment} with this, permanently. */
    public InMemoryConnector refuseCommentWrites(RuntimeException refusal) {
        this.commentWriteRefusal = refusal;
        return this;
    }

    /**
     * Writes the next comment and then fails, as a response that never arrives
     * does (CMT-9.1).
     *
     * <p>The one window that makes the reservation necessary: the system has
     * the comment and the platform does not know its identifier, so writing
     * again would be a duplicate nothing could later tell from a person's.
     */
    public InMemoryConnector loseTheAnswerToTheNextCommentWrite(RuntimeException failure) {
        this.nextCommentWriteLosesItsAnswer = failure;
        return this;
    }

    /** Attaches content this system already holds, as a person would. */
    public InMemoryConnector withAttachment(String entityId, String fileName, byte[] content) {
        String id = "ATT-" + attachmentIds.incrementAndGet();
        AttachmentRef ref = new AttachmentRef(
                id, fileName, "application/octet-stream", content.length, null);
        attachments.put(id, new StoredAttachment(ref, content));
        attach(entityId, ref);
        return this;
    }

    /** Detaches, as a person would — and, like sferaTasks, without moving the change time. */
    public InMemoryConnector detach(String entityId, String attachmentId) {
        ExternalEntity existing = entities.get(entityId);
        ObjectNode payload = existing.nativePayload().deepCopy();
        ArrayNode kept = payload.arrayNode();
        for (JsonNode present : payload.withArray(ATTACHMENTS_FIELD)) {
            if (!attachmentId.equals(present.path("id").asText())) {
                kept.add(present);
            }
        }
        payload.set(ATTACHMENTS_FIELD, kept);
        entities.put(entityId, new ExternalEntity(
                entityId, existing.updatedAt(), existing.deleted(), payload));
        return this;
    }

    /** The bytes this system holds under one attachment id, for a test to compare against. */
    public Optional<byte[]> attachmentContent(String attachmentId) {
        return Optional.ofNullable(attachments.get(attachmentId)).map(StoredAttachment::content);
    }

    /** How many times the two attachment methods have been called. */
    public int attachmentCalls() {
        return attachmentCalls.get();
    }

    /** Every attachment id this system holds, oldest first. */
    public List<String> attachmentIds() {
        return List.copyOf(attachments.keySet());
    }

    /** Refuses every upload with this, permanently — a system whose account may not attach. */
    public InMemoryConnector refuseAttachmentWrites(RuntimeException refusal) {
        this.attachmentRefusal = refusal;
        return this;
    }

    /** Serves the reference and refuses its content: sferaTasks' dangling storageId. */
    public InMemoryConnector danglingAttachment(String attachmentId) {
        refusedDownloads.add(attachmentId);
        return this;
    }

    /** Whether a download declares its length, as a transport with Content-Length does. */
    public InMemoryConnector declaringNoContentLength() {
        this.declaresContentLength = false;
        return this;
    }

    // -------------------------------------------------------------- helpers

    /**
     * What this fake understands a selection to mean, and what it refuses.
     *
     * <p>A scope-honouring fake rather than a scope-ignoring one, because a
     * connector that quietly listed everything is exactly how a flow comes to
     * synchronize records it never selected — and core code driving this fixture
     * would see nothing wrong. Empty is the whole store; {@code {"match":
     * {field: value}}} narrows it by native field value; anything else raises
     * rather than widening the pass (D98).
     */
    private static Predicate<ExternalEntity> covered(ScopeDescriptor scope) {
        JsonNode declared = scope.asJson();
        if (declared.isEmpty()) {
            return entity -> true;
        }
        List<String> unknown = new ArrayList<>();
        declared.fieldNames().forEachRemaining(name -> {
            if (!"match".equals(name)) {
                unknown.add(name);
            }
        });
        if (!unknown.isEmpty()) {
            throw new ConnectorException(
                    "this fake serves no scope setting " + unknown + "; listing everything instead "
                            + "would sync entities the flow never selected (D98)");
        }
        JsonNode required = declared.get("match");
        if (!required.isObject()) {
            // Refused for the same reason an unknown key is: `properties()` on
            // anything but an object is empty, so a malformed `match` would
            // match every entity — the widening this fake exists to refuse,
            // arrived at through the one key it does understand (D98).
            throw new ConnectorException(
                    "this fake's `match` setting is an object of field/value pairs, was: "
                            + required.getNodeType());
        }
        return entity -> {
            for (Map.Entry<String, JsonNode> field : required.properties()) {
                if (!sameValue(field.getValue(), entity.nativePayload().get(field.getKey()))) {
                    return false;
                }
            }
            return true;
        };
    }

    /**
     * Whether a selection's value and a stored one are the same value.
     *
     * <p>Not {@code JsonNode.equals}, which is type-strict across numeric
     * nodes: {@code IntNode(7)} — what a scope parsed from configuration JSON
     * holds — is unequal to the {@code LongNode(7)} a seeded entity holds, and
     * a selection on a number would quietly match nothing while the pass
     * reported the side drained.
     */
    private static boolean sameValue(JsonNode required, JsonNode stored) {
        if (stored == null) {
            return required.isNull();
        }
        if (required.isNumber() && stored.isNumber()) {
            return required.decimalValue().compareTo(stored.decimalValue()) == 0;
        }
        return required.equals(stored);
    }

    private void applyLinkSet(ObjectNode payload, CanonFieldChange.LinkSetChange links) {
        ArrayNode current = payload.get(links.nativeField()) instanceof ArrayNode array
                ? array.deepCopy()
                : MAPPER.createArrayNode();

        List<JsonNode> retained = new ArrayList<>();
        current.forEach(element -> {
            if (!links.removed().contains(element)) {
                retained.add(element);
            }
        });
        links.added().forEach(added -> {
            if (!retained.contains(added)) {
                retained.add(added);
            }
        });

        ArrayNode result = MAPPER.createArrayNode();
        retained.forEach(result::add);
        payload.set(links.nativeField(), result);
    }

    private ExternalEntity require(String id) {
        ExternalEntity existing = entities.get(id);
        if (existing == null) {
            throw new ConnectorException("No entity " + id);
        }
        return existing;
    }

    /**
     * Offset paging. Real connectors rarely page by offset, but the core's side
     * of the contract is the same either way: it hands back whatever cursor it
     * was given, never having parsed it.
     */
    private <T> Page<T> page(List<T> all, Optional<PageCursor> cursor) {
        int from = cursor.map(value -> Integer.parseInt(value.value())).orElse(0);
        int to = Math.min(from + pageSize, all.size());
        List<T> items = all.subList(Math.min(from, all.size()), to);
        return to < all.size() ? Page.of(items, new PageCursor(String.valueOf(to))) : Page.last(items);
    }

    private static byte[] readAll(InputStream stream) {
        try {
            return stream.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private record StoredAttachment(AttachmentRef ref, byte[] content) {
    }

    public static final class Builder {

        private ConnectorCapabilities capabilities = ConnectorCapabilities.builder()
                .partialUpdate(PartialUpdateSupport.supported())
                .supportsIdCursorPagination(true)
                .build();
        private int pageSize = 100;
        /** {@code null} leaves whatever {@link #capabilities} declares. */
        private CommentTextFormat commentTextFormat;

        private Builder() {
        }

        public Builder capabilities(ConnectorCapabilities capabilities) {
            this.capabilities = capabilities;
            return this;
        }

        public Builder pageSize(int pageSize) {
            this.pageSize = pageSize;
            return this;
        }

        /** The markup this system stores comment text in (CMT-6). */
        public Builder commentTextFormat(CommentTextFormat commentTextFormat) {
            this.commentTextFormat = commentTextFormat;
            return this;
        }

        public InMemoryConnector build() {
            return new InMemoryConnector(this);
        }
    }

    /** Convenience for tests that only need "some entities exist". */
    public InMemoryConnector seedAll(Collection<ExternalEntity> seeded) {
        seeded.forEach(entity -> entities.put(entity.id(), entity));
        return this;
    }
}
