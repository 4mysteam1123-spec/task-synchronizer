package org.tasksyncronizer.connectors.sferatasks;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.connector.AttachmentContent;
import org.tasksyncronizer.core.connector.AttachmentRef;
import org.tasksyncronizer.core.connector.AttachmentUpload;
import org.tasksyncronizer.core.connector.CanonFieldChange;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ConnectorCapabilities;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.CreateRefusedException;
import org.tasksyncronizer.core.connector.CredentialRefusedException;
import org.tasksyncronizer.core.connector.PermissionDeniedException;
import org.tasksyncronizer.core.connector.RateLimitedException;
import org.tasksyncronizer.core.connector.EntityDraft;
import org.tasksyncronizer.core.connector.EntityPatch;
import org.tasksyncronizer.core.connector.ExternalApiGuard;
import org.tasksyncronizer.core.connector.ExternalApiGuardSettings;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.FieldRefusedException;
import org.tasksyncronizer.core.connector.Page;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.PartialUpdateApplier;
import org.tasksyncronizer.core.connector.PartialUpdateSupport;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.connector.TargetMissingException;
import org.tasksyncronizer.core.connector.TransientConnectorException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.tasksyncronizer.core.connector.CommentDraft;
import org.tasksyncronizer.core.connector.CommentPresence;
import org.tasksyncronizer.core.connector.CommentTextFormat;
import org.tasksyncronizer.core.connector.ExternalComment;

/**
 * sferaTasks — the organization's own task system — as a flow side (D8).
 *
 * <p>Written against a <b>running instance</b>, whose responses are recorded in
 * {@code src/test/resources/recorded/} and are what this connector is built
 * from. Where those recordings and the OpenAPI document sferaTasks publishes
 * disagree, the recording wins (SFERA-16); six of this connector's shapes came
 * out the opposite of what the published schema implied, and each is called out
 * below where it lands.
 *
 * <p>What it demonstrates for the connectors that follow:
 *
 * <ul>
 *   <li><b>Native JSON in and out.</b> {@code get} and {@code listChanged}
 *       return the entity exactly as sferaTasks serves it, with only the
 *       identity, the change time and the deleted flag lifted into the
 *       contract. Canonization, enum mapping and user resolution are the
 *       core's (D100, D104).</li>
 *   <li><b>Keyset paging on a value, never an offset</b>, and — because this
 *       API offers no tiebreak at all — a cursor carrying the identities
 *       already handed out at its anchor. See {@link SferaTasksCursor}.</li>
 *   <li><b>Exhaustion inferred from the records returned</b>, never from an
 *       envelope flag: there is none, and a missing field defaulting to "done"
 *       ends every listing after one page.</li>
 *   <li><b>Partial writes only.</b> sferaTasks serves PATCH, so this connector
 *       declares {@link PartialUpdateSupport#supported()} and never reads an
 *       entity before writing it (D99, D108).</li>
 *   <li><b>Declared limitations rather than silent no-ops.</b> No attachment
 *       transfer and no usable revision history; each of those methods raises,
 *       naming the limitation (F9, §12).</li>
 *   <li><b>Its own credentials.</b> {@link SferaTasksSettings} reads them from
 *       the deployment's environment; nothing the core hands this connector
 *       carries one (N10, D90, D91).</li>
 * </ul>
 *
 * <p><b>The key it writes comes from the change, never from the canonical field
 * name.</b> Each {@code CanonFieldChange} carries the native field the flow's
 * configuration declared for it, checked against the discovered schema when that
 * document was saved (D11, CONN-10.3). This connector holds no table of its own
 * and derives nothing: a flow that maps canonical {@code title} onto sferaTasks'
 * {@code name} writes {@code name}. Custom fields are addressed exactly like
 * system ones — flat, at the top level (D-SF7), observed rather than assumed.
 *
 * <p><b>It substitutes no value sferaTasks requires.</b> Creation needs
 * {@code name}, {@code type}, {@code area} and {@code priority} — the last two
 * are not declared required by the published schema and are required all the
 * same (D-SF16) — and all four arrive as mapped fields. A creation whose
 * mapping resolves none of them is refused by sferaTasks, naming the field, and
 * that refusal is passed on: a default chosen here would file every record the
 * flow synchronizes under one connector's guess, succeed, and leave no error
 * anywhere.
 *
 * <p>Thread-safe: it holds no per-call state, and one instance serves every flow
 * bound to sferaTasks.
 */
public final class SferaTasksConnector implements Connector {

    private static final Logger LOG = LoggerFactory.getLogger(SferaTasksConnector.class);

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** sferaTasks' refusal of a field its entity type is not bound to, naming the field. */
    private static final Pattern UNBOUND_FIELD =
            Pattern.compile("поле с кодом '([^']+)' не привязано к сущности");

    /** The connector's name in a flow's side declaration, and its bean name. */
    public static final String NAME = "sferaTasks";

    static final String ENTITIES_PATH = "/api/v1/entities";

    /**
     * The identifier sferaTasks issues for a process link, and the only thing
     * that addresses its removal (recorded: {@code entity/PPTS-16-relation-source.json}).
     *
     * <p>One measured fact about how this system shapes a link element — not a
     * table of native field names: nothing here branches on whether the field
     * is {@code relations} or {@code children}, and an element carrying no such
     * identifier is addressed by itself.
     */
    static final String RELATION_ID = "relationId";

    /** The attachment store, which is a resource of the instance and not of an entity. */
    static final String ATTACHMENTS_PATH = "/api/v1/attachments";

    /**
     * What one attachment's bytes are given to move, as against the thirty
     * seconds a JSON request gets: a file is not a record, and a limit sized
     * for one makes the other's ordinary case a transient failure.
     */
    private static final Duration UPLOAD_TIMEOUT = Duration.ofMinutes(10);

    /** The entity field that names the blobs attached to it. */
    static final String ATTACHMENTS_FIELD = "attachments";

    /** The attribute comments are read through, and the key a patch appends under. */
    static final String COMMENTS_FIELD = "comments";

    /** What the upload answers with, and what both the attach and the download address. */
    static final String STORAGE_ID = "storageId";

    /** The columns an attach element carries, as the upload answers them and as a read serves them. */
    private static final List<String> ATTACHMENT_COLUMNS = List.of("name", "fileType", "size", STORAGE_ID);

    /** The account the configured token belongs to — what {@link #checkAccess} asks for. */
    static final String CURRENT_USER_PATH = "/api/v1/users/current-user";

    /**
     * How an account names itself in that answer, and the one part of it that
     * says the token was accepted (SFERA-19).
     *
     * <p>An account's own identifier, unrelated to {@link #NUMBER}: an entity
     * is addressed by its {@code number} and never by a numeric {@code id}, but
     * an account is not an entity and this endpoint serves no {@code number}.
     */
    static final String ACCOUNT_ID = "id";

    /** The identity sferaTasks knows an entity by — {@code PPTS-1}, never the numeric {@code id}. */
    static final String NUMBER = "number";
    static final String UPDATE_DATE = "updateDate";
    static final String STATE = "state";
    static final String CONTENT = "content";

    /**
     * How many records sferaTasks says match the query it was just handed.
     *
     * <p>The one count in this envelope worth reading. {@code totalPages} is
     * recomputed per request and answers {@code 1} past the end (D-SF5), and
     * {@code size} means different things on different endpoints — the entity
     * listing and {@code /custom-fields} echo the size asked for, while
     * {@code /system-fields} reports the entries in the page it served. Neither
     * can carry the question "did this response hold everything?"; this one can.
     */
    static final String TOTAL_ELEMENTS = "totalElements";

    /** The one selection setting this connector serves (D-SF13). */
    static final String SELECTION_QUERY = "query";

    /**
     * The states a listing subscribes to.
     *
     * <p>Named on every listing, and load-bearing: an unfiltered listing omits
     * archived entities entirely (D-SF3). Without this predicate, archiving an
     * entity removes it from {@code listChanged} with no signal at all —
     * indistinguishable from a deletion, and reported as neither.
     */
    static final List<String> LISTED_STATES = List.of("Normal", "Archived", "Draft");

    /** {@code state in ("Normal","Archived","Draft")}, composed once because it never varies. */
    private static final String LISTED_STATES_PREDICATE = statePredicateOf(LISTED_STATES);

    /** The two lifecycle steps a deletion passes through, in order (D-SF3). */
    private static final String ARCHIVED = "Archived";
    private static final String DELETED = "Deleted";

    /**
     * How many records one {@link Page} carries, and the {@code size} asked of
     * sferaTasks. One value rather than two: the discard pass below re-reads
     * whatever shares the anchor's change time, and a page size smaller than the
     * API's would leave part of every fetched page unused.
     */
    private static final int DEFAULT_PAGE_SIZE = 100;

    /**
     * A backstop on the walk below, not a business limit. A listing whose last
     * page never arrives is a broken API or a system being written to faster
     * than it can be read; either way, looping under the flow's advisory lock
     * (D34) is the worst available response.
     */
    private static final int MAX_API_REQUESTS_PER_CALL = 10_000;

    /**
     * The widest response this connector will ask sferaTasks for, and with it
     * the widest same-instant group it can enumerate at all.
     *
     * <p>A stated limit rather than an incidental one. Because this API offers
     * no tiebreak (D-SF6), the only way to read a group of records sharing one
     * change time is to receive it whole in a single response — so the width of
     * that group bounds both the request and the cursor that carries the
     * identities already handed out at it. Past this, both would grow without
     * anything stopping them: a group of 50,000 is a 700KB cursor rewritten
     * into {@code load_progress.page_cursor} on every page. The refusal names
     * the second and the count, which is what an operator needs; silently
     * handing out part of such a group is the one outcome that is not
     * available, since the rest could never be found again.
     */
    private static final int MAX_PAGE_SIZE_ASKED_FOR = 10_000;

    private final SferaTasksSettings settings;
    private final ExternalApiGuard guard;
    private final int pageSize;
    private final HttpClient http;

    /** The deployed connector: environment credentials, D19's default protections. */
    public static SferaTasksConnector create() {
        return using(SferaTasksSettings.fromEnvironment());
    }

    /**
     * The deployed connector over settings the deployment already read.
     *
     * <p>Same protections and same page size as {@link #create()}; the only
     * difference is where the two values came from, which is the deployment's
     * business and not this class's (N10).
     */
    public static SferaTasksConnector using(SferaTasksSettings settings) {
        return new SferaTasksConnector(
                settings, ExternalApiGuard.of(NAME, ExternalApiGuardSettings.DEFAULTS), DEFAULT_PAGE_SIZE);
    }

    public SferaTasksConnector(SferaTasksSettings settings, ExternalApiGuard guard, int pageSize) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.guard = Objects.requireNonNull(guard, "guard");
        if (pageSize < 1 || pageSize > MAX_PAGE_SIZE_ASKED_FOR) {
            throw new IllegalArgumentException(
                    "pageSize must be between 1 and " + MAX_PAGE_SIZE_ASKED_FOR + ": " + pageSize);
        }
        this.pageSize = pageSize;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    // ---------------------------------------------------------- declarations

    @Override
    public ConnectorCapabilities capabilities() {
        return ConnectorCapabilities.builder()
                .partialUpdate(PartialUpdateSupport.supported())
                // sferaTasks offers no tiebreak that can be requested: a second
                // sort key is ignored, `number` refuses ordering comparisons,
                // and an `id` filter answers 200 and matches nothing (D-SF6).
                // Declaring true would promise an ordering nothing delivers.
                .supportsIdCursorPagination(false)
                // sferaTasks does keep per-entity history and lists it
                // correctly — but reading a version returns the entity's
                // *current* state, whichever version is asked for (D-SF4). A
                // replay built on that computes empty patches and reports
                // success having moved nothing, which is worse than a method
                // that throws. So the two conditional methods stay at their
                // throwing defaults and the initial load creates each entity in
                // one write (D83, D84).
                .supportsRevisions(false)
                // Deletion is served — through `state`, in two steps (D-SF3).
                // What it does not buy is *detection*: a deleted entity is
                // absent from every read, so nothing may assume polling this
                // connector reveals one (D-SF11).
                .supportsDeletion(true)
                // sferaTasks stores a comment's text verbatim — markup sent
                // comes back byte for byte (measured) — and says nothing about
                // how its own web client renders it. PLAIN is what the API
                // shows; what a markdown-rendering client would do to text
                // arriving from a system that keeps HTML is a cost the module's
                // README names and no declaration here can remove (CMT-6).
                .commentTextFormat(CommentTextFormat.PLAIN)
                .build();
    }

    /**
     * One authenticated round trip to sferaTasks, and nothing else (SFERA-19,
     * CONN-22).
     *
     * <p>{@code /api/v1/users/current-user} answers with the owner of the very
     * token this connector sends: a catalogue, a listing or a particular task
     * would each be worse — a listing depends on a selection this method is not
     * given, and a task can be deleted, so its absence would read as an absence
     * of access.
     *
     * <p><b>The answer is read, not merely counted.</b> CONN-22 asks this
     * method to return normally only when the system answered <em>and accepted
     * the credentials</em>, and a {@code 2xx} on its own says the first of
     * those. This connector reads an empty body as an empty object
     * ({@code parse}), so a {@code 200} carrying nothing — what an SSO portal
     * or a reverse proxy in front of the instance answers, and what a future
     * endpoint answering blandly would — would otherwise report a flow ready
     * having never seen a user. The account named here is the only part of the
     * answer that says the token was accepted, so it is the part that is
     * checked; the identifier rather than the login, because it is what
     * sferaTasks identifies an account by and it is present on every account
     * ({@code login} is not the account's identity, and the recorded
     * answer shows an account whose {@code email} and {@code lastName} are
     * empty strings — emptiness is a legitimate answer for most of the rest).
     *
     * <p>The refusal is classified exactly as every other request's is
     * (SFERA-11): {@code 429} and {@code 5xx} transient, everything else not —
     * so a rejected token raises a plain {@link ConnectorException} that no
     * retry tier will chew on, and the check below raises the same kind for the
     * same reason. The bearer token appears in no message, here as everywhere
     * (D90, D91).
     */
    @Override
    public void checkAccess() {
        JsonNode account = getJson(CURRENT_USER_PATH);
        if (!account.hasNonNull(ACCOUNT_ID)) {
            throw new ConnectorException(
                    "sferaTasks answered " + CURRENT_USER_PATH + " without naming an account:"
                            + " the request was not authenticated as anybody, so the credential"
                            + " cannot be said to have been accepted");
        }
    }

    // ----------------------------------------------------------------- reads

    @Override
    public Page<ExternalEntity> listChanged(ScopeDescriptor scope, Instant since, Optional<PageCursor> cursor) {
        return enumerate(scope, since, cursor, SferaTasksConnector::entityOf);
    }

    @Override
    public Page<String> listIds(ScopeDescriptor scope, Optional<PageCursor> cursor) {
        // The same enumeration, projected. sferaTasks offers no ids-only
        // endpoint, so this costs what listChanged costs; what it saves is the
        // caller having to carry payloads it will not read.
        //
        // Projected through the identity check `listChanged` makes, not through
        // a bare `asText()`: a row served without a `number` would otherwise
        // fail this pass loudly and produce a phantom "" here, and this is the
        // surface a deletion reconciliation compares against `entity_pair`
        // (D14), where "" reads as a record no pair names.
        return enumerate(scope, Instant.EPOCH, cursor, SferaTasksConnector::numberOf);
    }

    @Override
    public Optional<ExternalEntity> get(String id) {
        JsonNode body = exchange("GET", ENTITIES_PATH + "/" + encode(id), null, NotFound.IS_EMPTY);
        // A deleted entity reads exactly like one that never existed: 404, and
        // absent from every listing too (D-SF11). "Gone" here is an absence,
        // never a readable entity carrying a deletion flag.
        return Optional.ofNullable(body).map(SferaTasksConnector::entityOf);
    }

    /**
     * One page of the ordered selection, read out of a <b>single</b> response
     * per attempt and stripped of whatever this cursor already handed out.
     *
     * <p>The query pushed down is the flow's selection, this connector's state
     * predicate and an inclusive watermark bound, composed with {@code and} —
     * which {@code sfera-dsl} does support. What is <em>not</em> pushed down is
     * the other half of a keyset predicate, because there is nothing to push:
     * {@code updateDate = T} matches nothing at all, since the wire value is the
     * stored one truncated to the second (D-SF14), and an {@code id} comparison
     * is accepted and matches nothing either (D-SF6). A connector built on the
     * published metadata would issue that predicate, receive an empty page and
     * report an exhausted side after zero records.
     *
     * <p><b>{@code page} is always 0, and that is the load-bearing part.</b> An
     * offset only addresses a stable order, and this API promises none inside
     * one change time — the fixture models that by returning each same-instant
     * group rotated on every listing, which is behaviour an API with no
     * requestable tiebreak is entitled to. Walking {@code page=0,1,2…} inside
     * one call is a separate request per page, so a group straddling a page
     * boundary can come back rotated between them: a record present in neither
     * slice the walk happened to read is then locked out for good once the
     * anchor moves past its second. It is the same silent, total loss as the
     * {@code last} flag this connector was rebuilt to fix, and it is invisible
     * — the side is reported exhausted.
     *
     * <p>So a group is never paged <em>through</em>; it is read <em>whole</em>.
     * Each attempt asks for one record more than a page, plus room for the
     * identities the cursor already names, and:
     *
     * <ul>
     *   <li>records below the response's last change time are complete — no
     *       record with a smaller change time can exist outside a prefix of an
     *       ascending listing — and are what gets handed out;</li>
     *   <li>the group <em>at</em> that last change time may be truncated, so
     *       none of it is handed out; it is read again from the next anchor;</li>
     *   <li>when the whole response is one such group, the request is widened
     *       and reissued until the group arrives whole ({@link
     *       #MAX_PAGE_SIZE_ASKED_FOR}), because there is no other way to read
     *       it without an order to page it by.</li>
     * </ul>
     *
     * <p>The cost is what it was: crossing a group spanning <em>k</em> pages
     * re-reads the group per page, O(k²/pageSize) fetches, made visible by the
     * warning below rather than merely slow.
     */
    private <T> Page<T> enumerate(
            ScopeDescriptor scope, Instant since, Optional<PageCursor> cursor, Function<JsonNode, T> project) {

        Optional<String> selection = selectionQueryOf(scope);
        Optional<SferaTasksCursor> anchor = cursor.map(SferaTasksCursor::decode);
        Instant from = anchor.map(SferaTasksCursor::filterFrom).orElse(since);
        // The group at the anchor is at least as wide as the identities the
        // cursor names, so asking for that much up front spares the widening
        // below from rediscovering the group's width on every resumption.
        int size = requestSizeFor(anchor.map(resumed -> resumed.handedOut().size()).orElse(0));

        for (int attempt = 0; attempt < MAX_API_REQUESTS_PER_CALL; attempt++) {
            JsonNode body = getJson(listingPath(selection, from, size));
            List<JsonNode> returned = contentOf(body);
            if (returned.isEmpty()) {
                // No `last` in this envelope, and an empty result omits
                // `content` altogether (D-SF5): nothing matches from here on.
                return Page.last(List.of());
            }
            Instant lastChangeTime = changeTimeOf(returned.get(returned.size() - 1));
            boolean whole = holdsEverythingMatching(body, returned.size(), size);
            List<JsonNode> complete = whole ? returned : changedBefore(lastChangeTime, returned);

            if (complete.isEmpty()) {
                LOG.warn("every one of the {} records sferaTasks served from {} shares the change time"
                                + " {}; widening the request to read that group whole, because this API"
                                + " offers no tiebreak to page it by", returned.size(), from, lastChangeTime);
                size = widenedFor(size, returned.size(), lastChangeTime);
                continue;
            }

            List<JsonNode> fresh = notYetHandedOut(anchor, complete);
            if (fresh.isEmpty()) {
                if (whole) {
                    return Page.last(List.of());
                }
                // Everything this response is sure of was handed out already.
                // Stepping the bound onto the group it stopped at is safe
                // precisely because `complete` is every record between `from`
                // and that group, and the cursor names identities below it.
                from = lastChangeTime;
                anchor = Optional.empty();
                size = requestSizeFor(0);
                continue;
            }
            if (whole && fresh.size() <= pageSize) {
                return Page.last(projected(fresh, project));
            }
            List<JsonNode> items = fresh.size() > pageSize ? fresh.subList(0, pageSize) : fresh;
            return Page.of(projected(items, project), cursorAfter(items, anchor).encode());
        }
        throw new ConnectorException(
                "sferaTasks did not reach the end of a listing within " + MAX_API_REQUESTS_PER_CALL
                        + " requests; refusing to keep the flow's lock walking it");
    }

    /**
     * Whether a response carries every record matching the query it answered —
     * the only basis on which a listing may be called exhausted.
     *
     * <p><b>Two signals, and both have to agree.</b> A page shorter than the
     * size asked for is the obvious one, and on its own it rests on an
     * assumption nothing in this change establishes: no recording ever asked
     * sferaTasks for more than {@code size=30}, while a deployment runs at
     * {@link #DEFAULT_PAGE_SIZE}. A deployment capping the parameter would
     * answer every request short, and this connector would report each side
     * fully read after one capped page — the same silent one-page-and-stop the
     * {@code last} flag caused, reached by a different route. {@code
     * totalElements} is the count sferaTasks itself put on the query, so it
     * sees a cap that the returned count alone cannot. Where the two disagree
     * the walk continues, which errs toward a record read twice (idempotent,
     * D4) rather than one never read (D119).
     */
    private static boolean holdsEverythingMatching(JsonNode body, int returned, int requested) {
        return returned < requested && returned >= body.path(TOTAL_ELEMENTS).asInt(returned);
    }

    /** The records a response is known to carry in full: everything below its last change time. */
    private static List<JsonNode> changedBefore(Instant changeTime, List<JsonNode> returned) {
        return returned.stream().filter(entity -> changeTimeOf(entity).isBefore(changeTime)).toList();
    }

    private static List<JsonNode> notYetHandedOut(Optional<SferaTasksCursor> anchor, List<JsonNode> records) {
        if (anchor.isEmpty()) {
            return records;
        }
        SferaTasksCursor resumed = anchor.get();
        return records.stream()
                .filter(entity -> !resumed.alreadyHandedOut(changeTimeOf(entity), numberOf(entity)))
                .toList();
    }

    private int requestSizeFor(int identitiesAlreadyHandedOut) {
        // One more than a page, because that extra record is what separates
        // "this is the last page" from "the next one starts here".
        return pageSize + 1 + identitiesAlreadyHandedOut;
    }

    /**
     * A wider request for a change-time group that did not fit in the last one,
     * or a refusal naming the group that cannot be read at all.
     *
     * <p>Two ways this stops. sferaTasks answering <em>fewer</em> records than
     * asked for while reporting more that match is a deployment capping the
     * page size: widening the request cannot help, and no part of the group may
     * be handed out, since the rest could never be found again. And a group
     * wider than {@link #MAX_PAGE_SIZE_ASKED_FOR} is past what this connector
     * will pull into one response or carry in one cursor.
     */
    private static int widenedFor(int size, int returned, Instant changeTime) {
        if (returned < size) {
            throw new ConnectorException(
                    "sferaTasks answered " + returned + " records to a request for " + size + ", all of"
                            + " them changed at " + changeTime + ", and reports more matching the same"
                            + " query: this deployment caps the page size below a group that has to be"
                            + " read whole. There is no tiebreak to page such a group by (D-SF6), and"
                            + " handing out part of it would lose the rest for good");
        }
        if (size >= MAX_PAGE_SIZE_ASKED_FOR) {
            throw new ConnectorException(
                    "more than " + MAX_PAGE_SIZE_ASKED_FOR + " sferaTasks entities share the change time "
                            + changeTime + ". Such a group has to be read in one response, because this"
                            + " API offers no tiebreak to page it by (D-SF6), and this connector refuses"
                            + " both a response and a page cursor that large");
        }
        return Math.min(size * 2, MAX_PAGE_SIZE_ASKED_FOR);
    }

    private static <T> List<T> projected(List<JsonNode> records, Function<JsonNode, T> project) {
        return records.stream().map(project).toList();
    }

    /**
     * The cursor to resume from: the change time of the last record handed out,
     * and every identity handed out at that change time — this call's, plus the
     * incoming cursor's when the anchor has not moved.
     *
     * <p>Carrying the previous set forward is what makes a same-instant group
     * wider than one page terminate. Dropping it would re-hand the same prefix
     * on every call, and the walk would never leave that second.
     */
    private static SferaTasksCursor cursorAfter(List<JsonNode> items, Optional<SferaTasksCursor> previous) {
        Instant anchor = changeTimeOf(items.get(items.size() - 1));
        Set<String> handedOut = new LinkedHashSet<>();
        previous.filter(cursor -> cursor.filterFrom().equals(anchor))
                .ifPresent(cursor -> handedOut.addAll(cursor.handedOut()));
        for (JsonNode entity : items) {
            if (changeTimeOf(entity).equals(anchor)) {
                handedOut.add(numberOf(entity));
            }
        }
        return new SferaTasksCursor(anchor, handedOut);
    }

    /**
     * The selection's own predicate, read from the one key this connector
     * serves (D-SF13).
     *
     * <p>A selection reaches a connector as a JSON <em>object</em> — the section
     * schema allows nothing else — so this connector reads its QL out of a named
     * key rather than from a bare string. An empty object means the whole side
     * and adds no conjunct; it is what every flow handed this connector before
     * selections could be written, and what a side declaring none still gets.
     * A key this connector does not know is <b>rejected by name, never
     * ignored</b>: an ignored key is a selection whose author believes it is in
     * force while the whole side is read (D98).
     */
    private static Optional<String> selectionQueryOf(ScopeDescriptor scope) {
        JsonNode declared = scope.asJson();
        List<String> unknown = new ArrayList<>();
        declared.fieldNames().forEachRemaining(name -> {
            if (!SELECTION_QUERY.equals(name)) {
                unknown.add(name);
            }
        });
        if (!unknown.isEmpty()) {
            throw new ConnectorException(
                    "The sferaTasks connector serves the selection setting '" + SELECTION_QUERY + "' and"
                            + " cannot honour " + unknown + "; listing everything instead would sync"
                            + " entities the flow never selected (D98)");
        }
        if (!declared.has(SELECTION_QUERY)) {
            return Optional.empty();
        }
        JsonNode query = declared.get(SELECTION_QUERY);
        if (!query.isTextual() || query.asText().isBlank()) {
            throw new ConnectorException(
                    "The sferaTasks selection setting '" + SELECTION_QUERY + "' must be a non-empty"
                            + " sfera-dsl predicate, was: " + query.getNodeType());
        }
        return Optional.of(query.asText());
    }

    /**
     * The listing request: the composed query, ascending change time, and one
     * response of the size the walk asked for.
     *
     * <p>One sort key, because a second one is accepted and ignored (D-SF6), and
     * nothing anywhere filters or orders on {@code id}: that predicate is
     * accepted, answers {@code 200} and matches nothing, which would report an
     * exhausted side after zero records.
     *
     * <p><b>The declared selection is parenthesized</b>, because {@code or} is a
     * real {@code sfera-dsl} operator and a raw conjunct binds {@code and} to
     * its last disjunct alone. A flow declaring
     * {@code type = "task" or type = "defect"} would otherwise emit a query
     * meaning {@code type="task" OR (type="defect" AND state IN (…) AND
     * updateDate >= T)}: the watermark bound dropped for the whole {@code task}
     * branch, every task in the system re-read on every poll, and the walk
     * running over a listing nothing narrowed. Grouping is evidenced rather than
     * assumed — {@code recorded/watermark/naive-keyset-or-branch-adds-nothing.json}
     * issues a parenthesized disjunction and is answered {@code 200}.
     */
    private String listingPath(Optional<String> selection, Instant from, int size) {
        List<String> conjuncts = new ArrayList<>();
        selection.ifPresent(query -> conjuncts.add("(" + query + ")"));
        conjuncts.add(LISTED_STATES_PREDICATE);
        // Inclusive, and never an equality: the wire value is the stored one
        // truncated to the second, so `= T` built from this API's own answer
        // matches nothing (D-SF14). `>=` is correct whether or not the stored
        // value happens to carry a fraction.
        conjuncts.add(UPDATE_DATE + " >= \"" + wireInstant(from) + "\"");

        return ENTITIES_PATH
                + "?query=" + encode(String.join(" and ", conjuncts))
                + "&sort=" + encode(UPDATE_DATE + ",asc")
                // Always the first page. An offset addresses a stable order and
                // this API promises none inside a change time (D-SF6); the walk
                // moves by the anchor instead.
                + "&page=0"
                + "&size=" + size;
    }

    /**
     * {@code state in ("…","…")} over the states a listing subscribes to.
     *
     * <p>An empty list is refused rather than emitted. {@code state in ()} is a
     * syntactically valid predicate that matches nothing at all, so an edit
     * emptying {@link #LISTED_STATES} would turn every listing into an empty
     * one — reported as an exhausted side, with nothing raising. Given what
     * that predicate is for (D-SF3), failing at class initialization is the
     * right direction to fail in.
     */
    private static String statePredicateOf(List<String> states) {
        if (states.isEmpty()) {
            throw new IllegalStateException(
                    "a listing has to name the states it subscribes to; `state in ()` matches nothing"
                            + " and would report every side exhausted after zero records (D-SF3)");
        }
        return STATE + " in ("
                + states.stream().map(state -> '"' + state + '"').collect(Collectors.joining(","))
                + ")";
    }

    /** The precision this API speaks in. Truncating down widens the window, which is the safe direction. */
    private static String wireInstant(Instant instant) {
        return instant.truncatedTo(ChronoUnit.SECONDS).toString();
    }

    /** A response's records, in the order it served them; an empty result omits {@code content} (D-SF5). */
    private static List<JsonNode> contentOf(JsonNode body) {
        JsonNode content = body.path(CONTENT);
        if (!content.isArray()) {
            return List.of();
        }
        List<JsonNode> records = new ArrayList<>(content.size());
        content.forEach(records::add);
        return records;
    }

    /**
     * The identity sferaTasks knows an entity by, refused when the payload does
     * not carry one.
     *
     * <p>Every read path goes through this, so a row served without a
     * {@code number} fails the same way whether the caller wanted the entity or
     * only its id.
     */
    private static String numberOf(JsonNode entity) {
        JsonNode number = entity.get(NUMBER);
        if (number == null || number.asText().isBlank()) {
            throw new ConnectorException("sferaTasks served an entity with no " + NUMBER);
        }
        return number.asText();
    }

    private static ExternalEntity entityOf(JsonNode entity) {
        String number = numberOf(entity);
        // The payload keeps everything, identity and change time included: they
        // are lifted into the contract, not taken out of the record, so a flow
        // may still map them like any other field (D104). That includes the five
        // interface affordances, which a flow must not map (SFERA-14) but which
        // this connector has no business removing.
        //
        // `deleted` is always false, and cannot be otherwise: a deleted entity
        // is absent from every read this API serves (D-SF11).
        return new ExternalEntity(number, changeTimeOf(entity), false, entity);
    }

    private static Instant changeTimeOf(JsonNode entity) {
        JsonNode value = entity.get(UPDATE_DATE);
        if (value == null || !value.isTextual()) {
            throw new ConnectorException("sferaTasks served an entity with no " + UPDATE_DATE
                    + "; the watermark is driven off it, so an entity without one cannot be synchronized");
        }
        try {
            return Instant.parse(value.asText());
        } catch (DateTimeParseException e) {
            throw new ConnectorException("sferaTasks served an unreadable " + UPDATE_DATE, e);
        }
    }

    // ---------------------------------------------------------------- writes

    /**
     * Submits the resolved draft and returns the {@code number} sferaTasks
     * assigned.
     *
     * <p>Flat, as observed: a custom field is written beside a system one, at
     * the top level, with no routing table and no schema lookup (D-SF7).
     *
     * <p>Nothing is added to the body. sferaTasks requires four fields on
     * creation and refuses each absence with its own message; those refusals
     * travel back to the caller unchanged, so a flow whose mapping is missing
     * one learns which (D-SF16). The draft's {@code type} is the flow's own
     * label for a selection and is deliberately not sent — it is not a
     * sferaTasks type code, and substituting it would file every synchronized
     * record under one type ({@code flow-selection}).
     *
     * <p>A response with no usable identity raises rather than returning: the
     * core records that id onto the reserved pair the instant this returns, and
     * a creation whose id never arrives is an entity nothing names.
     */
    @Override
    public String create(EntityDraft draft) {
        ObjectNode body = MAPPER.createObjectNode();
        draft.values().forEach(value -> body.set(value.nativeField(), value.nativeValue()));

        // The one request whose 400 is named rather than left plain: sferaTasks
        // answers a creation it did not take with 400 and writes nothing
        // (recorded/write/create-*-400.json), and only this connector saw that
        // answer (SFERA-23, CONN-26). Past this line — a 2xx without a number —
        // the record may be there, and the refusal stays unnamed.
        JsonNode created = guard.call(() -> call("POST", ENTITIES_PATH, body, NotFound.IS_A_FAILURE, true));
        JsonNode number = created.get(NUMBER);
        if (number == null || !number.isValueNode() || number.asText().isBlank()) {
            throw new ConnectorException(
                    "sferaTasks accepted a creation but answered without a " + NUMBER + ", so the created"
                            + " entity cannot be recorded onto its pair");
        }
        return number.asText();
    }

    @Override
    public void update(String id, EntityPatch patch) {
        // One applier per update, because the link read it memoizes belongs to
        // this patch and to nothing else. A shared instance is a node-lifetime
        // cache of another system's state, which the change's own design
        // rejected: sferaTasks writes the mirror of a link itself, so anything
        // remembered past the call is wrong by the next record.
        new Patches().apply(id, patch);
    }

    /**
     * The {@code supportsPartialUpdate: true} write path (D108): one PATCH per
     * changed field, carrying that field alone, with no read of the entity
     * first.
     *
     * <p>Per field rather than one merged body because sferaTasks' PATCH is
     * per-field and the contract preserves the core's ordering — a connector
     * whose API needs one call before another can rely on it. Either way the
     * prohibition that matters holds: no request ever carries a field the patch
     * did not name (D99).
     */
    private final class Patches extends PartialUpdateApplier {

        /**
         * What this update read of a link field, by native field name — and
         * kept current by its own writes.
         *
         * <p>The read belongs to the <b>native field</b> and not to the change.
         * Two canonical fields legitimately address one native field —
         * {@code duplicateTasks} and {@code relatedTasks} both write to
         * {@code relations} in {@code config/flows/sfera-tfs-monorepo} — and
         * the core hands those over as two changes (D117); a read per change
         * costs two requests where one answers, under the flow's advisory lock
         * and on every record of a backfill, and has the second change judge
         * against a record the first write has already moved.
         *
         * <p>Kept current rather than re-read, and it has to be: what this
         * update just appended is on the record, and offering it again is
         * refused together with the whole patch.
         */
        private final Map<String, List<JsonNode>> readLinks = new HashMap<>();

        @Override
        protected void applyValue(String entityId, CanonFieldChange.ResolvedValue value) {
            ObjectNode body = MAPPER.createObjectNode();
            body.set(value.nativeField(), value.nativeValue());
            try {
                exchange("PATCH", ENTITIES_PATH + "/" + encode(entityId), body, NotFound.IS_AN_ABSENT_TARGET);
            } catch (ConnectorException refusal) {
                throw refusalOfTheFieldSent(value.nativeField(), refusal);
            }
        }

        /**
         * A {@code 400} naming the one field this request carried is a refusal
         * of that field (D70, {@code FIELD_MISSING}), and is raised as one so
         * the core files it against the pair and the cycle goes on (APL-9,
         * #90). Unclassified, it raised no incident at all and failed the whole
         * poll tick, every tick, for every record of the flow.
         *
         * <p>Read out of sferaTasks' own wording — «Пользовательское поле с
         * кодом 'X' не привязано к сущности с кодом 'Y'», recorded as
         * {@code write/patch-unknown-field-400.json} — and only where the field
         * it names is the one this PATCH sent. SFERA-12 bans the text as a
         * signal where misreading it reports a deletion done; here a reworded
         * or relocalized message falls back to the unclassified refusal this
         * was before, never to a wrong field. An incident naming a field the
         * mapping got right would send the analyst to edit it.
         */
        private static RuntimeException refusalOfTheFieldSent(String nativeField, ConnectorException refusal) {
            if (refusal.getClass() != ConnectorException.class) {
                return refusal;
            }
            Matcher named = UNBOUND_FIELD.matcher(refusal.getMessage());
            if (named.find() && named.group(1).equals(nativeField)) {
                return new FieldRefusedException(nativeField, refusal.getMessage());
            }
            return refusal;
        }

        /**
         * A many-cardinality link change as sferaTasks takes it: a <b>top-level
         * list</b> of the elements to add, which the system appends to what the
         * entity already holds (SFERA-22.1).
         *
         * <p>Not the {@code {add, remove}} wrapper the D117 delta falls into
         * naturally — measured against the running system, that shape is taken
         * by nothing here: a list of identifiers inside it and a list of objects
         * inside it are both refused {@code 400}, while the bare list is
         * accepted. The delta is still the core's; only the body differs.
         *
         * <p>Each element goes out as the flow's write expression produced it
         * (D104). A process link's type rides inside the element, and the
         * connector neither supplies one, nor derives one from the native field
         * name, nor checks it against the system's relation-type catalogue: an
         * unknown type is refused by sferaTasks itself, and that refusal is a
         * message about the flow's configuration rather than about this module
         * (SFERA-22.2).
         */
        @Override
        protected void applyLinkSet(String entityId, CanonFieldChange.LinkSetChange links) {
            carryingLinkField(links.nativeField(), () -> carry(entityId, links));
        }

        private void carry(String entityId, CanonFieldChange.LinkSetChange links) {
            List<JsonNode> held = held(entityId, links.nativeField());

            // Removals first. Where one change drops a target and adds it back
            // under another type, the reverse order would offer sferaTasks a
            // link it still holds and be refused; this order never has a step
            // arguing with another.
            for (JsonNode removal : links.removed()) {
                held.stream().filter(element -> sameLink(element, removal)).findFirst().ifPresent(element -> {
                    detach(entityId, links.nativeField(), element);
                    held.remove(element);
                });
                // A link the read does not show is already off the entity, which
                // is the postcondition asked for, reached (D4). Hunting it with
                // a second request would answer a question nothing asked.
            }

            ArrayNode elements = MAPPER.createArrayNode();
            List<JsonNode> appended = new ArrayList<>();
            for (JsonNode addition : links.added()) {
                if (held.stream().noneMatch(element -> sameLink(element, addition))) {
                    elements.add(addition);
                    appended.add(addition);
                }
            }
            if (elements.isEmpty()) {
                // Nothing left to send. An empty list clears nothing here and
                // only moves `updateDate`, which the next poll would read as
                // somebody's edit — the same reason one is never sent for
                // comments (SFERA-21).
                return;
            }

            ObjectNode body = MAPPER.createObjectNode();
            body.set(links.nativeField(), elements);
            // `callOnce`, because this body is *appended* rather than merged:
            // the `{add, remove}` shape it replaced had set semantics and
            // survived a blind repeat, a list does not. A repeat writes a
            // second child where `children` tolerates one, and is refused
            // «Такая связь уже существует» where `relations` does not — a
            // permanent failure over a write that in fact went through.
            //
            // What settles the lost answer is not a second request but the read
            // above: the next tick reads the field, finds the element there and
            // does not offer it again. That is what `create` still lacks and
            // why it is the one write of this surface left open (CMT-9's shape,
            // LINK-29.2's from the other side).
            exchangeOnce("PATCH", ENTITIES_PATH + "/" + encode(entityId), body,
                    NotFound.IS_AN_ABSENT_TARGET);
            held.addAll(appended);
        }

        /**
         * The link field's current elements, read once per update and kept
         * current by this update's own writes.
         */
        private List<JsonNode> held(String entityId, String nativeField) {
            return readLinks.computeIfAbsent(
                    entityId + '\u0000' + nativeField, key -> currentLinks(entityId, nativeField));
        }
    }

    /**
     * {@code GET …/attributes/{field}} — the link field's own subresource, and
     * the one read this connector makes before a write (SFERA-7).
     *
     * <p>The subresource rather than the entity, which is both cheaper and what
     * keeps the ban as narrow as it can be: no scalar write, no creation and no
     * comment write reads anything at all, and nothing outside a link write
     * reads a link field. The one other read before a write is the attachment
     * path's, which predates this and is required by SFERA-20 — an element sent
     * alone onto an entity holding two replaces them, so the full set has to be
     * read first. Two exceptions, each forced by the system and neither
     * licensing the other.
     *
     * <p>It answers two questions at once, and sferaTasks leaves no other way
     * to answer either: what must not be sent, because a repeat is refused
     * together with the whole patch, and what a removal is addressed by, since
     * the identifier the system removes a link with is not in the canonical
     * value.
     */
    private List<JsonNode> currentLinks(String entityId, String nativeField) {
        JsonNode body;
        try {
            body = exchange(
                    "GET", ENTITIES_PATH + "/" + encode(entityId) + "/attributes/" + encode(nativeField),
                    null, NotFound.IS_AN_ABSENT_TARGET);
        } catch (TargetMissingException e) {
            throw absentRecordOrRefusedField(entityId, nativeField, e);
        }
        List<JsonNode> current = new ArrayList<>();
        body.path(nativeField).forEach(current::add);
        return current;
    }

    /**
     * What a 404 on that read actually means — settled by one addressed read of
     * the record, never by the path it arrived on.
     *
     * <p>Two things can be missing behind one status, and the path names both:
     * the record, and <b>a field name out of the flow's document</b> — the one
     * value on that path written by hand, and so the one that can be wrong.
     * Left as {@code exchange} classified it, the refusal would also name the
     * <em>field</em> as the missing record, since the identifier is taken from
     * the path's last segment: CONN-23 is a signal the core turns into one
     * addressed reconciliation of the pair it names, and of a record called
     * {@code children} it could reconcile nothing. That much the comment read
     * already fixes by renaming (its field name is a constant of this module,
     * so there is nothing else it could be).
     *
     * <p>Renaming alone is not enough here. A healthy record whose field is
     * misspelt would be signalled as gone on every tick, for ever, and nothing
     * could close it — the record is there, the reconciliation says so, and the
     * next tick starts again. So the record is asked, which settles it without
     * assuming anything about what this system answers for a name it does not
     * have: <b>if the record answers, the record is not missing</b>. One extra
     * request, on a path that has already failed.
     *
     * <p>What is left is classified as a refusal of the field (D70), so the
     * core files it against the <b>pair</b> and names what to correct, rather
     * than against the flow with no pair at all (OPS-3, APL-9).
     */
    private RuntimeException absentRecordOrRefusedField(
            String entityId, String nativeField, TargetMissingException refusal) {

        if (exchange("GET", ENTITIES_PATH + "/" + encode(entityId), null, NotFound.IS_EMPTY) == null) {
            return new TargetMissingException(entityId, refusal.getMessage(), refusal);
        }
        return new FieldRefusedException(nativeField,
                "sferaTasks has no subresource for link field '" + nativeField + "' on entity "
                        + entityId + ", which is there: " + refusal.getMessage());
    }

    /**
     * {@code DELETE …/attributes/{field}/{address}} — the one way an element
     * leaves a link field here: an empty list clears nothing, and a list
     * without the element merely appends the rest.
     *
     * <p><b>The address is derived from what was read, not from the field's
     * name.</b> An element that came back as an object carrying an identifier
     * of its own is addressed by it — a process link's {@code relationId} —
     * and one that came back as a bare identifier is addressed by itself, which
     * is how a child is removed. That is a structural rule about the element in
     * hand; a table mapping a native field name to a way of addressing it would
     * be knowledge about the external system's field semantics, which a
     * structural adapter does not hold (D104).
     */
    private void detach(String entityId, String nativeField, JsonNode element) {
        JsonNode ownId = element.isObject() ? element.get(RELATION_ID) : null;
        String address = ownId != null && !ownId.isNull() ? ownId.asText() : null;
        if (address == null && element.isObject()) {
            throw new ConnectorException("sferaTasks returned an element of link field '" + nativeField
                    + "' with no " + RELATION_ID + ", so there is nothing to address its removal by");
        }
        if (address == null) {
            address = element.asText();
        }
        String path = ENTITIES_PATH + "/" + encode(entityId) + "/attributes/" + encode(nativeField)
                + "/" + encode(address);
        // A 404 is the postcondition reached, not a refusal: the link is not
        // there, which is what the removal asked for (D4) — the same reading
        // `delete` gives one, and the same reason a link the read did not show
        // is passed over rather than hunted for. It would also be named after
        // the path's last segment, which here is the address: a signal about a
        // record called `1` is one CONN-23's reader could do nothing with.
        exchange("DELETE", path, null, NotFound.IS_EMPTY);
    }

    /**
     * Whether a held element is the link a change names: it is, when it agrees
     * with that element on <b>every key the change declared</b>.
     *
     * <p>On the <b>pair</b> of type and target rather than on the target alone,
     * because one target is legitimately linked under several types at once and
     * matching on the target would drop the second link silently. Expressed as
     * "the keys the change declared" rather than as those two names, because
     * the connector holds no shape of this system's elements — and rather than
     * as "everything apart from {@code relationId}", which is the same claim
     * made about a <em>closed</em> set of keys the system adds. That set is not
     * closed: the schema sferaTasks publishes for {@code relations} declares
     * {@code properties} beside {@code relationId}, omitted only while it is
     * empty. Against a held element carrying one, "everything apart from the
     * identifier" matches nothing — and both halves of this comparison fail at
     * once, one of them in silence. The repeat is offered and refused together
     * with the whole patch, every cycle; and the removal finds no element,
     * issues no request, returns normally, and has the core record a link as
     * taken off that is still on the record.
     *
     * <p>A change's element comes from the flow's write expression, so what it
     * declares is exactly what identifies the link, and whatever the system put
     * beside it is not this connector's business to enumerate.
     */
    private static boolean sameLink(JsonNode held, JsonNode wanted) {
        if (!wanted.isObject() || !held.isObject() || wanted.isEmpty()) {
            // A bare identifier — a child — and the degenerate object a write
            // expression should never produce: nothing is declared there, so
            // "agrees on everything declared" would match every held element.
            return held.equals(wanted);
        }
        for (Map.Entry<String, JsonNode> declared : wanted.properties()) {
            if (!declared.getValue().equals(held.path(declared.getKey()))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Names the link field on a refusal, and leaves every classified failure
     * exactly as it was (SFERA-22.5).
     *
     * <p>sferaTasks words a link refusal about the link — «Такая связь уже
     * существует», «Тип связи не существует» — and never about the field it
     * was written to, so the refusal would reach the core naming no field at
     * all. Swallowed instead, it would report links as carried that were never
     * written, and they would stay unwritten for ever.
     *
     * <p>It covers the read as well as the writes, because the read is part of
     * carrying this field rather than a step beside it: a refusal there is
     * about the same field and reaches an operator with the same question.
     *
     * <p><b>Only the unclassified refusal is wrapped</b>, and that is asked as
     * an identity rather than as a list of the classified ones. A list is a
     * claim that every classification is named in it, and it goes stale the
     * moment one is added — silently, because the new one then arrives at the
     * core as an ordinary permanent failure. {@code FieldRefusedException} was
     * already outside such a list and is exactly what that costs: a refusal the
     * core files against the <b>pair</b> (APL-9) becomes one filed at the level
     * of the flow with {@code pairId == null} (OPS-3), which at a declared
     * threshold stops the flow over one field of one record (OPS-11.3).
     */
    private static void carryingLinkField(String nativeField, Runnable carry) {
        try {
            carry.run();
        } catch (ConnectorException e) {
            if (e.getClass() != ConnectorException.class) {
                throw e;
            }
            throw new ConnectorException(
                    "sferaTasks refused the write of link field '" + nativeField + "': " + e.getMessage(), e);
        }
    }

    // -------------------------------------------------------------- deletion

    /**
     * Deletes by walking the lifecycle sferaTasks requires: {@code Archived},
     * then {@code Deleted} (D-SF3).
     *
     * <p>Two steps, not one. A direct {@code Normal → Deleted} patch is refused
     * — {@code 400 "cannot be deleted unless it is archived"} — and the order
     * had to be established against the running system: a list of permitted
     * values says nothing about the transitions permitted between them.
     *
     * <p><b>Idempotence (D4) comes from the order of the steps, not from
     * reading the refusals.</b> Both steps refuse a repeat, and differently:
     * archiving something already archived answers {@code 400}, deleting
     * something already deleted answers {@code 404}. So:
     *
     * <ul>
     *   <li>a <b>404 on either step</b> ends the deletion successfully — the
     *       postcondition D4 asks for already holds — and the remaining step is
     *       not attempted;</li>
     *   <li>a <b>400 on the archive step</b> is an uncertainty, resolved by the
     *       step after it: the delete is attempted anyway, and its success means
     *       the entity was already archived while its failure means the
     *       transition really is not permitted — which fails, naming both
     *       refusals.</li>
     * </ul>
     *
     * <p>Matching on the refusal text would separate those two cases too, and it
     * is exactly what must not be done: {@code "уже архивирована"} and
     * {@code "cannot be deleted unless it is archived"} are another system's
     * strings, changing with its version and its locale, while their status
     * codes are identical. The outcome of the next step is the same signal,
     * owned by the contract rather than by the prose.
     *
     * <p>This makes an <b>interrupted deletion recoverable</b>: a crash between
     * the steps leaves the entity archived — that is, alive and visible to
     * listings — and a retried delete carries it the rest of the way.
     *
     * <p><b>A blip is not a refusal, and neither step downgrades one into
     * one.</b> {@link TransientConnectorException} is a {@link
     * ConnectorException}, so catching the supertype here would collect a 503
     * or a dropped connection on the archive step as though sferaTasks had
     * turned the transition down: the delete step would then be issued against
     * an entity still {@code Normal}, be refused {@code 400 "cannot be deleted
     * unless it is archived"}, and the two would be reported together as a
     * permanent failure naming a cause that never happened. D35's retry tiers
     * key on the classification, so a network blip would permanently fail a
     * deletion that a retry would have carried through. Both steps therefore
     * let a transient failure past unchanged, and the combining branch below
     * does the same.
     */
    @Override
    public void delete(String id) {
        Optional<ConnectorException> archiveRefusal;
        try {
            if (patchState(id, ARCHIVED) == Outcome.GONE) {
                return;
            }
            archiveRefusal = Optional.empty();
        } catch (TransientConnectorException e) {
            throw e;
        } catch (ConnectorException e) {
            archiveRefusal = Optional.of(e);
        }

        try {
            patchState(id, DELETED);
        } catch (TransientConnectorException e) {
            throw e;
        } catch (ConnectorException e) {
            if (archiveRefusal.isEmpty()) {
                throw e;
            }
            throw new ConnectorException(
                    "sferaTasks refused both steps of deleting " + id + ": archiving answered \""
                            + archiveRefusal.get().getMessage() + "\" and deleting answered \""
                            + e.getMessage() + "\", so the entity is in neither state the deletion needs",
                    e);
        }
    }

    private enum Outcome {
        /** The state was set, or was already the one asked for. */
        APPLIED,
        /** sferaTasks no longer holds the entity: the postcondition already holds. */
        GONE
    }

    private Outcome patchState(String id, String state) {
        ObjectNode body = MAPPER.createObjectNode().put(STATE, state);
        JsonNode answered = exchange("PATCH", ENTITIES_PATH + "/" + encode(id), body, NotFound.IS_EMPTY);
        return answered == null ? Outcome.GONE : Outcome.APPLIED;
    }

    // ----------------------------------------------------------- attachments

    /**
     * The bytes behind one {@code storageId} (SFERA-20.1, CONN-24).
     *
     * <p>Addressed by the blob's own identifier and by no entity: the blob
     * belongs to the instance's attachment store, and the same {@code
     * storageId} may be attached to several entities.
     *
     * <p>The stream is not buffered here: a transfer spills it to the node's
     * own disk (LINK-29) and a connector that read it into the heap first would
     * make the size limit meaningless. The real length arrives as {@code
     * Content-Length} and only together with the body — sferaTasks offers no
     * request that answers "how big is this" — which is why
     * {@link AttachmentContent} carries it and {@link AttachmentRef#sizeBytes()}
     * does not.
     */
    @Override
    public AttachmentContent downloadAttachment(String attachmentId) {
        return blob(ATTACHMENTS_PATH + "/" + encode(attachmentId));
    }

    /**
     * Two steps, as the API offers them: the bytes go to the attachment store
     * and come back as a {@code storageId} with the metadata sferaTasks keeps
     * for it, and a patch of the entity attaches that element (SFERA-20.1).
     *
     * <p>What the patch carries is read off {@code recorded/attachments/}, not
     * off the published schema — {@code VmUpdateEntity} does not declare
     * {@code attachments} at all. <b>An element needs its metadata</b>: a
     * {@code storageId} alone is refused, {@code name} and {@code size} being
     * {@code NOT NULL} in the instance's own table. And <b>the list is not
     * reliably appended</b>: one element onto an entity holding one is added,
     * one element onto an entity holding two replaces them. So the patch
     * carries the set the entity holds <em>plus</em> the new element — the one
     * form recorded to leave exactly what was sent (SFERA-20.5).
     *
     * <p><b>That is a read-modify-write, and its window is real.</b> An
     * attachment someone adds to the entity between the read and the patch is
     * detached by it — the bytes stay in the store, the attachment is gone from
     * the entity, and sferaTasks offers no precondition to guard the write
     * with. The read is therefore taken <em>after</em> the upload, so the
     * window is two requests long rather than an upload long; it cannot be
     * closed from this side, and the module's README says so.
     *
     * <p>A <b>fresh random {@code storageId} is issued per upload</b>, so the
     * same bytes uploaded twice are two blobs and identity has to be the
     * content hash (D17). The declared {@code size} of an attachment is
     * <b>kilobytes</b>, {@code 0} for a 26-byte file, so {@link
     * AttachmentRef#sizeBytes()} is {@code -1} rather than a number sferaTasks
     * never measured (CONN-24.2) — it is sent back to sferaTasks as sferaTasks
     * answered it, and never read as a length here.
     *
     * <p>Whether the blob exists is not checked before attaching: a {@code
     * storageId} this system does not hold is accepted with {@code 200} and the
     * breakage shows only on a download, so a check would be a second round
     * trip per upload against a case this order cannot produce. A dangling
     * reference created by somebody else is found by the transfer and raised as
     * an incident (LINK-30.2) — and is carried along in the set like any other
     * element, because dropping it here would be this connector detaching what
     * it did not attach.
     */
    @Override
    public AttachmentRef uploadAttachment(String entityId, AttachmentUpload upload) {
        JsonNode stored = multipart(ATTACHMENTS_PATH + "/upload", upload);
        String storageId = stored.path(STORAGE_ID).asText(null);
        if (storageId == null || storageId.isBlank()) {
            throw new ConnectorException(
                    "sferaTasks accepted an attachment upload and answered without a " + STORAGE_ID
                            + ", so there is nothing to attach to entity " + entityId);
        }
        String path = ENTITIES_PATH + "/" + encode(entityId);
        JsonNode entity = exchange("GET", path, null, NotFound.IS_AN_ABSENT_TARGET);

        ArrayNode set = MAPPER.createArrayNode();
        for (JsonNode held : entity.path(ATTACHMENTS_FIELD)) {
            if (!storageId.equals(held.path(STORAGE_ID).asText())) {
                set.add(attachmentElement(held));
            }
        }
        set.add(attachmentElement(stored));
        ObjectNode body = MAPPER.createObjectNode();
        body.set(ATTACHMENTS_FIELD, set);
        exchange("PATCH", path, body, NotFound.IS_AN_ABSENT_TARGET);
        return new AttachmentRef(storageId, upload.fileName(), upload.contentType(), -1, null);
    }

    /**
     * One element of an attach patch: the four columns sferaTasks keeps, out of
     * either the upload's answer or an element a read served — the latter also
     * carries {@code id}, {@code createDate} and a {@code createdBy} object,
     * none of which an attach was ever recorded sending.
     */
    private static ObjectNode attachmentElement(JsonNode source) {
        ObjectNode element = MAPPER.createObjectNode();
        for (String column : ATTACHMENT_COLUMNS) {
            if (source.has(column)) {
                element.set(column, source.get(column).deepCopy());
            }
        }
        return element;
    }

    // -------------------------------------------------------------- comments

    /**
     * Out of the payload the caller already read, and with no call of its own
     * (CONN-25.1, SFERA-21).
     *
     * <p>The two shapes are not a nicety: the <b>paged projection carries no
     * {@code comments} key at all</b> while a single read carries the array
     * (measured — the listing does carry {@code attachments}). So a record
     * delivered by a poll answers {@link CommentPresence#UNKNOWN} and a record
     * read by identifier answers positively. {@code NONE} off a listing would
     * take every record of this side out of the comment job for good, and say
     * nothing about it.
     */
    @Override
    public CommentPresence commentPresence(ExternalEntity entity) {
        JsonNode comments = entity.nativePayload().get(COMMENTS_FIELD);
        if (comments == null || !comments.isArray()) {
            return CommentPresence.UNKNOWN;
        }
        return comments.isEmpty() ? CommentPresence.NONE : CommentPresence.PRESENT;
    }

    /**
     * {@code GET …/attributes/comments} (CMT-6).
     *
     * <p>The attribute rather than the whole entity: the array is the same one
     * a single read carries, and this is the smaller answer. A 404 is the named
     * refusal of CONN-23 and never an empty list — read as «this record has no
     * comments», a record that is simply gone would have the platform report
     * the transfer finished.
     *
     * <p>The refusal is named after {@code entityId} and not after the path:
     * {@code exchange} takes the identifier from the path's last segment, which
     * here is the attribute, and a signal naming a record called
     * {@code comments} is one no reader of CONN-23 could reconcile.
     */
    @Override
    public List<ExternalComment> listComments(String entityId) {
        JsonNode body;
        try {
            body = exchange(
                    "GET", ENTITIES_PATH + "/" + encode(entityId) + "/attributes/" + COMMENTS_FIELD,
                    null, NotFound.IS_AN_ABSENT_TARGET);
        } catch (TargetMissingException e) {
            throw new TargetMissingException(entityId, e.getMessage(), e);
        }
        List<ExternalComment> comments = new ArrayList<>();
        for (JsonNode element : body.path(COMMENTS_FIELD)) {
            comments.add(commentOf(element));
        }
        return comments;
    }

    /**
     * {@code PATCH} of the entity with <b>one</b> element (CMT-6, CMT-9).
     *
     * <p>Three measured facts shape this and none of them follows from the
     * published document. Adding is <b>always appending</b> — onto a record
     * holding none, two or five — unlike {@code attachments}, where one element
     * onto two replaces them; so the patch carries the new element alone and
     * never the set, and there is no read-modify-write window here at all.
     * An <b>empty list clears nothing and still moves {@code updateDate}</b>,
     * so one is never sent. And <b>{@code author} and {@code createDate} in the
     * request are ignored</b> in favour of the integration account and «now»,
     * which is why the platform writes attribution into the text or declares
     * the loss (CMT-5).
     *
     * <p><b>One request, and one only.</b> The guard's retry is deliberately
     * out of the path: a comment has no identity by content here — the same
     * text twice is two comments, measured — so a second attempt after a
     * response that never came is a second comment, written before the
     * reservation that exists to settle the first has looked (CMT-9).
     *
     * <p>The answer is the whole entity, and the new comment is found in it by
     * <b>the greatest identifier carrying the text that was sent</b>: greatest
     * alone would name somebody else's comment written in the same instant, and
     * the text alone cannot tell a repeat from its predecessor.
     */
    @Override
    public ExternalComment addComment(String entityId, CommentDraft draft) {
        ObjectNode element = MAPPER.createObjectNode();
        element.put("text", draft.text());
        ObjectNode body = MAPPER.createObjectNode();
        body.putArray(COMMENTS_FIELD).add(element);

        JsonNode entity = exchangeOnce(
                "PATCH", ENTITIES_PATH + "/" + encode(entityId), body, NotFound.IS_AN_ABSENT_TARGET);

        JsonNode written = null;
        long greatest = Long.MIN_VALUE;
        for (JsonNode candidate : entity.path(COMMENTS_FIELD)) {
            if (!draft.text().equals(candidate.path("text").asText())) {
                continue;
            }
            long id = candidate.path("id").asLong(Long.MIN_VALUE);
            if (id >= greatest) {
                greatest = id;
                written = candidate;
            }
        }
        if (written == null) {
            // Accepted and not there: nothing here can tell that from a write
            // that landed and read back differently, and the platform's answer
            // to both is the reservation rather than a second attempt (CMT-9).
            throw new ConnectorException(
                    "sferaTasks accepted a comment on entity " + entityId
                            + " and answered with an entity that does not carry it");
        }
        return commentOf(written);
    }

    /**
     * When the instance says a comment was written — which orders the transfer
     * (CMT-8) and is what an attribution header renders (CMT-5).
     *
     * <p>Absent or unreadable it is {@code null} rather than a failure: unlike
     * an entity's {@code updateDate}, nothing is driven off this, and refusing
     * a comment over a date would stop a text from travelling for the sake of
     * the line above it.
     */
    private static Instant createdAtOf(JsonNode element) {
        JsonNode value = element.get("createDate");
        if (value == null || !value.isTextual()) {
            return null;
        }
        try {
            return Instant.parse(value.asText());
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /**
     * One element as this system serves it: {@code {id, text, createDate,
     * author}}, {@code author} being a <b>login string</b> — an attachment's
     * {@code createdBy} is an object, and reading one shape for the other
     * yields a signature saying {@code {}}.
     */
    private static ExternalComment commentOf(JsonNode element) {
        JsonNode id = element.get("id");
        if (id == null || id.isNull()) {
            throw new ConnectorException(
                    "sferaTasks served a comment with no identifier, which is what the carrier's row"
                            + " is (CMT-2) — without it the platform cannot tell its own copy from a"
                            + " person's on the next read");
        }
        return new ExternalComment(
                id.asText(),
                element.path("text").asText(""),
                CommentTextFormat.PLAIN,
                element.path("author").asText(null),
                createdAtOf(element));
    }

    // ------------------------------------------------------------- transport

    private JsonNode getJson(String path) {
        return exchange("GET", path, null, NotFound.IS_A_FAILURE);
    }

    /**
     * One request, under D19's three protections, with the failure
     * classification the retry tiers key on (D35).
     *
     * <p>No message built here carries the bearer token: it goes on the request
     * as a header and is never part of a path, a body, or an exception (D90,
     * D91). What a failure message <em>does</em> carry is sferaTasks' own
     * explanation, because that is what names the field a mapping got wrong —
     * a missing required value on creation, an identifier the query language
     * does not know (SFERA-7.3, SFERA-7.4, D-SF13).
     *
     * @param notFound what a 404 means to this caller
     * @return the parsed body, or {@code null} for a 404 when it is expected
     */
    /**
     * {@link #exchange} with the retry taken out — the throttle and the
     * breaker stay (CMT-9).
     *
     * <p>For a write this system <b>appends</b>, where a repeat of the request
     * is a second thing rather than the same thing again. Two of them: a
     * comment, which has no identity by content here, so a retried response
     * timeout is a second comment; and a link, whose body is a list appended to
     * what the entity holds, so a retried append is a second child or a
     * permanent «Такая связь уже существует» over a write that went through.
     *
     * <p>What settles a lost answer differs, and neither is another request.
     * For a comment it is the reservation (CMT-9); for a link it is the read
     * the next tick makes before writing anyway, which finds the element on the
     * record and does not offer it again.
     */
    private JsonNode exchangeOnce(String method, String path, ObjectNode body, NotFound notFound) {
        return guard.callOnce(() -> call(method, path, body, notFound));
    }

    private JsonNode exchange(String method, String path, ObjectNode body, NotFound notFound) {
        return guard.call(() -> call(method, path, body, notFound));
    }

    private JsonNode call(String method, String path, ObjectNode body, NotFound notFound) {
        return call(method, path, body, notFound, false);
    }

    /**
     * @param creation whether this request is a creation, whose {@code 400} means
     *                 "not taken, nothing written" (CONN-26) — on every other
     *                 path a {@code 400} stays the plain refusal it always was
     */
    private JsonNode call(String method, String path, ObjectNode body, NotFound notFound, boolean creation) {
        {
            // What went out, what came back and how long it took, at the one
            // place every request of this connector passes. Without it a flow
            // making no progress against sferaTasks produced not one line
            // naming a request: the failures below say what went wrong, and
            // nothing at all said what went right — so "is the platform even
            // asking" had no answer short of a packet capture.
            long startedAt = System.nanoTime();
            HttpRequest.BodyPublisher publisher = body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8);
            HttpRequest request = HttpRequest.newBuilder(URI.create(settings.baseUrl() + path))
                    .header("Authorization", "Bearer " + settings.token())
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .method(method, publisher)
                    .timeout(Duration.ofSeconds(30))
                    .build();

            HttpResponse<String> response;
            try {
                response = http.send(request, HttpResponse.BodyHandlers.ofString());
            } catch (IOException e) {
                // A timeout or a dropped connection: the same request may well
                // succeed next time, so it belongs to the in-process tier.
                LOG.debug("{} {} -> {} in {} ms", method, withoutQuery(path),
                        e.getClass().getSimpleName(), millisSince(startedAt));
                throw new TransientConnectorException(method + " " + path + " failed", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ConnectorException("Interrupted on " + method + " " + path, e);
            }

            int status = response.statusCode();
            // The status and nothing from the body. A body is where an echoed
            // authorization header arrives, and D91 puts secrets off limits
            // wherever the platform stores or prints them; the path likewise
            // goes out with its query removed, so that "no token in any log
            // line" (D90) stays checkable by inspection. What sferaTasks said
            // about a refusal is carried by the exception below, which is where
            // the field a mapping got wrong is named.
            LOG.debug("{} {} -> {} in {} ms", method, withoutQuery(path), status,
                    millisSince(startedAt));
            if (status == 404 && notFound == NotFound.IS_EMPTY) {
                return null;
            }
            if (status == 429) {
                // Classified rather than left as a plain transient failure: the
                // retry tier treats both the same, but an operator reading a
                // flow that is making no progress needs to know it is the
                // budget and not the network (D70, OPS-3).
                throw new RateLimitedException(method + " " + path + " returned 429");
            }
            if (status >= 500) {
                throw new TransientConnectorException(method + " " + path + " returned " + status);
            }
            if (status == 401 || status == 403) {
                // Never an absence. A refusal read as "the records are gone" is
                // the one wrong answer the contract admits that raises nothing,
                // spends no retry and arrives coherent (CONN-21) — and the
                // difference between the two codes is whether the account was
                // recognized, which is exactly what an operator has to be told.
                //
                // The body is deliberately not carried: it is where an echoed
                // authorization header arrives, and D91 puts sync_incident off
                // limits for secrets.
                throw status == 401
                        ? new CredentialRefusedException(
                                method + " " + path + " was not accepted as authenticated (401)")
                        : new PermissionDeniedException(
                                method + " " + path + " was refused on rights (403)");
            }
            if (status == 404 && notFound == NotFound.IS_AN_ABSENT_TARGET) {
                // CONN-23: a modifying write whose target sferaTasks does not
                // hold. Named rather than left as the plain refusal below,
                // because the core turns it into one addressed read of the pair
                // in the same tick (DEL-8) — unclassified, it would park the
                // pair under a cause about something else.
                //
                // Reached only after the 401/403 branch above, and the order is
                // the requirement: a refusal by credentials read as an absent
                // target would say that every record behind it had vanished
                // (CONN-21). It says "there is no target" and never "the target
                // was deleted": a deleted entity here answers exactly like one
                // that never existed, and the verdict about a deletion is the
                // core's to reach by reconciling the pair.
                throw new TargetMissingException(pathTail(path),
                        method + " " + path + " returned 404" + explanationIn(response.body()));
            }
            if (status == 400 && creation) {
                throw new CreateRefusedException(method + " " + path + " returned 400"
                        + explanationIn(response.body()));
            }
            if (status >= 400) {
                // A request rejected on its merits fails identically next time;
                // retrying it burns the rate budget and reports nothing.
                throw new ConnectorException(method + " " + path + " returned " + status
                        + explanationIn(response.body()));
            }
            return parse(response.body());
        }
    }

    /**
     * One multipart upload, under the same protections and the same failure
     * classification as every other request (D19, D35).
     *
     * <p>The body is assembled by hand because {@code java.net.http} offers no
     * multipart publisher, and streamed rather than buffered: an attachment big
     * enough for the size limit to matter is one this connector must not hold
     * in the heap. No message built here carries the bearer token (D90, D91).
     *
     * <p><b>HTTP/1.1 explicitly</b>, and it is the streaming that makes it
     * necessary rather than a preference: a body of unknown length goes out
     * chunked, and a chunked body cannot carry the cleartext HTTP/2 upgrade
     * handshake the client attempts by default — the server resets the stream
     * and the upload fails as a transient error on every attempt. Every other
     * request of this connector declares its length and is left alone.
     */
    private JsonNode multipart(String path, AttachmentUpload upload) {
        return guard.call(() -> {
            long startedAt = System.nanoTime();
            String boundary = "tasksync-" + UUID.randomUUID();
            byte[] preamble = ("--" + boundary + "\r\n"
                    + "Content-Disposition: form-data; name=\"file\"; filename=\""
                    + upload.fileName().replace("\"", "") + "\"\r\n"
                    + "Content-Type: " + upload.contentType() + "\r\n\r\n")
                    .getBytes(StandardCharsets.UTF_8);
            byte[] epilogue = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
            HttpRequest request = HttpRequest.newBuilder(URI.create(settings.baseUrl() + path))
                    .header("Authorization", "Bearer " + settings.token())
                    .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .header("Accept", "application/json")
                    .version(HttpClient.Version.HTTP_1_1)
                    // The body is opened by the supplier, on every attempt.
                    // `guard.call` replays this request on a transient failure
                    // (D19, D35) and `ofInputStream` asks its supplier once per
                    // attempt: handed the one stream, the second attempt would
                    // send the preamble, no content and the epilogue, sferaTasks
                    // would answer 200 with a fresh storageId, and the platform
                    // would record that reference under the hash of the whole
                    // file (see AttachmentUpload). The publisher closes what the
                    // supplier returned.
                    .POST(HttpRequest.BodyPublishers.ofInputStream(() -> new SequenceInputStream(
                            Collections.enumeration(List.of(
                                    new ByteArrayInputStream(preamble),
                                    upload.open(),
                                    new ByteArrayInputStream(epilogue))))))
                    .timeout(UPLOAD_TIMEOUT)
                    .build();

            HttpResponse<String> response;
            try {
                response = http.send(request, HttpResponse.BodyHandlers.ofString());
            } catch (IOException e) {
                LOG.debug("POST {} -> {} in {} ms", withoutQuery(path),
                        e.getClass().getSimpleName(), millisSince(startedAt));
                throw new TransientConnectorException("POST " + path + " failed", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ConnectorException("Interrupted on POST " + path, e);
            }
            LOG.debug("POST {} -> {} in {} ms", withoutQuery(path), response.statusCode(),
                    millisSince(startedAt));
            RuntimeException refusal = failureFor(
                    "POST", path, response.statusCode(), explanationIn(response.body()),
                    NotFound.IS_A_FAILURE);
            if (refusal != null) {
                throw refusal;
            }
            return parse(response.body());
        });
    }

    /**
     * One streamed read, for bytes rather than JSON.
     *
     * <p>{@link NotFound#IS_AN_ABSENT_TARGET}, deliberately: "there is no such
     * content" is a signal the core acts on — it reads the record once to find
     * out whether the reference is still there, which tells a dangling
     * reference (LINK-30.2) from an attachment detached between two ticks
     * (LINK-30.5) — and it is never an empty answer, which would be read as
     * "carried" (CONN-24.3).
     */
    private AttachmentContent blob(String path) {
        return guard.call(() -> {
            long startedAt = System.nanoTime();
            HttpRequest request = HttpRequest.newBuilder(URI.create(settings.baseUrl() + path))
                    .header("Authorization", "Bearer " + settings.token())
                    .GET()
                    .timeout(UPLOAD_TIMEOUT)
                    .build();

            HttpResponse<InputStream> response;
            try {
                response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            } catch (IOException e) {
                LOG.debug("GET {} -> {} in {} ms", withoutQuery(path),
                        e.getClass().getSimpleName(), millisSince(startedAt));
                throw new TransientConnectorException("GET " + path + " failed", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ConnectorException("Interrupted on GET " + path, e);
            }
            LOG.debug("GET {} -> {} in {} ms", withoutQuery(path), response.statusCode(),
                    millisSince(startedAt));
            RuntimeException refusal = failureFor(
                    "GET", path, response.statusCode(), "", NotFound.IS_AN_ABSENT_TARGET);
            if (refusal != null) {
                closeQuietly(response.body());
                throw refusal;
            }
            return new AttachmentContent(
                    response.headers().firstValueAsLong("Content-Length").orElse(-1),
                    response.body());
        });
    }

    private static void closeQuietly(InputStream stream) {
        try {
            stream.close();
        } catch (IOException e) {
            LOG.debug("closing a refused attachment stream failed: {}", e.getClass().getSimpleName());
        }
    }

    /**
     * What a status means, in one place, so that a caller answering bytes
     * classifies a refusal exactly as the caller answering JSON does.
     *
     * @return the refusal to raise, or {@code null} when the status is a success
     */
    private static RuntimeException failureFor(
            String method, String path, int status, String explanation, NotFound notFound) {

        if (status == 429) {
            return new RateLimitedException(method + " " + path + " returned 429");
        }
        if (status >= 500) {
            return new TransientConnectorException(method + " " + path + " returned " + status);
        }
        if (status == 401) {
            return new CredentialRefusedException(
                    method + " " + path + " was not accepted as authenticated (401)");
        }
        if (status == 403) {
            return new PermissionDeniedException(method + " " + path + " was refused on rights (403)");
        }
        if (status == 404 && notFound == NotFound.IS_AN_ABSENT_TARGET) {
            return new TargetMissingException(pathTail(path),
                    method + " " + path + " returned 404" + explanation);
        }
        if (status >= 400) {
            return new ConnectorException(method + " " + path + " returned " + status + explanation);
        }
        return null;
    }

    /**
     * What a {@code 404} means to the caller that issued the request.
     *
     * <p>Three answers rather than a flag, because a fourth reading of the same
     * status would otherwise have to be inferred from the method: to a read it
     * is an absence, to a modifying write it is the named refusal CONN-23
     * defines, and to everything else it is an ordinary failure. The deletion
     * path asks for {@link #IS_EMPTY} deliberately — there "the entity is not
     * there" is the postcondition D4 wants, reached (D-SF3).
     */
    private enum NotFound {
        /** A normal answer: the record is not there, and that is the answer. */
        IS_EMPTY,
        /** A modifying write with no target: {@link TargetMissingException} (CONN-23). */
        IS_AN_ABSENT_TARGET,
        /** Neither: an ordinary non-transient refusal. */
        IS_A_FAILURE
    }

    /**
     * A path with its query string removed, for a log line.
     *
     * <p>The bearer token travels as a header and never in a URL, so this is
     * about noise rather than secrecy — a scope's QL predicate is percent-
     * encoded and can be kilobytes of one line. What that predicate is stands
     * in the flow's own document, which is where an operator reads it.
     */
    private static String withoutQuery(String path) {
        int mark = path.indexOf('?');
        return mark < 0 ? path : path.substring(0, mark);
    }

    private static long millisSince(long startedAt) {
        return Duration.ofNanos(System.nanoTime() - startedAt).toMillis();
    }

    /** The identifier a write was addressed to, as the last segment of its path. */
    private static String pathTail(String path) {
        return URLDecoder.decode(path.substring(path.lastIndexOf('/') + 1), StandardCharsets.UTF_8);
    }

    /** sferaTasks' own account of a refusal, which is what names the offending field. */
    private static String explanationIn(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        try {
            JsonNode message = MAPPER.readTree(body).path("message");
            return message.isTextual() ? ": " + message.asText() : ": " + body;
        } catch (IOException e) {
            return ": " + body;
        }
    }

    private static JsonNode parse(String body) {
        if (body == null || body.isBlank()) {
            return MAPPER.createObjectNode();
        }
        try {
            return MAPPER.readTree(body);
        } catch (IOException e) {
            throw new ConnectorException("sferaTasks answered with a body that is not JSON", e);
        }
    }

    /**
     * Percent-encoding, with a space as {@code %20} rather than {@code +}.
     *
     * <p>A QL predicate is mostly spaces and quotes, and {@code +} means a space
     * only under form encoding — which is a convention of the reader, not of the
     * URL. {@code %20} means it everywhere.
     */
    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
