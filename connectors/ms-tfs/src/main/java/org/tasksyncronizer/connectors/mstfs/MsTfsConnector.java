package org.tasksyncronizer.connectors.mstfs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.tasksyncronizer.core.connector.AttachmentContent;
import org.tasksyncronizer.core.connector.AttachmentRef;
import org.tasksyncronizer.core.connector.AttachmentUpload;
import org.tasksyncronizer.core.connector.CanonFieldChange;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ConnectorCapabilities;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.CreateRefusedException;
import org.tasksyncronizer.core.connector.EntityDraft;
import org.tasksyncronizer.core.connector.EntityPatch;
import org.tasksyncronizer.core.connector.ExternalApiGuard;
import org.tasksyncronizer.core.connector.ExternalApiGuardSettings;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.FieldKind;
import org.tasksyncronizer.core.connector.Page;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.PartialUpdateApplier;
import org.tasksyncronizer.core.connector.PartialUpdateSupport;
import org.tasksyncronizer.core.connector.RevisionRef;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.connector.TargetMissingException;

import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import org.tasksyncronizer.core.connector.CommentDraft;
import org.tasksyncronizer.core.connector.CommentPresence;
import org.tasksyncronizer.core.connector.CommentTextFormat;
import org.tasksyncronizer.core.connector.ExternalComment;

/**
 * Microsoft TFS work items as a flow side (D8) — Azure DevOps Server 2019 and
 * later, reached over the Work Item Tracking REST API through the {@code azd}
 * client library.
 *
 * <p>The second connector in this repository, and the first that does not build
 * its own HTTP calls. What it demonstrates for the ones that follow:
 *
 * <ul>
 *   <li><b>Revision history as a declared capability.</b> This is the first
 *       connector to answer {@code supportsRevisions() == true}, so it is the
 *       first time D83–D89 — {@code listRevisions}, {@code getAtRevision},
 *       {@code revision_replay_progress}, the resume pass — run against a
 *       system that actually keeps history rather than against a fixture.</li>
 *   <li><b>A real JSON Patch write path.</b> TFS updates a work item with an
 *       {@code application/json-patch+json} document, so this connector
 *       declares {@link PartialUpdateSupport#supported()} and never reads a
 *       work item before writing its fields (D99, D108).</li>
 *   <li><b>Links addressed by link type from the flow's configuration.</b> A
 *       {@code kind: link} field's native name is a work item link type
 *       ({@code System.LinkTypes.Related}), discovered alongside the fields and
 *       checked when the flow's document is saved (D11) — never a table inside
 *       this connector.</li>
 *   <li><b>Native JSON in and out.</b> No type of the client library crosses
 *       this module's boundary; {@code nativePayload} is what TFS served
 *       (D-T15).</li>
 * </ul>
 *
 * <p><b>Two limitations this connector accepts rather than engineers around</b>,
 * both stated at length in the module README because a reader who does not find
 * them written down will read them as defects:
 *
 * <ol>
 *   <li><b>Writes carry no version precondition.</b> The API offers one — a
 *       {@code test} against {@code /rev} — and there is nothing to fill it
 *       with: {@link EntityPatch} carries no version, and obtaining one means
 *       the read this connector's own declaration forbids. A third-party edit
 *       landing in TFS between two sync cycles is therefore overwritten on the
 *       fields the patch names, and {@code ConcurrentModificationIncident} is
 *       never raised here. The window is narrower than a read-modify-write's —
 *       the server applies the document atomically and leaves fields outside it
 *       alone — but it is not zero, and
 *       {@code ConnectorCapabilities.hasUnguardedWriteRaceWindow()} cannot
 *       express it, so the caveat is written by hand.</li>
 *   <li><b>Removing a link reads first.</b> The API removes a relation by its
 *       <em>position</em>, so the position has to come from somewhere — and
 *       clearing a {@code cardinality: one} link field is a removal too. That
 *       contradicts what {@code supportsPartialUpdate: true} promises, in that
 *       one corner and nowhere else — a field patch, and a link being added,
 *       still read nothing.</li>
 * </ol>
 *
 * <p>Thread-safe: it holds no per-call state, and one instance serves every flow
 * bound to this collection. In particular the relation set read for a positional
 * removal never outlives the call that read it — removing at a stale position
 * would drop the wrong link (D-T14, TFS-16).
 */
public final class MsTfsConnector implements Connector {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** The connector's name in a flow's side declaration, and its bean name. */
    public static final String NAME = "msTfs";

    /** TFS's own name for the work item type, which creation reads out of the draft (TFS-8). */
    public static final String WORK_ITEM_TYPE_FIELD = "System.WorkItemType";

    /**
     * TFS's own name for the team project, which addresses the creation URL.
     *
     * <p>Read out of the draft for the same reason the work item type is:
     * {@code create} is handed no scope, {@link EntityDraft#type()} is the
     * flow's opaque label for a selection, and the team project is a value the
     * flow maps like any other. It is <b>not</b> emitted as a field operation —
     * TFS computes it from the URL and refuses a write to it — so the one place
     * it can be said is the path.
     */
    public static final String TEAM_PROJECT_FIELD = "System.TeamProject";

    /** What the collection answers about itself and about the caller it authenticated. */
    static final String CONNECTION_DATA_PATH = "/_apis/connectionData";

    /**
     * The identity {@code connectionData} names when the request it answered
     * was not authenticated as anybody.
     *
     * <p>The endpoint belongs to the Location service, which is reachable by
     * design — a caller has to be able to ask where the services are before it
     * can be told it may not use them. So a {@code 200} here is not by itself
     * an accepted credential: the collection can answer the question and name
     * <em>nobody</em> as the asker, which is what an {@code Authorization}
     * header stripped by a proxy, or a credential the deployment never set,
     * looks like from this side. The status says the server answered; only
     * this value says whom it answered as (TFS-22, CONN-22).
     */
    static final String ANONYMOUS_IDENTITY = "00000000-0000-0000-0000-000000000000";

    static final String CHANGED_DATE_FIELD = "System.ChangedDate";
    static final String ID_FIELD = "System.Id";
    static final String REV_FIELD = "System.Rev";

    /** How many live comments a work item carries — the free presence signal (CMT-7). */
    static final String COMMENT_COUNT_FIELD = "System.CommentCount";

    /**
     * The api-version the comment resource is pinned to, and the one place in
     * this module that is not {@link MsTfsWire#API_VERSION}.
     *
     * <p>Measured rather than chosen: the resource exists <b>only as a
     * preview</b>, and {@code api-version=5.0} is refused with {@code 400}
     * ("under preview"). {@code 6.0-preview.3} is the highest this
     * installation's ceiling of {@code 6.0} admits, and it is the first version
     * whose element carries a stable comment {@code id} — {@code 5.0-preview.1}
     * and {@code .2} are a different, older resource addressing an element by
     * revision number, which cannot serve as an identity (CMT-2).
     *
     * <p>A collection whose ceiling is {@code 5.0} — Azure DevOps Server 2019
     * without update 1 — therefore carries no comments in the sense of this
     * capability and refuses every call here, which costs one incident per pair
     * (CMT-10). Turning the transfer on against such an installation is a
     * decision {@code docs/deployment.md} names; there is no check at
     * activation, because {@code checkAccess} answers for credentials and not
     * for the composition of an API.
     */
    static final String COMMENTS_API_VERSION = "6.0-preview.3";

    /** The relation type TFS files an attachment under; not a platform link (D-T11). */
    static final String ATTACHED_FILE = "AttachedFile";

    /** The relation type whose target is a URL rather than a work item (D121, D-T12). */
    static final String HYPERLINK = "Hyperlink";

    /**
     * How many work items one {@link Page} carries.
     *
     * <p>Bounded by the batch read, which accepts at most {@link #MAX_BATCH_IDS}
     * ids per call: a page wider than that cannot be read in one call, and
     * splitting it inside would lose the correspondence between a page and the
     * cursor that ends it (TFS-4).
     */
    private static final int DEFAULT_PAGE_SIZE = 100;

    /** What the batch read accepts, and so the ceiling on a page. */
    static final int MAX_BATCH_IDS = 200;

    /** What one WIQL query returns at most, whatever {@code $top} asks for. */
    static final int MAX_WIQL_RESULTS = 20_000;

    /**
     * A backstop on the widening walk below, not a business limit. A listing
     * that never advances is a broken server or one being written to faster
     * than it can be read; either way, looping under the flow's advisory lock
     * (D34) is the worst available response.
     */
    private static final int MAX_API_REQUESTS_PER_CALL = 1_000;

    private final MsTfsWire wire;
    private final int pageSize;

    /**
     * Whether this collection has turned the composite keyset predicate down.
     *
     * <p>A one-way latch on a fact about the <em>collection</em>, not about any
     * record — which is why it is the one thing this connector remembers between
     * calls, and why remembering it is safe where caching a read link set would
     * not be (D-T14): the inclusive form it falls back to is correct against
     * every server, so the worst a wrongly-set latch costs is one re-read of a
     * timestamp group.
     */
    private volatile boolean compositeKeysetRefused;

    /** The deployed connector: environment credentials, D19's default protections. */
    public static MsTfsConnector create() {
        return using(MsTfsSettings.fromEnvironment());
    }

    /**
     * The deployed connector over settings the deployment already read.
     *
     * <p>The guard's budget is deliberately below what a bare HTTP client would
     * be given: the library retries 429 and 503 underneath it, so one attempt
     * here is up to six requests on the wire (D-T13).
     */
    public static MsTfsConnector using(MsTfsSettings settings) {
        return new MsTfsConnector(settings, ExternalApiGuard.of(NAME, ExternalApiGuardSettings.builder()
                        .requestsPerPeriod(10)
                        .period(Duration.ofSeconds(1))
                        // Two, not three: the library already makes up to six
                        // requests per attempt on a throttled or unavailable
                        // server, so three attempts here would be eighteen
                        // requests and a rate window nothing respects.
                        .maxAttempts(2)
                        .initialBackoff(Duration.ofSeconds(1))
                        .build()),
                DEFAULT_PAGE_SIZE);
    }

    public MsTfsConnector(MsTfsSettings settings, ExternalApiGuard guard, int pageSize) {
        if (pageSize < 1 || pageSize > MAX_BATCH_IDS) {
            throw new IllegalArgumentException(
                    "pageSize must be between 1 and " + MAX_BATCH_IDS + " — a page wider than the batch"
                            + " read cannot be fetched in one call: " + pageSize);
        }
        this.wire = new MsTfsWire(settings, guard);
        this.pageSize = pageSize;
    }

    // ---------------------------------------------------------- declarations

    @Override
    public ConnectorCapabilities capabilities() {
        return ConnectorCapabilities.builder()
                // TFS updates a work item with a real JSON Patch document, so
                // there is nothing to read before writing (D99, D108, D-T8).
                .partialUpdate(PartialUpdateSupport.supported())
                // WIQL orders by (System.ChangedDate, System.Id), which is the
                // deterministic tiebreak D119 asks for.
                .supportsIdCursorPagination(true)
                // The capability this connector exists to prove: TFS keeps a
                // full, ordered revision history of every work item (D83).
                .supportsRevisions(true)
                // Deletion is served — to the recycle bin. What it does not buy
                // is *detection*: a deleted work item is absent from every
                // listing rather than flagged, so nothing may assume polling
                // this connector reveals one (TFS-13.3).
                .supportsDeletion(true)
                // A comment's `text` is HTML here — both on the way out and on
                // the way in, which is the dangerous half: text written
                // unescaped is read as markup and everything from the first
                // `<` is dropped, silently, with 200 (measured). Declaring
                // PLAIN would make that the ordinary outcome of every transfer
                // into this system (CMT-6.4).
                .commentTextFormat(CommentTextFormat.HTML)
                .build();
    }

    /**
     * One authenticated round trip to the collection, and nothing else
     * (TFS-22, CONN-22).
     *
     * <p>{@code /_apis/connectionData} answers with the collection's own
     * identity and with the caller TFS authenticated the request as. A work
     * item would be worse — it can be deleted, and its team project can be
     * deleted with it (TFS-21) — and so would anything keyed by a selection,
     * which this method is not given.
     *
     * <p><b>The answer is read, not merely counted.</b> CONN-22 asks this
     * method to return normally only when the system answered <em>and accepted
     * the credentials</em>, and on this endpoint those are two different
     * questions: it is served by the Location service, so a request carrying no
     * credential at all can still be answered — with {@link
     * #ANONYMOUS_IDENTITY} where the caller's identity would be. Returning on
     * the status alone would confirm access for a deployment whose token was
     * never set, or whose {@code Authorization} header a proxy stripped, and
     * every read and write of that flow would then run unauthenticated behind
     * an activation reporting it ready.
     *
     * <p>The refusal is classified by {@link MsTfsFailures} exactly as every
     * other request's is (TFS-15), and that rule has no exception here: TFS
     * answers an unauthenticated request under whatever status it likes,
     * {@code 404} included, and a {@code checkAccess} that read one of those as
     * success would not merely miss a refusal — it would confirm access that
     * does not exist. The check below is the same refusal read off a {@code 200}
     * instead of off a status, and it raises the same non-transient failure: a
     * credential that was not accepted is not mended by trying again.
     */
    @Override
    public void checkAccess() {
        JsonNode answer = wire.get(wire.connectionDataUrl());
        JsonNode identity = answer.path("authenticatedUser");
        String id = identity.path("id").asText("");
        if (id.isBlank() || ANONYMOUS_IDENTITY.equals(id)) {
            // Deliberately not a TransientConnectorException, and deliberately
            // naming the refusal: this reaches an operator through the
            // activation's refusal, which is the only place it can be acted on.
            throw new ConnectorException(
                    "TFS answered " + CONNECTION_DATA_PATH + " without authenticating the caller"
                            + " (authenticatedUser " + (id.isBlank() ? "absent" : "is the anonymous"
                            + " identity") + "): the credential was not accepted");
        }
    }

    // ---------------------------------------------------------------- reads

    /**
     * One page of work items changed at or after {@code since}, in ascending
     * {@code (System.ChangedDate, System.Id)} order (D119, D-T6).
     *
     * <p>Two steps, and that is the shape the API dictates: a WIQL query
     * returns <b>references only</b> — {@code {id, url}}, whatever its
     * {@code SELECT} names — and one page of those ids is then hydrated by a
     * batch read that also brings the relations.
     */
    @Override
    public Page<ExternalEntity> listChanged(ScopeDescriptor scope, Instant since, Optional<PageCursor> cursor) {
        MsTfsScope selection = MsTfsScope.of(scope);
        Optional<MsTfsCursor> anchor = cursor.map(page -> MsTfsCursor.decode(page, true));

        Walk walk = enumerateChanged(selection, since, anchor);
        if (walk.isEmpty()) {
            return Page.last(List.of());
        }
        List<ExternalEntity> items = pageOf(walk);
        return walk.hasMore()
                ? Page.of(items, cursorAfter(items, walk, since, anchor).encode())
                : Page.last(items);
    }

    /**
     * The page's work items, read once.
     *
     * <p>A walk that had to discard a re-read prefix already hydrated what it
     * kept — the discard needs each candidate's change time and there is nowhere
     * else to get it — so hydrating again here would be a second batch read of
     * ids just read, on every resumed page of a backfill.
     */
    private List<ExternalEntity> pageOf(Walk walk) {
        List<ExternalEntity> read = walk.read();
        if (!read.isEmpty()) {
            return read.size() > pageSize ? List.copyOf(read.subList(0, pageSize)) : read;
        }
        return hydrate(walk.page(pageSize));
    }

    /**
     * One page of every work item id in scope, ordered by {@code System.Id}
     * alone.
     *
     * <p>Not the same ordering {@code listChanged} uses, and deliberately: this
     * listing takes no watermark, and a WIQL result carries no field values, so
     * a change-time cursor would need a hydration pass this listing exists to
     * avoid. Id order is total, stable and resumable, which is all reconciliation
     * needs.
     */
    @Override
    public Page<String> listIds(ScopeDescriptor scope, Optional<PageCursor> cursor) {
        MsTfsScope selection = MsTfsScope.of(scope);
        Optional<MsTfsCursor> anchor = cursor.map(page -> MsTfsCursor.decode(page, false));

        String where = selection.whereClause()
                + anchor.map(position -> " AND [" + ID_FIELD + "] > " + position.id()).orElse("");
        List<Long> ids = queryIds(selection, where, "[" + ID_FIELD + "] ASC", pageSize + 1);

        boolean hasMore = ids.size() > pageSize;
        List<Long> page = hasMore ? ids.subList(0, pageSize) : ids;
        List<String> items = page.stream().map(String::valueOf).toList();
        return hasMore
                ? Page.of(items, MsTfsCursor.afterId(page.get(page.size() - 1)).encode())
                : Page.last(items);
    }

    @Override
    public Optional<ExternalEntity> get(String id) {
        // An id TFS could not have issued names no work item, which is an
        // absence rather than a failure — the same answer a deleted one gets.
        return workItemIdOrAbsent(id).flatMap(workItem -> wire.getIfPresent(wire.url(
                        "/_apis/wit/workitems/" + MsTfsWire.segment(workItem), "$expand", "relations")))
                .map(MsTfsConnector::asExternalEntity);
    }

    /**
     * The keyset walk behind {@code listChanged}, including the fallback the
     * server may force it into (TFS-4.4).
     *
     * <p><b>The exact predicate first.</b> WIQL can express a keyset bound —
     * {@code (Changed > @t) OR (Changed = @t AND Id > @id)} — and where the
     * server accepts it, that is one request and no discarding. Two things stop
     * it being the whole story: an older collection turns the composite
     * predicate down outright, and a server that evaluates
     * {@code System.ChangedDate} at coarser precision than the cursor records
     * silently drops every work item sharing the anchor's second. Both are
     * answered the same way — an <b>inclusive</b> bound plus a client-side
     * discard of everything at or before {@code (changedDate, id)}.
     *
     * <p>What both forms have in common is the only property D119 asks for:
     * <b>a work item is never skipped; it may be returned twice.</b> A duplicate
     * is harmless under D4. A strict bound would drop every work item sharing
     * the anchor's timestamp that had not been read yet — silently, and only
     * under load.
     */
    private Walk enumerateChanged(MsTfsScope selection, Instant since, Optional<MsTfsCursor> anchor) {
        boolean exact = anchor.isPresent() && !compositeKeysetRefused;
        int top = pageSize + 1;

        for (int attempt = 0; attempt < MAX_API_REQUESTS_PER_CALL; attempt++) {
            String where = selection.whereClause() + " AND " + changeBound(since, anchor, exact);
            List<Long> ids;
            try {
                ids = queryIds(selection, where, ordering(), top);
            } catch (ConnectorException e) {
                if (exact && refusedTheCompositePredicate(e)) {
                    // The collection will not take the composite bound. Latched
                    // rather than rediscovered per page: it is a fact about the
                    // collection, not about a record, and the only direction it
                    // can be wrong in is the safe one — the inclusive form is
                    // correct on every server, merely one re-read dearer.
                    compositeKeysetRefused = true;
                    exact = false;
                    continue;
                }
                throw e;
            }

            if (exact) {
                if (!ids.isEmpty()) {
                    return Walk.ofIds(ids, ids.size() > pageSize);
                }
                // An empty answer to an exact keyset query is the one genuinely
                // ambiguous result: either the listing is exhausted, or the
                // server evaluated System.ChangedDate at coarser precision than
                // this cursor records, in which case the anchor's own timestamp
                // failed both halves of the predicate and every work item at or
                // after it was silently dropped (TFS-4.4). The inclusive form
                // tells the two apart, and it is asked once per finished
                // listing rather than once per page.
                exact = false;
                continue;
            }

            // The inclusive form re-reads the anchor's whole timestamp group,
            // so what it just handed back has to be discarded here.
            List<ExternalEntity> fresh = discardAlreadyHandedOut(ids, anchor);
            if (!fresh.isEmpty() || ids.size() < top) {
                // A full response may still be hiding more behind it even when
                // this page is short: the discarded prefix is part of what
                // filled it.
                return Walk.ofEntities(fresh, fresh.size() > pageSize || ids.size() >= top);
            }
            // Every id came back already-seen and the response was full: the
            // group at the anchor is wider than the request. Widening is the
            // only way through — there is nothing narrower to ask for.
            if (top >= MAX_WIQL_RESULTS) {
                throw new ConnectorException(
                        "more than " + MAX_WIQL_RESULTS + " TFS work items share the change time this"
                                + " cursor is anchored on, and this collection cannot evaluate the exact"
                                + " keyset predicate that would page through them");
            }
            top = Math.min(top * 2, MAX_WIQL_RESULTS);
        }
        throw new ConnectorException(
                "TFS did not advance a listing within " + MAX_API_REQUESTS_PER_CALL + " requests;"
                        + " refusing to keep the flow's lock walking it");
    }

    /** The ordering this connector guarantees the core, and the whole basis of D119 here. */
    private static String ordering() {
        return "[" + CHANGED_DATE_FIELD + "] ASC, [" + ID_FIELD + "] ASC";
    }

    private static String changeBound(Instant since, Optional<MsTfsCursor> anchor, boolean exact) {
        if (anchor.isEmpty()) {
            return "[" + CHANGED_DATE_FIELD + "] >= " + MsTfsScope.literal(wireInstant(since));
        }
        MsTfsCursor position = anchor.get();
        Instant at = position.changedAt().orElseThrow();
        if (!exact) {
            // Truncated *down*, which widens the window — the safe direction,
            // and the one that survives a server evaluating change times at
            // coarser precision than the cursor records. Compared against a
            // truncated stored value, an anchor carrying a fraction matches
            // nothing at all, which is the silent total loss TFS-4.4 is about.
            return "[" + CHANGED_DATE_FIELD + "] >= "
                    + MsTfsScope.literal(wireInstant(at.truncatedTo(ChronoUnit.SECONDS)));
        }
        String exactly = MsTfsScope.literal(wireInstant(at));
        // Bracketed whole, for the reason MsTfsScope.whereClause brackets a
        // declared filter: the caller composes this onto the selection with
        // AND, and AND binds tighter than OR. Left bare, the second disjunct
        // would carry none of the selection — not the team project, not the
        // work item types, not the paths — and every page after the first would
        // hand back work items the flow never selected, which the core then
        // creates counterparts for.
        return "(([" + CHANGED_DATE_FIELD + "] > " + exactly
                + ") OR ([" + CHANGED_DATE_FIELD + "] = " + exactly
                + " AND [" + ID_FIELD + "] > " + position.id() + "))";
    }

    /**
     * Whether TFS turned the composite keyset predicate down, as opposed to
     * failing for some other reason.
     *
     * <p>Matched narrowly: a blanket "any refusal means fall back" would send
     * the coarse query at a server that refused for an unrelated reason and
     * report that reason as a pagination quirk.
     */
    private static boolean refusedTheCompositePredicate(ConnectorException failure) {
        String message = MsTfsFailures.describe(failure).toLowerCase(java.util.Locale.ROOT);
        return !MsTfsFailures.isTransient(failure)
                && (message.contains("tf51005")
                || message.contains("not supported")
                || message.contains("vs402356"));
    }

    /**
     * Everything at or before the anchor, dropped — the client-side half of a
     * keyset predicate the server could not evaluate exactly.
     *
     * <p>Ordered by {@code (changedDate, id)} the same way the server ordered
     * the response, so the discard needs the change time of each candidate and
     * gets it by hydrating them — the same batch read the page needed anyway,
     * and the entities are handed on rather than thrown away.
     *
     * <p><b>The response is walked in batch-sized steps, not sampled at its
     * head.</b> The already-handed-out records are a prefix of it, and that
     * prefix can be wider than one batch read: a group of work items sharing a
     * change time that is wider than {@link #MAX_BATCH_IDS}, walked to its
     * {@link #MAX_BATCH_IDS}-th member, hydrates to nothing fresh however far
     * the query widens. Reading only the head there reports the listing
     * finished and loses everything behind that group in silence. The walk
     * stops as soon as it holds more than a page, so the common case is still
     * the one batch read.
     */
    private List<ExternalEntity> discardAlreadyHandedOut(List<Long> ids, Optional<MsTfsCursor> anchor) {
        List<ExternalEntity> fresh = new ArrayList<>();
        for (int from = 0; from < ids.size() && fresh.size() <= pageSize; from += MAX_BATCH_IDS) {
            List<Long> batch = ids.subList(from, Math.min(ids.size(), from + MAX_BATCH_IDS));
            for (ExternalEntity entity : hydrate(batch)) {
                if (anchor.isEmpty()
                        || !anchor.get().alreadyHandedOut(entity.updatedAt(), Long.parseLong(entity.id()))) {
                    fresh.add(entity);
                }
            }
        }
        return fresh;
    }

    /** One WIQL query, answered with references only. */
    private List<Long> queryIds(MsTfsScope selection, String where, String orderBy, int top) {
        ObjectNode body = MAPPER.createObjectNode();
        body.put("query", "SELECT [" + ID_FIELD + "] FROM WorkItems"
                + " WHERE " + where
                + " ORDER BY " + orderBy);

        JsonNode answer = wire.post(
                wire.url("/" + MsTfsWire.segment(selection.teamProject()) + "/_apis/wit/wiql",
                        // Asks the server for full timestamp precision. Where it
                        // honours this the exact keyset predicate holds; where it
                        // does not, the inclusive fallback covers the difference.
                        "timePrecision", "true",
                        "$top", String.valueOf(Math.min(top, MAX_WIQL_RESULTS))),
                body);

        List<Long> ids = new ArrayList<>();
        answer.path("workItems").forEach(reference -> ids.add(reference.path("id").asLong()));
        return ids;
    }

    /**
     * One page of ids, read whole with their relations.
     *
     * <p>The batch read is where {@code $expand=relations} comes in: a link
     * field is read out of the work item's relations, and a comparison of link
     * state on the core's side has nothing to compare against without them
     * (TFS-5).
     */
    private List<ExternalEntity> hydrate(List<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        if (ids.size() > MAX_BATCH_IDS) {
            throw new IllegalStateException(
                    "a batch read takes at most " + MAX_BATCH_IDS + " ids, was handed " + ids.size());
        }
        ObjectNode body = MAPPER.createObjectNode();
        ArrayNode requested = body.putArray("ids");
        ids.forEach(requested::add);
        body.put("$expand", "relations");
        // errorPolicy: omit is what keeps one work item deleted mid-page from
        // failing the whole batch — the page simply comes back one shorter,
        // which is exactly how a deletion shows up here (TFS-13.3).
        body.put("errorPolicy", "omit");

        JsonNode answer = wire.post(wire.url("/_apis/wit/workitemsbatch"), body);
        List<ExternalEntity> items = new ArrayList<>();
        answer.path("value").forEach(workItem -> items.add(asExternalEntity(workItem)));
        return items;
    }

    /**
     * Where the next page resumes: the last work item this one hands out.
     *
     * <p><b>Unless it hands out none.</b> The batch read runs with
     * {@code errorPolicy: omit}, so a work item deleted between the WIQL query
     * and the hydration is simply missing from the answer — and when every id of
     * a page is, there is no entity left to take a change time from. The
     * position is then the greatest key still nameable: the page's last id, at
     * the lower bound of the window just read. Nothing is skipped by that. What
     * the next query excludes is exactly {@code (that bound, id <= last)}, and
     * every record in that range was on this page.
     */
    private MsTfsCursor cursorAfter(
            List<ExternalEntity> items, Walk walk, Instant since, Optional<MsTfsCursor> anchor) {
        if (!items.isEmpty()) {
            ExternalEntity last = items.get(items.size() - 1);
            return MsTfsCursor.afterChanged(last.updatedAt(), Long.parseLong(last.id()));
        }
        List<Long> page = walk.page(pageSize);
        return MsTfsCursor.afterChanged(
                anchor.flatMap(MsTfsCursor::changedAt).orElse(since),
                page.get(page.size() - 1));
    }

    /**
     * A work item as the core reads it: TFS's own values under TFS's own
     * reference names, with the identity, the change time and the deleted flag
     * lifted into the contract (TFS-5).
     *
     * <p>The one shaping this connector does is <b>folding</b>, never
     * translating: TFS serves {@code {id, rev, fields: {...}, relations: [...]}}
     * and the reference names live one level down, while the schema this
     * connector discovers — and therefore every native name a flow may
     * address, checked by D11 when the document is saved — names them at the
     * top. A payload that kept TFS's envelope would validate names it does not
     * carry.
     *
     * <p>Relations become one key per link type, so a {@code kind: link} field
     * addressed to {@code System.LinkTypes.Related} finds its value where every
     * other mapped field finds it. A work item link's value is the target's
     * <b>work item id</b>, which is what {@code entity_pair} knows a TFS record
     * by; a resource link's ({@link #ATTACHED_FILE}, {@link #HYPERLINK}) is the
     * relation as TFS serves it, because its target is not a work item and
     * resolving it through {@code entity_pair} is not a thing that could
     * succeed (D121).
     *
     * <p>Nothing is resolved, renamed or dropped: an identity value and a state
     * value arrive as TFS represents them, and a field no flow maps arrives
     * untouched (D104, TFS-5.1, TFS-5.2).
     */
    static ExternalEntity asExternalEntity(JsonNode workItem) {
        ObjectNode payload = MAPPER.createObjectNode();
        JsonNode fields = workItem.path("fields");
        fields.properties().forEach(field -> payload.set(field.getKey(), field.getValue()));

        String id = identityOf(workItem);
        // The envelope's own two facts, under the names TFS's field catalogue
        // publishes for them, so a flow may map them like any other field.
        payload.set(ID_FIELD, workItem.path("id"));
        if (workItem.has("rev")) {
            payload.set(REV_FIELD, workItem.path("rev"));
        }

        Map<String, ArrayNode> byLinkType = new LinkedHashMap<>();
        for (JsonNode relation : workItem.path("relations")) {
            String rel = relation.path("rel").asText();
            if (rel.isBlank()) {
                continue;
            }
            ArrayNode targets = byLinkType.computeIfAbsent(rel, ignored -> MAPPER.createArrayNode());
            if (ATTACHED_FILE.equals(rel) || HYPERLINK.equals(rel)) {
                targets.add(relation);
            } else {
                targets.add(targetWorkItemId(relation.path("url").asText()));
            }
        }
        byLinkType.forEach(payload::set);

        return new ExternalEntity(id, changeTimeOf(fields, id), false, payload);
    }

    private static String identityOf(JsonNode workItem) {
        JsonNode id = workItem.path("id");
        if (!id.isIntegralNumber()) {
            throw new ConnectorException("TFS served a work item with no id");
        }
        return id.asText();
    }

    private static Instant changeTimeOf(JsonNode fields, String id) {
        JsonNode value = fields.path(CHANGED_DATE_FIELD);
        if (!value.isTextual()) {
            throw new ConnectorException("TFS served work item " + id + " with no " + CHANGED_DATE_FIELD
                    + "; the watermark is driven off it, so a work item without one cannot be"
                    + " synchronized");
        }
        try {
            return Instant.parse(value.asText());
        } catch (DateTimeParseException e) {
            throw new ConnectorException(
                    "TFS served an unreadable " + CHANGED_DATE_FIELD + " on work item " + id, e);
        }
    }

    /**
     * The id at the end of a relation URL — TFS's own identifier for the target
     * work item, which is what {@code entity_pair} indexes a TFS record by.
     *
     * <p>Not a translation in D104's sense: no name and no value is
     * reinterpreted, and a link whose value stayed a URL could not be resolved
     * to a counterpart by anything.
     */
    private static JsonNode targetWorkItemId(String url) {
        String tail = url.substring(url.lastIndexOf('/') + 1);
        return MAPPER.getNodeFactory().textNode(tail);
    }

    private static String wireInstant(Instant instant) {
        return instant.toString();
    }

    /**
     * The id, for a path that has to address a work item that exists — a write
     * to an id TFS could not have issued is a caller mistake worth reporting.
     */
    private static String workItemId(String id) {
        return workItemIdOrAbsent(id).orElseThrow(() ->
                new ConnectorException("'" + id + "' is not a TFS work item id"));
    }

    /**
     * The id, or empty when it is not one TFS could have issued.
     *
     * <p>The read and deletion paths take the second answer as an <em>absence</em>
     * rather than as a failure: "no such work item" is the normal outcome
     * {@code get} returns empty for and {@code delete} finishes quietly on
     * (D4, TFS-7, TFS-13).
     */
    private static Optional<String> workItemIdOrAbsent(String id) {
        if (id == null) {
            return Optional.empty();
        }
        try {
            Long.parseLong(id.trim());
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
        return Optional.of(id.trim());
    }

    /**
     * One page of a listing, plus whether another follows it — and, where the
     * walk had to read the work items to know that, the work items themselves.
     *
     * @param ids     the fresh ids, in the server's order
     * @param read    those ids already hydrated, or empty when the walk never
     *                had to read them
     * @param hasMore whether another page follows this one
     */
    private record Walk(List<Long> ids, List<ExternalEntity> read, boolean hasMore) {

        /** The exact-predicate walk: ids the caller still has to hydrate. */
        static Walk ofIds(List<Long> ids, boolean hasMore) {
            return new Walk(ids, List.of(), hasMore);
        }

        /** The fallback walk: hydrated by the discard, and not read twice. */
        static Walk ofEntities(List<ExternalEntity> read, boolean hasMore) {
            return new Walk(
                    read.stream().map(entity -> Long.parseLong(entity.id())).toList(), read, hasMore);
        }

        boolean isEmpty() {
            return ids.isEmpty();
        }

        List<Long> page(int pageSize) {
            return ids.size() > pageSize ? ids.subList(0, pageSize) : ids;
        }
    }

    // ---------------------------------------------------------------- writes

    /**
     * Creates a work item from the resolved draft and returns the id TFS
     * assigned.
     *
     * <p>The type and the team project both come out of the draft's own
     * resolved values, under TFS's names for them, and out of nowhere else:
     * {@link EntityDraft#type()} is the flow's label for a selection and is
     * opaque here ({@code flow-selection}), {@code create} is handed no scope,
     * and a default chosen here would file every record the flow synchronizes
     * under one type, succeed, and leave no error anywhere.
     *
     * <p>Both are addressed in the <b>path</b> and neither is emitted as a
     * field operation: {@code System.WorkItemType} is what the
     * {@code /workitems/${type}} segment names, and {@code System.TeamProject}
     * is computed by TFS from the collection-relative path — a write to either
     * is refused by the server, so sending them twice would fail every creation.
     *
     * <p>A response with no usable id raises rather than returning: the core
     * records that id onto the reserved pair the instant this returns, and a
     * creation whose id never arrives is a work item nothing names.
     */
    @Override
    public String create(EntityDraft draft) {
        String type = requiredDraftValue(draft, WORK_ITEM_TYPE_FIELD);
        String teamProject = requiredDraftValue(draft, TEAM_PROJECT_FIELD);

        ArrayNode document = MAPPER.createArrayNode();
        for (CanonFieldChange.ResolvedValue value : draft.values()) {
            if (WORK_ITEM_TYPE_FIELD.equals(value.nativeField())
                    || TEAM_PROJECT_FIELD.equals(value.nativeField())) {
                continue;
            }
            // Links and attachment references are never part of a creation: the
            // core creates entities without them and a later phase attaches them
            // (D29, D31, TFS-10.3). Decided by kind here rather than assumed of
            // the draft — TFS has no /fields/<link type>, so one relation laid
            // out as a field operation is refused, and the refusal takes the
            // whole creation with it.
            if (value.kind() == FieldKind.LINK || value.kind() == FieldKind.ATTACHMENT_REF) {
                continue;
            }
            document.add(fieldOperation("add", value.nativeField(), value.nativeValue()));
        }
        if (document.isEmpty()) {
            // Refused before the wire: nothing went out (CONN-26.2, TFS-24.3).
            throw new CreateRefusedException(
                    "A TFS creation carries at least one field besides the work item type and team"
                            + " project, which address the request path rather than the document");
        }

        JsonNode created;
        try {
            created = wire.patchDocument("POST", wire.url(
                    "/" + MsTfsWire.segment(teamProject) + "/_apis/wit/workitems/$" + MsTfsWire.segment(type)),
                    document);
        } catch (ConnectorException e) {
            // Only the unclassified refusal, and only one TFS named as a rule of
            // the work item type: that is a creation it did not take (TFS-24).
            // Everything else stays as it was classified — a failure TFS did
            // not name may have come after the work item was written (IL-8.2).
            if (e.getClass() == ConnectorException.class && e.getCause() != null
                    && MsTfsFailures.isCreationRefusal(e.getCause())) {
                throw new CreateRefusedException(e.getMessage(), e.getCause());
            }
            throw e;
        }

        JsonNode id = created.path("id");
        if (!id.isIntegralNumber()) {
            throw new ConnectorException(
                    "TFS accepted a creation but answered without a work item id, so the created work"
                            + " item cannot be recorded onto its pair");
        }
        return id.asText();
    }

    private static String requiredDraftValue(EntityDraft draft, String nativeField) {
        for (CanonFieldChange.ResolvedValue value : draft.values()) {
            if (nativeField.equals(value.nativeField()) && value.nativeValue().isValueNode()) {
                String text = value.nativeValue().asText();
                if (!text.isBlank()) {
                    return text;
                }
            }
        }
        // Refused before the wire, so nothing was created (CONN-26.2, TFS-24.2).
        throw new CreateRefusedException(
                "This flow's mapping resolves no value for '" + nativeField + "', which TFS requires on"
                        + " every work item it creates. It arrives as a mapped field like any other — the"
                        + " draft's selection label is this flow's own label and names no TFS work item"
                        + " type (flow-selection), and create is handed no scope, so there is nothing else to"
                        + " take it from and a default here would file every synchronized record under"
                        + " one value");
    }

    /**
     * {@inheritDoc}
     *
     * <p><b>A work item TFS does not hold is reported by name</b> (CONN-23):
     * the core turns that refusal into one addressed read of the pair in the
     * same tick and reaches its own verdict about a deletion from the answer
     * (DEL-8). Unclassified it would travel to the branch that parks the pair
     * under a cause about something else, and as a transient failure it would
     * be retried through every tier of D35 against a record that is not coming
     * back.
     *
     * <p>The whole call is covered and not the write alone, because a patch
     * carrying a link removal reads the current relations first (D117), and a
     * work item that is gone refuses that read exactly as it refuses the write.
     *
     * <p>{@code isAbsence} is what decides, so two refusals stay out of this by
     * construction: one TFS gives a request it did not accept as authenticated —
     * read as an absent target it would report every record of the side as
     * vanished, one write at a time (CONN-21) — and one naming a team project
     * that no longer exists, which shares its status code with "no such work
     * item" and is not a deletion at all (TFS-21).
     */
    @Override
    public void update(String id, EntityPatch patch) {
        // An id TFS could not have issued names no work item — the same reading
        // `get` and `delete` already give it — so it is an absent target and not
        // a malformed request. Stated here rather than in `workItemId`, which
        // the revision and attachment paths also go through and where "there is
        // no write target" would be a claim about the wrong kind of call.
        String workItem = workItemIdOrAbsent(id).orElseThrow(() -> new TargetMissingException(id,
                "'" + id + "' is not an id TFS could have issued, so it names no work item to update"));
        try {
            Patches document = new Patches();
            document.apply(workItem, patch);
            writeDocument(workItem, document.build());
        } catch (ConnectorException e) {
            if (MsTfsFailures.isAbsence(e)) {
                // "There is no target", never "the target was deleted": TFS
                // answers a work item that never existed and one in the recycle
                // bin alike, and telling the two apart is not this connector's
                // to claim.
                throw new TargetMissingException(id,
                        "TFS holds no work item " + id + " to update: " + MsTfsFailures.summarize(e), e);
            }
            throw e;
        }
    }

    /**
     * The {@code supportsPartialUpdate: true} write path (D108, D-T8): the
     * patch translated straight into one JSON Patch document, with <b>no read
     * of the work item</b>.
     *
     * <p>One document rather than one request per field, because the API takes
     * one and applies it atomically — so a document that fails a rule leaves the
     * work item untouched instead of half-written.
     *
     * <p><b>Every change is addressed by the native name it carries</b>, which
     * the flow's configuration declared and D11 checked against the discovered
     * schema when that document was saved (CONN-10.3). This connector holds no
     * table of canonical-to-reference names and remembers none: in TFS one
     * canonical concept routinely lives in different fields on different work
     * item types, so "the reference name of this canonical field" is not a fact
     * that stays true between two records (MAP-19, CONN-10.4).
     *
     * <p><b>Where a change lands is decided by its {@code kind}</b>, never by
     * parsing the name and never by consulting the schema — a read of the schema
     * in the write path is a {@code GET}, which is precisely what the
     * no-read-before-write check counts as a broken promise.
     *
     * <p><b>The removal of a relation is the one thing that reads first</b>, and
     * it is a <b>pair</b> of operations: a {@code test} on
     * {@code /relations/{index}/url} carrying the target being removed, then the
     * {@code remove}. The {@code test} does double duty — it guards against the
     * index shifting between the read and the write (the server refuses the
     * whole document if what sits there is not what was expected), and it puts
     * the removed target's URL <b>in the request body</b>, which is what D117's
     * check asks of a partial-update connector: "a partial write names what it
     * removes; there is nothing else in the request that could say it". The
     * relations are read once per {@code update} call and never cached beyond
     * it — a removal at a stale position drops the wrong link.
     *
     * <p>An instance serves <b>one</b> {@code update}: it accumulates that
     * call's operations, so it is state, and a shared one would mix two flows'
     * patches into one document.
     */
    private final class Patches extends PartialUpdateApplier {

        /** The additions and field writes, in the order the core produced them. */
        private final ArrayNode operations = MAPPER.createArrayNode();

        /** Relation positions to remove, collected across the whole patch. */
        private final List<Integer> removals = new ArrayList<>();

        /**
         * The work item's relations, read at most once per {@code update} and
         * never beyond it (D-T14, TFS-16.1) — and only when some change in the
         * patch actually needs a position.
         */
        private List<JsonNode> relations;

        @Override
        protected void applyValue(String entityId, CanonFieldChange.ResolvedValue value) {
            switch (value.kind()) {
                // A single-target link, and an attachment reference, are still
                // relations: routed by kind, exactly as the core declares it.
                case LINK -> relationValue(entityId, value.nativeField(),
                        value.nativeValue(), MsTfsConnector.this::workItemRelationUrl);
                case ATTACHMENT_REF -> relationValue(entityId, ATTACHED_FILE,
                        value.nativeValue(), MsTfsConnector.this::attachmentRelationUrl);
                case SCALAR, ENUM, USER, CROSS_FLOW_LOOKUP ->
                        operations.add(fieldOperation("add", value.nativeField(), value.nativeValue()));
            }
        }

        @Override
        protected void applyLinkSet(String entityId, CanonFieldChange.LinkSetChange links) {
            for (JsonNode added : links.added()) {
                operations.add(relationOperation(links.nativeField(), workItemRelationUrl(added)));
            }
            for (JsonNode removed : links.removed()) {
                removeRelation(entityId, links.nativeField(), workItemRelationUrl(removed));
            }
        }

        /**
         * One relation-valued field, written as the value the core resolved —
         * or <b>cleared</b>.
         *
         * <p>A JSON null is a cleared field rather than an absent one
         * ({@link CanonFieldChange.ResolvedValue}), and a cleared relation field
         * is the relations of that type going away. Laid out as an addition
         * instead it would name a target called {@code "null"}: TFS either
         * refuses the write, failing the flow every cycle, or the work item ends
         * up with a junk relation — and either way the relation the clearing was
         * about is still there.
         */
        private void relationValue(
                String entityId, String rel, JsonNode value, Function<JsonNode, String> urlOf) {
            if (value.isNull()) {
                clearRelations(entityId, rel);
                return;
            }
            operations.add(relationOperation(rel, urlOf.apply(value)));
        }

        private void clearRelations(String entityId, String rel) {
            List<JsonNode> current = relations(entityId);
            for (int index = 0; index < current.size(); index++) {
                if (rel.equals(current.get(index).path("rel").asText())) {
                    removals.add(index);
                }
            }
        }

        private void removeRelation(String entityId, String rel, String targetUrl) {
            int index = indexOfRelation(relations(entityId), rel, targetUrl);
            if (index < 0) {
                // Already gone: the postcondition the core asked for holds, and
                // a document naming an index that is not there would be refused
                // whole, taking the additions down with it (D4).
                return;
            }
            removals.add(index);
        }

        private List<JsonNode> relations(String entityId) {
            if (relations == null) {
                relations = currentRelations(entityId);
            }
            return relations;
        }

        /**
         * The whole patch as one JSON Patch document.
         *
         * <p>Removals come last and in descending index order — the two things
         * that make positional removal safe inside a document that does more
         * than one thing. Descending, because removing a relation shifts the
         * index of every relation after it; last, because the indexes were read
         * before the document was built and an addition appends to
         * {@code /relations/-}, which shifts none of them.
         */
        private ArrayNode build() {
            removals.stream().distinct().sorted(Comparator.reverseOrder()).forEach(index -> {
                ObjectNode test = MAPPER.createObjectNode();
                test.put("op", "test");
                test.put("path", "/relations/" + index + "/url");
                test.set("value", relations.get(index).path("url"));
                operations.add(test);

                ObjectNode remove = MAPPER.createObjectNode();
                remove.put("op", "remove");
                remove.put("path", "/relations/" + index);
                operations.add(remove);
            });
            return operations;
        }
    }

    private void writeDocument(String entityId, ArrayNode document) {
        if (document.isEmpty()) {
            // Every operation the patch asked for is already true of the work
            // item — the one way that happens is a removal of a relation that
            // is not there any more. TFS refuses an empty document with a 400,
            // so sending it would fail a retry whose postcondition already
            // holds, for good, which is the case D4 exists for.
            return;
        }
        wire.patchDocument("PATCH",
                wire.url("/_apis/wit/workitems/" + MsTfsWire.segment(entityId)),
                document);
    }

    /**
     * The work item's relations as they stand right now.
     *
     * <p>Read per call and thrown away with it: two flow jobs may be writing
     * through this one connector instance at the same time, and a cached
     * position is a removal aimed at whatever has since moved into it (D-T14,
     * TFS-16.1).
     */
    private List<JsonNode> currentRelations(String entityId) {
        JsonNode workItem = wire.get(wire.url(
                "/_apis/wit/workitems/" + MsTfsWire.segment(entityId), "$expand", "relations"));
        List<JsonNode> relations = new ArrayList<>();
        workItem.path("relations").forEach(relations::add);
        return relations;
    }

    private static int indexOfRelation(List<JsonNode> relations, String rel, String targetUrl) {
        for (int index = 0; index < relations.size(); index++) {
            JsonNode relation = relations.get(index);
            if (rel.equals(relation.path("rel").asText())
                    && sameTarget(relation.path("url").asText(), targetUrl)) {
                return index;
            }
        }
        return -1;
    }

    /**
     * Whether two relation URLs name the same work item.
     *
     * <p>Compared on the trailing identifier rather than on the whole URL: the
     * core carries a link's value as the target's id — that is what
     * {@code entity_pair} resolves — while TFS stores the relation as a full
     * URL whose host and casing are the server's business, not this
     * connector's.
     */
    private static boolean sameTarget(String relationUrl, String target) {
        if (relationUrl.equalsIgnoreCase(target)) {
            return true;
        }
        String left = relationUrl.substring(relationUrl.lastIndexOf('/') + 1);
        String right = target.substring(target.lastIndexOf('/') + 1);
        return left.equalsIgnoreCase(right);
    }

    /** {@code add} of a relation, carrying the URL its caller resolved. */
    private static ObjectNode relationOperation(String rel, String url) {
        ObjectNode operation = MAPPER.createObjectNode();
        operation.put("op", "add");
        operation.put("path", "/relations/-");
        ObjectNode value = operation.putObject("value");
        value.put("rel", rel);
        value.put("url", url);
        value.set("attributes", MAPPER.createObjectNode());
        return operation;
    }

    /**
     * The URL TFS addresses a <b>work item</b> link target by, from the value
     * the core resolved.
     *
     * <p>The core resolves a link to the target's external id — a work item
     * number — because that is what {@code entity_pair} holds; TFS wants a
     * work item URL. A value that already is a URL is passed through, so a flow
     * whose mapping produces one is not second-guessed.
     */
    private String workItemRelationUrl(JsonNode target) {
        return relationUrl(target, "/_apis/wit/workItems/");
    }

    /**
     * The URL TFS addresses an <b>attachment</b> by.
     *
     * <p>A different resource from a work item, and it has to be said here: an
     * {@code AttachedFile} relation whose URL was built under
     * {@code /workItems/} names a work item that does not exist, and the
     * attachment's id would afterwards be read back out of a work item path.
     * It is the same form {@link #uploadAttachment} gets from the server for
     * the bytes it just uploaded.
     */
    private String attachmentRelationUrl(JsonNode target) {
        return relationUrl(target, "/_apis/wit/attachments/");
    }

    private String relationUrl(JsonNode target, String resourcePath) {
        if (target.isObject() && target.path("url").isTextual()) {
            return target.path("url").asText();
        }
        String value = target.isValueNode() ? target.asText() : target.toString();
        if (value.startsWith("http://") || value.startsWith("https://")) {
            return value;
        }
        return wire.url(resourcePath + MsTfsWire.segment(value)).split("\\?")[0];
    }

    private static ObjectNode fieldOperation(String op, String nativeField, JsonNode value) {
        ObjectNode operation = MAPPER.createObjectNode();
        operation.put("op", op);
        operation.put("path", "/fields/" + nativeField);
        operation.set("value", value);
        return operation;
    }

    // -------------------------------------------------------------- deletion

    /**
     * Moves a work item to the recycle bin, quietly if it is already gone (D4,
     * TFS-13).
     *
     * <p><b>Only "no such work item" is swallowed.</b> A blanket catch would
     * report a deletion that never happened, and the next reconciliation would
     * read that as a deletion on the other side of the flow.
     */
    @Override
    public void delete(String id) {
        Optional<String> workItem = workItemIdOrAbsent(id);
        if (workItem.isEmpty()) {
            // An id TFS could not have issued names no work item, so the
            // postcondition D4 asks for already holds.
            return;
        }
        try {
            wire.delete(wire.url("/_apis/wit/workitems/" + MsTfsWire.segment(workItem.get())));
        } catch (ConnectorException e) {
            if (MsTfsFailures.isAbsence(e)) {
                return;
            }
            throw e;
        }
    }

    // ----------------------------------------------------------- attachments

    /**
     * The bytes behind one attachment GUID, addressed by that GUID alone
     * (CONN-24).
     *
     * <p><b>This used to list the work item's relations first</b>, for one
     * reason: to recover the file name for the {@code fileName} query
     * parameter. That parameter names the file a browser would save the
     * response as; it does not address the resource, and the resource belongs
     * to the collection's attachment store rather than to a work item. With
     * listing gone from the surface (CONN-24) there is no record to read a name
     * off — the caller has one, out of the flow's own {@code kind:
     * attachmentRef} mapping (LINK-34) — and asking TFS for a work item in
     * order to label a download would be a second round trip per attachment for
     * a label nothing reads.
     *
     * <p><b>Transcribed rather than observed</b>, like the rest of this
     * module's write path: the live run of {@code ms-tfs-real-api} only read.
     */
    @Override
    public AttachmentContent downloadAttachment(String attachmentId) {
        InputStream content = wire.stream(wire.url(
                "/_apis/wit/attachments/" + MsTfsWire.segment(attachmentId),
                "download", "true"));
        // The client reads no length back off this response, so the platform
        // measures what it actually reads (LINK-30.1).
        return AttachmentContent.ofUndeclaredLength(content);
    }

    // --------------------------------------------------------------- comments

    /**
     * {@code System.CommentCount}, out of the payload the caller already read
     * (TFS-23.1).
     *
     * <p><b>Free</b>, and that is the point: the field arrives in the batch
     * read the poll tick performs anyway, so asking here costs nothing. A work
     * item read without it — a projection that named its fields — answers
     * {@link CommentPresence#UNKNOWN} rather than {@code NONE}, because
     * {@code NONE} is the one answer that stops the comment job looking.
     *
     * <p>The count is a <b>presence</b> answer and never a change answer: it
     * counts live comments and goes <em>down</em> on a deletion (measured), so
     * one added while another is removed leaves it exactly where it was
     * (CMT-7.3).
     */
    @Override
    public CommentPresence commentPresence(ExternalEntity entity) {
        JsonNode count = entity.nativePayload().get(COMMENT_COUNT_FIELD);
        if (count == null || !count.isNumber()) {
            return CommentPresence.UNKNOWN;
        }
        return count.asInt() == 0 ? CommentPresence.NONE : CommentPresence.PRESENT;
    }

    /**
     * Every comment on one work item, oldest first (CMT-6).
     *
     * <p><b>{@code order=asc} rather than reversing what came back</b>: the
     * resource answers newest first by default, and a connector that reversed
     * a <em>page</em> would order each page and not the history.
     *
     * <p><b>Walked to the end.</b> The listing pages by a {@code
     * continuationToken} which is the next element's {@code createdDate}, and
     * the last page carries none. The core holds no cursor between ticks here —
     * the unit of work is a pair-side within one tick and the text is never
     * stored (CMT-8) — so the walk finishes inside this call.
     */
    @Override
    public List<ExternalComment> listComments(String entityId) {
        String workItem = workItemId(entityId);
        String project = teamProjectOf(workItem);
        List<ExternalComment> comments = new ArrayList<>();
        String continuation = null;
        for (int page = 0; page < MAX_API_REQUESTS_PER_CALL; page++) {
            JsonNode answer = continuation == null
                    ? wire.get(commentsUrl(project, workItem, "order", "asc"))
                    : wire.get(commentsUrl(project, workItem,
                            "order", "asc", "continuationToken", continuation));
            for (JsonNode element : answer.path("comments")) {
                comments.add(commentOf(element));
            }
            JsonNode token = answer.get("continuationToken");
            if (token == null || token.isNull() || token.asText().isBlank()) {
                return comments;
            }
            continuation = token.asText();
        }
        throw new ConnectorException(
                "TFS went on offering another page of comments for work item " + workItem
                        + " past " + MAX_API_REQUESTS_PER_CALL + " requests");
    }

    /**
     * {@code POST …/comments} with {@code {"text":…}}, answering the new
     * element (CMT-6, CMT-9).
     *
     * <p><b>One request, and one only.</b> The guard's retry is deliberately
     * out of the path: TFS gives a comment no identity by content — the same
     * text twice is two comments, measured — so a second attempt after a
     * response that never came is a second comment, written before the
     * reservation that exists to settle the first has looked.
     *
     * <p>The draft carries no author and no date because the resource takes
     * neither: {@code createdBy} and {@code createdDate} in a request are
     * ignored in favour of the caller and now (measured), which is why
     * attribution is written into the text or declared lost (CMT-5).
     */
    @Override
    public ExternalComment addComment(String entityId, CommentDraft draft) {
        String workItem = workItemId(entityId);
        String project = teamProjectOf(workItem);
        ObjectNode body = MAPPER.createObjectNode();
        body.put("text", draft.text());

        return commentOf(wire.postOnce(commentsUrl(project, workItem), body));
    }

    /**
     * The comment resource's URL — <b>with the team project</b> and on
     * <b>its own api-version</b>.
     *
     * <p>Both are measured refusals rather than preferences. The same path
     * without the project answers {@code 404 Page not found.}, and {@code
     * api-version=5.0} — what every other request of this connector pins — is
     * refused outright, because the resource exists only as a preview. Sharing
     * {@link MsTfsWire#API_VERSION} here would mean no comment ever travelled,
     * and the failure would be a {@code 400} on every tick.
     */
    private String commentsUrl(String project, String workItem, String... queryParameters) {
        return wire.urlAt(
                "/" + MsTfsWire.segment(project) + "/_apis/wit/workItems/"
                        + MsTfsWire.segment(workItem) + "/comments",
                COMMENTS_API_VERSION, queryParameters);
    }

    /**
     * Which team project a work item sits in — one light read, and the price is
     * named rather than hidden.
     *
     * <p>The D8 surface addresses a comment by the record's id alone, and this
     * resource wants the project in its path, so somebody has to supply it.
     * Reading it here costs one request per pair-side look, asking for the one
     * field: a connector that read the whole work item would pay for every
     * field of it, and one that cached the project per id would be holding
     * state across calls, which this module does not do (D-T14).
     *
     * @throws TargetMissingException if there is no such work item — a signal
     *                                that the pair wants reconciling, never a
     *                                verdict that it was deleted (CONN-23)
     */
    private String teamProjectOf(String workItem) {
        JsonNode answer = wire.getIfPresent(wire.url(
                        "/_apis/wit/workitems/" + MsTfsWire.segment(workItem),
                        "fields", TEAM_PROJECT_FIELD))
                .orElseThrow(() -> new TargetMissingException(workItem,
                        "TFS holds no work item " + workItem + ", so its comments have no address"));
        String project = answer.path("fields").path(TEAM_PROJECT_FIELD).asText(null);
        if (project == null || project.isBlank()) {
            throw new ConnectorException(
                    "TFS served work item " + workItem + " without " + TEAM_PROJECT_FIELD
                            + ", and the comment resource takes no path without it");
        }
        return project;
    }

    /**
     * One element as the collection serves it at {@code 6.0-preview.3}.
     *
     * <p>{@code createdBy} is an identity object; its {@code displayName} is
     * what a person reads, and it is used for the attribution header and for
     * nothing else (CMT-5) — never as a mark of who wrote what, since the
     * platform's own writes are signed with the integration account like
     * anybody else's (D1).
     */
    private static ExternalComment commentOf(JsonNode element) {
        JsonNode id = element.get("id");
        if (id == null || id.isNull()) {
            throw new ConnectorException(
                    "TFS served a comment with no identifier, which is what the carrier's row is"
                            + " (CMT-2) — the revision-addressed resource of api-version 5.0-preview"
                            + " answers that way and cannot serve as an identity");
        }
        return new ExternalComment(
                id.asText(),
                element.path("text").asText(""),
                CommentTextFormat.HTML,
                element.path("createdBy").path("displayName").asText(null),
                createdAtOf(element));
    }

    /**
     * When the collection says a comment was written — which orders the
     * transfer (CMT-8) and is what an attribution header renders (CMT-5).
     *
     * <p>Absent or unreadable it is {@code null} rather than a failure: nothing
     * is driven off it, and refusing a comment over a date would stop a text
     * travelling for the sake of the line above it.
     */
    private static Instant createdAtOf(JsonNode element) {
        JsonNode value = element.get("createdDate");
        if (value == null || !value.isTextual()) {
            return null;
        }
        try {
            return Instant.parse(value.asText());
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    /**
     * Two steps, because that is what the API offers: the bytes are uploaded to
     * the collection's attachment store, and the reference that comes back is
     * then attached to the work item as an {@link #ATTACHED_FILE} relation —
     * with the same JSON Patch document every other write uses.
     */
    @Override
    public AttachmentRef uploadAttachment(String entityId, AttachmentUpload upload) {
        JsonNode reference = wire.upload(
                wire.url("/_apis/wit/attachments", "fileName", upload.fileName()),
                upload::open);
        String url = reference.path("url").asText();
        if (url.isBlank()) {
            throw new ConnectorException(
                    "TFS accepted an attachment upload but answered without a reference URL, so it"
                            + " cannot be attached to work item " + entityId);
        }

        ObjectNode relation = MAPPER.createObjectNode();
        relation.put("rel", ATTACHED_FILE);
        relation.put("url", url);
        relation.set("attributes", MAPPER.createObjectNode().put("comment", ""));
        ObjectNode operation = MAPPER.createObjectNode();
        operation.put("op", "add");
        operation.put("path", "/relations/-");
        operation.set("value", relation);
        ArrayNode document = MAPPER.createArrayNode();
        document.add(operation);
        writeDocument(workItemId(entityId), document);

        return new AttachmentRef(
                attachmentIdIn(url),
                upload.fileName(),
                upload.contentType(),
                upload.sizeBytes(),
                null);
    }

    private static String attachmentIdIn(String url) {
        String withoutQuery = url.split("\\?", 2)[0];
        return withoutQuery.substring(withoutQuery.lastIndexOf('/') + 1);
    }

    // ------------------------------------------------------------- revisions

    /**
     * The work item's revisions, oldest first (D83, D-T9).
     *
     * <p><b>The whole history, not its first page.</b> The revisions endpoint
     * pages with {@code $top}/{@code $skip}, and an enumeration that stopped at
     * the first page would look to the core like a complete history and lose its
     * tail in silence (TFS-11).
     *
     * <p><b>{@code sinceRevision} is narrowed here</b>, because the endpoint
     * takes no such filter — and an anchor this work item does not carry is a
     * {@link ConnectorException}, never the full history and never an empty
     * list. The core reads the first as "this connector does not filter" and
     * replays applied history again; it reads the second as "nothing new since".
     * Both are silent data corruption, which is why the compliance suite checks
     * exactly this.
     *
     * <p><b>Narrowed by asking for the tail, not by reading all of it.</b> TFS
     * numbers revisions from 1 and consecutively — {@link #getAtRevision}
     * addresses them positionally on that basis — so an anchor of {@code n}
     * starts at {@code $skip = n - 1}, and a work item with two thousand
     * revisions replayed in batches stops costing ten requests per batch to
     * throw away what it read. The assumption is <b>checked, not trusted</b>:
     * the first revision that comes back must be the anchor itself, and where it
     * is not, this falls back to reading the history whole. A collection
     * numbering revisions some other way loses the saving, not the correctness.
     */
    @Override
    public List<RevisionRef> listRevisions(String id, Optional<String> sinceRevision) {
        String workItem = workItemId(id);
        if (sinceRevision.isPresent()) {
            Optional<List<RevisionRef>> tail = revisionsAfter(workItem, sinceRevision.get());
            if (tail.isPresent()) {
                return tail.get();
            }
        }

        List<RevisionRef> history = readRevisions(workItem, 0);
        if (sinceRevision.isEmpty()) {
            return history;
        }
        String anchor = sinceRevision.get();
        for (int index = 0; index < history.size(); index++) {
            if (history.get(index).revision().equals(anchor)) {
                return List.copyOf(history.subList(index + 1, history.size()));
            }
        }
        throw new ConnectorException(
                "Work item " + workItem + " has no revision '" + anchor + "'. Returning its full history"
                        + " would read at the core as 'this connector does not filter' and replay history"
                        + " already applied; returning an empty list would read as 'nothing new since'");
    }

    /**
     * The revisions after {@code anchor}, read from the anchor's own position —
     * or empty when this collection does not number revisions the way the
     * position was derived from, which is the caller's cue to read the history
     * whole and decide there.
     */
    private Optional<List<RevisionRef>> revisionsAfter(String workItem, String anchor) {
        int position;
        try {
            position = Integer.parseInt(anchor.trim());
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
        if (position < 1) {
            return Optional.empty();
        }
        // One before the anchor, so the anchor itself comes back and can be
        // recognized: without it, "the anchor is the newest revision" and "the
        // anchor is not in this history at all" both answer nothing, and the
        // two mean opposite things to a replay.
        List<RevisionRef> fromAnchor = readRevisions(workItem, position - 1);
        if (fromAnchor.isEmpty() || !fromAnchor.get(0).revision().equals(anchor)) {
            return Optional.empty();
        }
        return Optional.of(List.copyOf(fromAnchor.subList(1, fromAnchor.size())));
    }

    /** Every revision from {@code skip} on, paged to the end (TFS-11). */
    private List<RevisionRef> readRevisions(String workItem, int skip) {
        List<RevisionRef> history = new ArrayList<>();
        for (int page = 0; page < MAX_API_REQUESTS_PER_CALL; page++) {
            JsonNode answer = wire.get(wire.url(
                    "/_apis/wit/workitems/" + MsTfsWire.segment(workItem) + "/revisions",
                    "$top", String.valueOf(REVISION_PAGE_SIZE),
                    "$skip", String.valueOf(skip + page * REVISION_PAGE_SIZE)));
            JsonNode revisions = answer.path("value");
            revisions.forEach(revision -> history.add(new RevisionRef(
                    revision.path("rev").asText(),
                    changeTimeOf(revision.path("fields"), workItem))));
            if (revisions.size() < REVISION_PAGE_SIZE) {
                break;
            }
        }
        return history;
    }

    /** How many revisions one request asks for; the endpoint's own page cap is higher. */
    private static final int REVISION_PAGE_SIZE = 200;

    /**
     * The work item's full state at one revision, in the shape {@code get}
     * returns (D85, D-T9).
     *
     * <p>A state, never a diff, and never a substitute: a revision TFS no longer
     * holds raises rather than answering with the nearest surviving one or with
     * the current state, either of which would be applied as though it were the
     * revision asked for.
     *
     * <p>That revision's own author and change time arrive as ordinary native
     * fields ({@code System.ChangedBy}, {@code System.ChangedDate}) for the flow
     * to map; this connector resolves neither (D104).
     */
    @Override
    public ExternalEntity getAtRevision(String id, String revision) {
        String workItem = workItemId(id);
        Objects.requireNonNull(revision, "revision");
        JsonNode state = wire.getIfPresent(wire.url(
                        "/_apis/wit/workitems/" + MsTfsWire.segment(workItem)
                                + "/revisions/" + MsTfsWire.segment(revision),
                        // A revision is the whole state as it stood, and the
                        // relations are part of that state: read without them,
                        // it would reach the core as an entity that had lost
                        // every link it had (D85).
                        "$expand", "relations"))
                .orElseThrow(() -> new ConnectorException(
                        "TFS no longer holds revision '" + revision + "' of work item " + workItem
                                + "; the nearest surviving revision and the current state would both be"
                                + " applied as if they were the one asked for"));
        return asExternalEntity(state);
    }
}
