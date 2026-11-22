package org.tasksyncronizer.core.connector;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * The one contract every integration implements (D8).
 *
 * <p>This surface is the whole seam between the platform and an external
 * system. Adding an integration is a new implementation of it plus flow
 * configuration — never a change to the sync engine (F2) — which only holds as
 * long as the surface stays closed: the core drives every connector through
 * these methods and branches on none of them.
 *
 * <p><b>What a connector does not do.</b> It does not canonize (the core's
 * mapping layer does, D100), does not resolve enums or users (D104), does not
 * compute diffs (D99), does not decide what a scope means to the core (D98),
 * and does not hand the core a credential (D90, N10). It translates between
 * one external API and the shapes in this package, and that is all.
 *
 * <p><b>Threading.</b> Implementations must be safe for concurrent use: one
 * connector instance serves every flow bound to that external system, and a
 * node runs several flow jobs at once.
 *
 * <p><b>Failures</b> are {@link ConnectorException}, with
 * {@link TransientConnectorException} for anything a retry could fix (D35).
 */
public interface Connector {

    /**
     * What this connector can do (D8) — read by the core before it decides how
     * to drive writes and pagination.
     *
     * <p>Expected to be cheap and constant; the core may call it per operation.
     */
    ConnectorCapabilities capabilities();

    /**
     * Asks the external system whether this connector can reach it <b>and</b> is
     * accepted by it (CONN-22).
     *
     * <p>Returns normally only when the system answered and took the
     * credentials this connector works with. What is proved is <em>access</em>,
     * not reachability: a request that never passes authentication would still
     * satisfy "the system answered" and would leave uncaught the one wrong
     * answer this surface admits that reaches the platform as a coherent
     * "there is no data" (CONN-21) — a deployment whose credential was rejected
     * or never arrived would look healthy.
     *
     * <p><b>No default implementation, deliberately.</b> A method that may be
     * left unimplemented will be, and the caller would then hold a check whose
     * success means nothing.
     *
     * <p>Takes neither a selection nor a scope. Access belongs to the external
     * system and to the credentials, not to a flow's label (D78); a scope is
     * opaque to the core and written in the system's own query language (D98),
     * so it cannot be checked before the first enumeration, and a method
     * accepting one would promise a check it does not perform.
     *
     * <p>The one caller is {@code FlowActivation}, once per side, before it
     * writes anything (FA-9). There is no periodic probe.
     *
     * @throws TransientConnectorException if the system is unreachable or
     *                                     answers something a retry could mend
     * @throws ConnectorException          if it refused the credentials — which
     *                                     retrying never mends, and which an
     *                                     operator has to be told about
     */
    void checkAccess();

    /**
     * One page of entities changed at or after {@code since} within
     * {@code scope} (D8, D98, D119).
     *
     * <p>Ordering is the connector's guarantee, not the core's hope: pages must
     * run in ascending {@code updated_at}, and a connector declaring
     * {@link ConnectorCapabilities#supportsIdCursorPagination()} additionally
     * guarantees a deterministic {@code id} tiebreak — without which a record
     * sharing an {@code updated_at} across a page boundary can be skipped
     * (D119). A duplicate is harmless (D4 idempotency); a skip is not.
     *
     * <p><b>Opacity runs both ways.</b> The core passes {@code scope} through
     * without reading inside it, and a connector passes the {@code selection}
     * it is handed — as {@link EntityDraft#selection()} — no further: that
     * label belongs to the flow ({@code flow-selection}), and is not a type,
     * table or category this system recognizes. A connector SHALL NOT send it to its external
     * system as a native type, require it to resolve against one, or derive a
     * native default from it for a field the flow's mapping was responsible for
     * supplying. It MAY use it to tell one selection from another — as a key
     * into the connector's own configuration, or in a message — since it is
     * stable per flow and selection.
     *
     * @param scope  opaque flow configuration, to validate and apply as a
     *               filter; the core does not read inside it (D98)
     * @param since  watermark, inclusive; entities modified before it may be
     *               omitted
     * @param cursor where to resume, or empty for the first page
     */
    Page<ExternalEntity> listChanged(ScopeDescriptor scope, Instant since, Optional<PageCursor> cursor);

    /**
     * One page of every entity id in {@code scope}, changed or not (D8, D98).
     *
     * <p>This is what reconciliation and initial load enumerate; it carries ids
     * only, because fetching full payloads for an entire scope is exactly the
     * cost those callers are avoiding.
     */
    Page<String> listIds(ScopeDescriptor scope, Optional<PageCursor> cursor);

    /**
     * One entity by external id, or empty if it no longer exists.
     *
     * <p>Empty means gone, not broken: a deleted entity that the external API
     * answers 404 for is a normal outcome the deletion flow acts on, not a
     * failure to retry.
     */
    Optional<ExternalEntity> get(String id);

    /**
     * Creates an entity from a complete resolved draft (D99).
     *
     * @return the new entity's external id, which the core binds into the
     * entity pair — so a connector that cannot return it cannot complete a
     * creation
     */
    String create(EntityDraft draft);

    /**
     * Applies a patch of changed fields to an existing entity (D99).
     *
     * <p><b>A full-entity overwrite is forbidden here</b> — PATCH, partial PUT,
     * or several targeted calls, but never a write that replaces the whole
     * external entity, which would discard every external field outside this
     * flow's mapping on every sync cycle.
     *
     * <p>A connector declaring {@code supportsPartialUpdate: false} does its
     * own read-modify-write, guarded by the external system's
     * optimistic-concurrency primitive where one exists, and reports a detected
     * conflict as {@link ConcurrentModificationIncident} (D108).
     */
    void update(String id, EntityPatch patch);

    /**
     * Deletes (or archives — the external system's own notion) an entity.
     *
     * <p>Idempotent: deleting an already-deleted entity succeeds quietly, since
     * a retried tick will do exactly that (D4).
     */
    void delete(String id);

    /**
     * Streams one attachment's content, addressed by the identifier the upload
     * returned and by nothing else (CONN-24); the caller closes it.
     *
     * <p>The entity it hangs off is deliberately not a parameter: sferaTasks
     * addresses a blob by its {@code storageId} and TFS by the attachment's
     * GUID, so neither needs the record, and a connector whose system wants
     * something more — TFS wants the file name for a query parameter — fetches
     * that itself rather than putting it on this surface (CONN-24.4).
     *
     * <p>No default that raises. The two revision methods have one because a
     * declared capability gates them (D83); attachments have no such flag and
     * may not be given one while no connector would read it, so a system that
     * carries no bytes says so by refusing from both methods — never by
     * answering emptily, which the platform would read as "there are no
     * attachments" (CONN-24.3).
     */
    AttachmentContent downloadAttachment(String attachmentId);

    /**
     * Pushes an attachment onto an entity, returning it as the system now holds
     * it — {@link AttachmentRef#id()} being what {@link #downloadAttachment}
     * takes.
     */
    AttachmentRef uploadAttachment(String entityId, AttachmentUpload upload);

    /**
     * Whether a record the caller has <b>already read</b> has comments (CMT-6,
     * CMT-7) — answered out of that payload, with no external call of any kind.
     *
     * <p>The one pure method on this surface, and the purity is the point: the
     * poll tick asks it of every record it delivered, so a call here would be a
     * request per record per cycle to find out whether a request is worth
     * making. A connector that cannot tell from the payload answers
     * {@link CommentPresence#UNKNOWN} — never {@link CommentPresence#NONE},
     * which is the one answer that stops the comment job looking.
     *
     * <p>Equality with the previous count is <b>not</b> a reason to answer
     * {@code NONE}: a counter counts live comments — TFS' goes <em>down</em> on
     * a deletion, measured — so one added while another is removed leaves it
     * where it was, and a new comment would vanish without a trace. What this
     * answers is «are there any», never «did they change».
     */
    CommentPresence commentPresence(ExternalEntity entity);

    /**
     * Every comment on one record, oldest first (CMT-6).
     *
     * <p>One call from the core's side; a connector whose API pages walks the
     * pages itself, because the core has no cursor to hold between them — the
     * unit of work is a pair-side within one tick, and the text is never stored
     * between ticks (CMT-8).
     *
     * <p><b>No default that raises</b>, for the reason attachments have none: a
     * capability flag would have no reader while both connectors here carry
     * comments, and a method that may be left unimplemented will be. A system
     * with no comments says so by refusing from this method and from
     * {@link #addComment} — which costs one incident per pair (CMT-10) — and
     * never by answering an empty list, which the platform would read as «this
     * record has none» and act on.
     *
     * @throws TargetMissingException if the record itself is not there
     *                                (CONN-23) — a signal that the pair wants
     *                                reconciling, never a verdict that it was
     *                                deleted
     */
    List<ExternalComment> listComments(String entityId);

    /**
     * Writes one comment onto a record and returns it as the system now holds
     * it — {@link ExternalComment#id()} being what the carrier records (CMT-9).
     *
     * <p><b>Not repeated blindly, inside the call or anywhere else.</b> Neither
     * system gives a comment an identity of its own, so a retry after a
     * response timeout is a second comment nothing can tell from the first.
     * A connector routes this through {@link ExternalApiGuard#callOnce} — the
     * throttle and the breaker without the retry — and lets a failure that came
     * after the request went out travel as it is. The platform's answer to «the
     * response never came» is the reservation and the text check on the next
     * tick (CMT-9), never another request.
     *
     * <p>The draft carries no author and no time because neither system takes
     * one; whatever the platform says about authorship it says inside the text,
     * and only where the flow declared it (CMT-5).
     *
     * @throws TargetMissingException if the record is not there (CONN-23)
     */
    ExternalComment addComment(String entityId, CommentDraft draft);

    /**
     * The entity's revision history, oldest first (D83).
     *
     * <p>Implemented only by a connector declaring
     * {@link ConnectorCapabilities#supportsRevisions()}; the core calls it
     * nowhere else. This and {@link #getAtRevision} are the surface's only
     * conditional methods — everything above is required of every connector,
     * and a system that cannot serve one of those says so through
     * {@code capabilities()}, never by leaving a method unimplemented.
     *
     * <p>Order is the contract, identifiers are not: the returned sequence is
     * chronological, and {@link RevisionRef#revision()} is opaque to the core.
     *
     * @param sinceRevision when present, return only revisions <em>after</em>
     *                      this one. A hint, not a guarantee: a system that
     *                      cannot filter server-side returns the full history
     *                      and the core narrows it. What is <b>not</b>
     *                      permitted is answering as if no anchor had been
     *                      given when the anchor is unknown — a revision this
     *                      system does not hold is a
     *                      {@link ConnectorException}, because full history and
     *                      an empty list both read at the core as legitimate
     *                      answers and would silently reapply or skip history
     * @throws UnsupportedOperationException if this connector declares no
     *                                       revision support
     */
    default List<RevisionRef> listRevisions(String id, Optional<String> sinceRevision) {
        throw new UnsupportedOperationException(
                "listRevisions is implemented only by a connector declaring supportsRevisions (D83)");
    }

    /**
     * The entity's full state as of one revision (D83), in the same native
     * shape {@link #get} returns — not a diff against another revision, and not
     * canonized.
     *
     * <p>The payload carries that revision's own metadata (its author, its
     * change date) as ordinary native fields, so an analyst maps them like any
     * other field and the connector resolves nothing (D85, D104).
     *
     * @param revision a {@link RevisionRef#revision()} this connector returned
     * @throws ConnectorException            if the external system no longer
     *                                       holds that revision — the nearest
     *                                       surviving revision or the current
     *                                       state must never be substituted
     * @throws UnsupportedOperationException if this connector declares no
     *                                       revision support
     */
    default ExternalEntity getAtRevision(String id, String revision) {
        throw new UnsupportedOperationException(
                "getAtRevision is implemented only by a connector declaring supportsRevisions (D83)");
    }
}
