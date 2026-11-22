package org.tasksyncronizer.connectors.mstfs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.extension.ResponseTransformerV2;
import com.github.tomakehurst.wiremock.http.HttpHeader;
import com.github.tomakehurst.wiremock.http.HttpHeaders;
import com.github.tomakehurst.wiremock.http.Request;
import com.github.tomakehurst.wiremock.http.Response;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * TFS, as far as this connector is concerned: a real HTTP server behind
 * WireMock, serving the Work Item Tracking endpoints {@link MsTfsConnector}
 * speaks to.
 *
 * <p><b>What is observed and what is transcribed.</b> The work item, listing
 * and history shapes this serves are not written from the REST API
 * documentation: they are the responses a real Azure DevOps Server collection
 * gave, stored under {@code src/testFixtures/resources/recorded/} with a
 * manifest and the script that re-takes them (TFS-19).
 * {@code MsTfsRecordedFixtureTest} keeps them that way — the manifest carries
 * each file's SHA-256, so a shape edited back into what the documentation says
 * is a failing test.
 *
 * <p>What is <em>not</em> observed is still named rather than implied: the
 * whole write path, because the live run only reads (TFS-17.3); the
 * {@code connectionData} response {@code checkAccess} asks for, which no run
 * ever captured; and the two business fields whose names trip the credential
 * heuristic ({@code KL.UserSecretStorage}, {@code KL.CertificateStartDate}),
 * put onto a seeded work item by the test that needs them rather than written
 * into a recording — this collection has no such field, and inventing one
 * inside a file that claims to be a recording would be the one lie that
 * devalues every other line of the manifest. The module README states the
 * division in full.
 *
 * <p>A fake rather than a set of canned pages, because the properties under
 * test are about what happens <em>between</em> requests: a work item updated
 * between two page reads, a same-timestamp group spanning a page boundary, a
 * listing resumed by a fresh connector, a relation whose position shifted
 * between the read and the write. Canned responses can be made to demonstrate
 * any of those by construction, which is exactly why they would prove nothing.
 *
 * <p>It runs inside WireMock rather than standalone so the request journal
 * stays available: D99 ("no full-entity overwrite"), D117 ("a removal is
 * named, not echoed"), D119 (page ordering) and D90 ("no credential on the
 * wire") are observable only in the requests the connector issued.
 *
 * <p>Three behaviours are modelled on purpose, because a connector built
 * against a politer fake passes here and loses records against a real server:
 *
 * <ul>
 *   <li><b>{@link #truncateChangedDateToSeconds()}</b> — a server that
 *       evaluates {@code System.ChangedDate} at coarser precision than the
 *       cursor records, which is where an exact keyset predicate silently
 *       degrades (TFS-4.4).</li>
 *   <li><b>{@link #refuseCompositeKeysetPredicate()}</b> — a server that turns
 *       the exact keyset predicate down outright, which older TFS versions do
 *       (TFS-4.4).</li>
 *   <li><b>Positional relation removal.</b> A {@code remove} on
 *       {@code /relations/{index}} takes whatever is at that index, and a
 *       {@code test} that no longer matches fails the <em>whole</em> document
 *       — which is the only thing standing between a shifted index and the
 *       wrong link being dropped (TFS-10.2).</li>
 * </ul>
 */
public final class MsTfsStub implements ResponseTransformerV2 {

    public static final String NAME = "ms-tfs";

    /** The work item type field, which is TFS's own word for it (TFS-8). */
    public static final String WORK_ITEM_TYPE = "System.WorkItemType";
    static final String TEAM_PROJECT = "System.TeamProject";
    static final String CHANGED_DATE = "System.ChangedDate";
    static final String CHANGED_BY = "System.ChangedBy";
    static final String TITLE = "System.Title";
    static final String STATE = "System.State";

    /** What a batch read accepts in one call, and so what bounds a page (TFS-4). */
    public static final int MAX_BATCH_IDS = 200;

    /** What one WIQL query returns at most, whatever {@code $top} asks for. */
    static final int MAX_WIQL_RESULTS = 20_000;

    /**
     * The team project's own identifier, as it appears in the path segment of
     * every relation URL the collection serves (D-T20). One value for the whole
     * fixture: which project a link's target sits in is not something any
     * assertion here reads, and a per-project map would be shape this collection
     * gave no evidence for. It is the GUID the recorded relation URL carries —
     * a pseudonym of the collection's own, of the same shape (D-T23).
     */
    static final String TEAM_PROJECT_ID = "86971ef4-e381-359a-1063-832038dc4108";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final Pattern WORK_ITEM = Pattern.compile("^/_apis/wit/workitems/(\\d+)$");
    private static final Pattern REVISIONS = Pattern.compile("^/_apis/wit/workitems/(\\d+)/revisions$");
    private static final Pattern REVISION = Pattern.compile("^/_apis/wit/workitems/(\\d+)/revisions/(\\d+)$");
    private static final Pattern CREATE = Pattern.compile("^/([^/]+)/_apis/wit/workitems/\\$(.+)$");
    private static final Pattern WIQL = Pattern.compile("^/([^/]+)/_apis/wit/wiql$");
    private static final Pattern ATTACHMENT = Pattern.compile("^/_apis/wit/attachments/([^/]+)$");
    /**
     * The comment resource, <b>with the team project in the path</b> — measured
     * as required: the same path without it answers {@code 404 Page not found.}
     * A pattern that accepted both would let a connector that forgot the
     * project pass here and fail against the collection (CMT-6).
     */
    private static final Pattern COMMENTS =
            Pattern.compile("^/([^/]+)/_apis/wit/workItems/(\\d+)/comments$");

    /** Work items by id, each carrying its own ordered revision history. */
    private final Map<Integer, Item> items = new LinkedHashMap<>();

    /** Uploaded attachment content by id. */
    private final Map<String, byte[]> attachments = new LinkedHashMap<>();

    /** Comments by work item id, oldest first — the order the resource serves with {@code order=asc}. */
    private final Map<Integer, List<ObjectNode>> comments = new LinkedHashMap<>();
    private final AtomicInteger nextComment = new AtomicInteger(28);

    /** How many comments one page carries, or {@code 0} for «all of them». */
    private volatile int commentPageSize;

    private final AtomicInteger nextId = new AtomicInteger(100);
    private final AtomicInteger nextAttachment = new AtomicInteger();

    private volatile boolean secondPrecision;
    private volatile boolean refuseCompositeKeyset;
    private volatile boolean enforceStateTransitions;

    /** Applied to one upcoming response and then discarded, for failure classification. */
    private volatile Response.Builder nextFailure;
    private final AtomicInteger responsesBeforeFailure = new AtomicInteger();

    /** The next creation is accepted but answered without a usable id. */
    private volatile boolean omitIdOnNextCreate;

    /**
     * Mutates the store the instant a listing request arrives — the seam for
     * "a work item was updated while the load paginated" (TFS-4.2).
     */
    private volatile Runnable beforeNextQuery;

    /**
     * Mutates the store the instant a batch read arrives — the seam for "the
     * page was deleted between the query that listed it and the read that
     * hydrates it".
     */
    private volatile Runnable beforeNextBatch;

    /**
     * From which WIQL query on the collection stops answering — the seam for
     * "a load that has partly drained", which is the only state an interrupted
     * backfill can be caught in.
     */
    private final AtomicInteger refuseQueriesFrom = new AtomicInteger(Integer.MAX_VALUE);
    private final AtomicInteger queries = new AtomicInteger();

    /**
     * Mutates the store the instant a write arrives — the seam for "somebody
     * else changed the relations between this connector's read and its write"
     * (TFS-10.2).
     */
    private volatile Runnable beforeNextWrite;

    private String baseUrl = "";

    // ------------------------------------------------------------------ setup

    public static WireMockServer startServing(MsTfsStub stub) {
        WireMockServer server = new WireMockServer(WireMockConfiguration.options()
                .dynamicPort()
                .extensions(stub));
        server.start();
        stub.baseUrl = server.baseUrl();
        server.stubFor(WireMock.any(WireMock.anyUrl())
                .willReturn(WireMock.aResponse().withTransformers(NAME)));
        return server;
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public boolean applyGlobally() {
        return false;
    }

    // ------------------------------------------------------------ the fixture

    /**
     * A work item with one revision, in the state given.
     *
     * <p>Synchronized, like every other method that touches the store, for the
     * reason given on {@link #transform}.
     */
    public synchronized int seed(String teamProject, String type, Instant changedAt, Map<String, Object> fields) {
        int id = nextId.incrementAndGet();
        ObjectNode values = MAPPER.createObjectNode();
        values.put(TEAM_PROJECT, teamProject);
        values.put(WORK_ITEM_TYPE, type);
        fields.forEach((name, value) -> values.set(name, MAPPER.valueToTree(value)));
        values.put(CHANGED_DATE, changedAt.toString());
        // The comment counter is a system field the collection keeps on every
        // work item, and it is what makes a presence answer free (CMT-7). A
        // fixture that left it off items with no comments would have the
        // connector answer UNKNOWN for them and the job read every record of
        // the side — which is a real shape, but a *different* one, and it is
        // pinned on its own in MsTfsCommentTest.
        if (!values.has("System.CommentCount")) {
            values.put("System.CommentCount", 0);
        }
        // Defaulted, never imposed: a test that supplies its own author is
        // testing that a revision carries the author TFS recorded for it.
        if (!values.has(CHANGED_BY)) {
            values.put(CHANGED_BY, "Seeded Author <seed@example.org>");
        }
        items.put(id, new Item(id, values));
        return id;
    }

    /** Adds a revision on top of an existing work item, as an edit would. */
    public synchronized void revise(int id, Instant changedAt, Map<String, Object> changedFields) {
        Item item = required(id);
        ObjectNode values = item.current().deepCopy();
        changedFields.forEach((name, value) -> values.set(name, MAPPER.valueToTree(value)));
        values.put(CHANGED_DATE, changedAt.toString());
        item.revisions.add(values);
    }

    /** Attaches a relation of {@code rel} pointing at {@code targetId}, as TFS stores it. */
    public synchronized void link(int id, String rel, int targetId) {
        Item item = required(id);
        ObjectNode relation = MAPPER.createObjectNode();
        relation.put("rel", rel);
        relation.put("url", workItemUrl(targetId));
        relation.set("attributes", MAPPER.createObjectNode().put("isLocked", false));
        item.relations.add(relation);
    }

    /** Attaches an already-uploaded attachment, as the two-step upload does. */
    public synchronized void attach(int id, String attachmentId, String fileName, int sizeBytes) {
        Item item = required(id);
        ObjectNode relation = MAPPER.createObjectNode();
        relation.put("rel", "AttachedFile");
        relation.put("url", baseUrl + "/_apis/wit/attachments/" + attachmentId);
        relation.set("attributes", MAPPER.createObjectNode()
                .put("name", fileName)
                .put("resourceSize", sizeBytes)
                .put("resourceCreatedDate", "2026-08-01T09:00:00Z"));
        item.relations.add(relation);
    }

    public synchronized void putAttachmentContent(String attachmentId, byte[] content) {
        attachments.put(attachmentId, content);
    }

    public synchronized Optional<ObjectNode> item(int id) {
        return Optional.ofNullable(items.get(id)).map(Item::current);
    }

    public synchronized List<JsonNode> relationsOf(int id) {
        return List.copyOf(required(id).relations);
    }

    public synchronized int revisionCount(int id) {
        return required(id).revisions.size();
    }

    /**
     * The two business field <em>values</em> whose names trip the D91
     * credential heuristic — {@code KL.UserSecretStorage} and
     * {@code KL.CertificateStartDate} — put on one work item.
     *
     * <p>They used to be added to the field catalogue, for the D91 check that
     * read a discovered schema; that method is gone from the contract
     * (CONN-3, removed) and the surviving check reads a record's native payload
     * instead. So they belong on a record now, and the declaration point they
     * justify ({@code fieldNamesClearedOfLookingLikeCredentials()}) goes on
     * being exercised rather than becoming a list nothing consults (CONN-20).
     */
    public static Map<String, String> businessFieldsThatLookLikeCredentials() {
        return Map.of(
                "KL.UserSecretStorage", "vault-eu-3",
                "KL.CertificateStartDate", "2026-01-01T00:00:00Z");
    }

    /** The server evaluates change-time predicates at second precision (TFS-4.4). */
    public void truncateChangedDateToSeconds() {
        this.secondPrecision = true;
    }

    /** The server turns the exact keyset predicate down, as older TFS versions do (TFS-4.4). */
    public void refuseCompositeKeysetPredicate() {
        this.refuseCompositeKeyset = true;
    }

    /** Work item rules refuse a state transition that skips a step (D111, TFS-15.2). */
    public void enforceStateTransitions() {
        this.enforceStateTransitions = true;
    }

    public void failNextResponse(int status, String body, Map<String, String> headers) {
        this.nextFailure = Response.response()
                .status(status)
                .body(body)
                .headers(new HttpHeaders(headersOf(headers)));
    }

    public void failResponseAfter(int successfulResponses, int status, String body, Map<String, String> headers) {
        responsesBeforeFailure.set(successfulResponses);
        failNextResponse(status, body, headers);
    }

    public void omitIdOnNextCreate() {
        this.omitIdOnNextCreate = true;
    }

    /** The collection stops answering listings from the {@code n}-th on. */
    public void refuseQueriesFrom(int queryNumber) {
        refuseQueriesFrom.set(queryNumber);
    }

    public void serveQueriesAgain() {
        refuseQueriesFrom.set(Integer.MAX_VALUE);
    }

    /** How many listings this collection has been asked for. */
    public int queriesAnswered() {
        return queries.get();
    }

    public void beforeNextQuery(Runnable mutation) {
        this.beforeNextQuery = mutation;
    }

    /**
     * Mutates the store the instant a batch read arrives — the seam for "a work
     * item was deleted between the listing query and the hydration of its page",
     * which {@code errorPolicy: omit} turns into a shorter answer rather than a
     * failure (TFS-13.3).
     */
    public void beforeNextBatch(Runnable mutation) {
        this.beforeNextBatch = mutation;
    }

    /** Moves work items to the recycle bin, as a third party deleting them would. */
    public synchronized void recycle(int... ids) {
        for (int id : ids) {
            items.remove(id);
        }
    }

    public void beforeNextWrite(Runnable mutation) {
        this.beforeNextWrite = mutation;
    }

    /** Drops the relation at {@code index}, as a third party editing the work item would. */
    public synchronized void unlink(int id, int index) {
        required(id).relations.remove(index);
    }

    /**
     * The URL TFS names a work item by <b>inside a relation</b>, and the one it
     * puts on a work item and on a WIQL reference.
     *
     * <p><b>With a team project segment</b>, which is what the collection
     * actually serves and not what the documentation shows:
     * {@code …/DefaultCollection/{project GUID}/_apis/wit/workItems/{id}}
     * (D-T20). No connector code needed changing for it — a target id is taken
     * from the tail after the last {@code /} and survives either form — but the
     * fixture did: serving the documented form meant every test that reads a
     * link proved the connector agrees with a URL TFS does not send.
     */
    public String workItemUrl(int id) {
        return baseUrl + "/" + TEAM_PROJECT_ID + "/_apis/wit/workItems/" + id;
    }

    // ------------------------------------------------------------- dispatching

    /**
     * <b>Synchronized, and that is not incidental.</b> This fixture is driven
     * from two threads at once — a connector is one instance serving every flow
     * bound to a collection, and the test that proves it shares no state runs a
     * reader and a writer through it — while the store behind it is ordinary
     * unsynchronized collections. A {@code clear()} landing inside another
     * thread's iteration of the same list fails the test from the fixture,
     * which says nothing about the connector. A real collection serializes
     * nothing of the sort; what it does do is answer both callers coherently,
     * and that is what this reproduces.
     */
    @Override
    public synchronized Response transform(Response response, ServeEvent event) {
        Request request = event.getRequest();
        Response.Builder failure = nextFailure;
        if (failure != null && responsesBeforeFailure.getAndUpdate(left -> Math.max(0, left - 1)) == 0) {
            nextFailure = null;
            return failure.build();
        }

        String path = request.getUrl().split("\\?", 2)[0];
        String method = request.getMethod().getName();
        try {
            return route(method, path, request);
        } catch (Refusal refusal) {
            return refusal.asResponse();
        }
    }

    private Response route(String method, String path, Request request) {
        if (path.equals("/_apis/connectionData") && method.equals("GET")) {
            return json(200, connectionData());
        }
        if (path.equals("/_apis/wit/workitemsbatch") && method.equals("POST")) {
            return json(200, batch(body(request)));
        }
        if (path.equals("/_apis/wit/attachments") && method.equals("POST")) {
            return json(200, uploadAttachment(request));
        }

        Matcher wiql = WIQL.matcher(path);
        if (wiql.matches() && method.equals("POST")) {
            return json(200, query(decode(wiql.group(1)), body(request), request));
        }
        Matcher create = CREATE.matcher(path);
        if (create.matches() && method.equals("POST")) {
            return json(200, create(decode(create.group(1)), decode(create.group(2)), body(request)));
        }
        Matcher revisions = REVISIONS.matcher(path);
        if (revisions.matches() && method.equals("GET")) {
            return json(200, revisions(Integer.parseInt(revisions.group(1)), request));
        }
        Matcher revision = REVISION.matcher(path);
        if (revision.matches() && method.equals("GET")) {
            return json(200, revision(
                    Integer.parseInt(revision.group(1)),
                    Integer.parseInt(revision.group(2)),
                    expandsRelations(request)));
        }
        Matcher workItem = WORK_ITEM.matcher(path);
        if (workItem.matches()) {
            int id = Integer.parseInt(workItem.group(1));
            return switch (method) {
                case "GET" -> json(200, asWorkItem(required(id), required(id).current(), expandsRelations(request)));
                case "PATCH" -> json(200, update(id, body(request)));
                case "DELETE" -> json(200, delete(id));
                default -> throw notFound("no route for " + method + " " + path);
            };
        }
        Matcher comments = COMMENTS.matcher(path);
        if (comments.matches()) {
            refuseCommentsAtTheNonPreviewVersion(request);
            int id = Integer.parseInt(comments.group(2));
            return switch (method) {
                case "GET" -> json(200, listComments(id, request));
                case "POST" -> json(200, addComment(id, body(request)));
                default -> throw notFound("no route for " + method + " " + path);
            };
        }
        Matcher attachment = ATTACHMENT.matcher(path);
        if (attachment.matches() && method.equals("GET")) {
            return downloadAttachment(attachment.group(1));
        }
        throw notFound("TF400898: no route for " + method + " " + path);
    }

    // ------------------------------------------------------------------ reads

    /**
     * One WIQL query, answered by evaluating the predicate the connector sent.
     *
     * <p>The response carries references only — {@code {id, url}} — which is
     * what a flat WIQL query returns whatever its {@code SELECT} names, and the
     * reason this connector hydrates a second time.
     */
    private JsonNode query(String teamProject, JsonNode body, Request request) {
        Runnable mutation = beforeNextQuery;
        if (mutation != null) {
            beforeNextQuery = null;
            mutation.run();
        }

        if (queries.incrementAndGet() >= refuseQueriesFrom.get()) {
            throw new Refusal(503, "VssServiceUnavailableException",
                    "TF400733: The collection is unavailable in this test.");
        }

        String statement = body.path("query").asText();
        if (statement.isBlank()) {
            throw badRequest("VS402337", "The query text is empty.");
        }
        if (refuseCompositeKeyset && statement.contains(") OR (")) {
            // What an older TFS answers to the composite keyset predicate: a
            // rule refusal, not a syntax error, and no result at all.
            throw badRequest("VS402356",
                    "TF51005: The query references a field that does not exist, or the composite"
                            + " ordering predicate is not supported by this collection.");
        }
        String where = between(statement, "WHERE", "ORDER BY");
        String orderBy = after(statement, "ORDER BY");
        if (where.isBlank() || orderBy.isBlank()) {
            throw badRequest("VS402337", "The query must carry both a WHERE and an ORDER BY clause.");
        }

        Wiql.Predicate predicate = Wiql.compile(where);
        Comparator<Item> ordering = orderingOf(orderBy);
        int top = Math.min(intParameter(request, "$top").orElse(MAX_WIQL_RESULTS), MAX_WIQL_RESULTS);

        List<Item> matching = items.values().stream()
                .filter(item -> predicate.test(lookupFor(item)))
                .sorted(ordering)
                .limit(top)
                .toList();

        ObjectNode result = MAPPER.createObjectNode();
        result.put("queryType", "flat");
        result.put("queryResultType", "workItem");
        result.put("asOf", Instant.parse("2026-08-26T00:00:00Z").toString());
        ArrayNode columns = result.putArray("columns");
        columns.addObject().put("referenceName", Wiql.ID).put("name", "ID").put("url", baseUrl);
        ArrayNode references = result.putArray("workItems");
        matching.forEach(item -> references.addObject()
                .put("id", item.id)
                .put("url", workItemUrl(item.id)));
        return result;
    }

    private Function<String, JsonNode> lookupFor(Item item) {
        Function<String, JsonNode> raw = field -> {
            if (Wiql.ID.equals(field)) {
                return MAPPER.getNodeFactory().numberNode(item.id);
            }
            return item.current().get(field);
        };
        return secondPrecision ? Wiql.atSecondPrecision(raw) : raw;
    }

    private static Comparator<Item> orderingOf(String orderBy) {
        Comparator<Item> ordering = null;
        for (String key : orderBy.split(",")) {
            String field = key.trim();
            boolean descending = field.toUpperCase(Locale.ROOT).endsWith("DESC");
            field = field.replaceAll("(?i)\\s+(asc|desc)$", "").trim();
            if (!field.startsWith("[") || !field.endsWith("]")) {
                throw badRequest("VS402337", "Unsupported ORDER BY key: " + key);
            }
            String reference = field.substring(1, field.length() - 1);
            Comparator<Item> next = switch (reference) {
                case Wiql.ID -> Comparator.comparingInt(item -> item.id);
                case CHANGED_DATE -> Comparator.comparing(item ->
                        Instant.parse(item.current().path(CHANGED_DATE).asText()));
                default -> Comparator.comparing(item -> item.current().path(reference).asText());
            };
            if (descending) {
                next = next.reversed();
            }
            ordering = ordering == null ? next : ordering.thenComparing(next);
        }
        if (ordering == null) {
            throw badRequest("VS402337", "A query must be ordered.");
        }
        return ordering;
    }

    /** The batch read, capped where the API caps it. */
    private JsonNode batch(JsonNode body) {
        Runnable mutation = beforeNextBatch;
        if (mutation != null) {
            beforeNextBatch = null;
            mutation.run();
        }
        JsonNode ids = body.path("ids");
        if (!ids.isArray() || ids.isEmpty()) {
            throw badRequest("VS402337", "The batch request must name at least one work item.");
        }
        if (ids.size() > MAX_BATCH_IDS) {
            throw badRequest("VS402337",
                    "TF400831: The number of work items requested exceeds the maximum of " + MAX_BATCH_IDS + ".");
        }
        boolean withRelations = "relations".equalsIgnoreCase(body.path("$expand").asText())
                || "all".equalsIgnoreCase(body.path("$expand").asText());

        ObjectNode result = MAPPER.createObjectNode();
        ArrayNode value = result.putArray("value");
        ids.forEach(id -> {
            Item item = items.get(id.asInt());
            if (item != null) {
                value.add(asWorkItem(item, item.current(), withRelations));
            }
        });
        result.put("count", value.size());
        return result;
    }

    private JsonNode revisions(int id, Request request) {
        Item item = required(id);
        int skip = intParameter(request, "$skip").orElse(0);
        int top = intParameter(request, "$top").orElse(item.revisions.size());

        ObjectNode result = MAPPER.createObjectNode();
        ArrayNode value = result.putArray("value");
        for (int index = skip; index < Math.min(item.revisions.size(), skip + top); index++) {
            value.add(asWorkItem(item, item.revisions.get(index), false).put("rev", index + 1));
        }
        result.put("count", value.size());
        return result;
    }

    /**
     * One revision, with its relations when they are asked for.
     *
     * <p>Serving the work item's <em>current</em> relations for any revision is
     * a simplification this fixture makes and names: the API documents
     * {@code $expand} on this endpoint, and whether what comes back is the
     * relation set as it stood at that revision is one of the things only a run
     * against a live collection can settle.
     */
    private JsonNode revision(int id, int rev, boolean withRelations) {
        Item item = required(id);
        if (rev < 1 || rev > item.revisions.size()) {
            throw new Refusal(404, "WorkItemTrackingResourceNotFoundException",
                    "TF401232: Work item " + id + " revision " + rev + " does not exist, or you do not have"
                            + " permissions to read it.");
        }
        return asWorkItem(item, item.revisions.get(rev - 1), withRelations).put("rev", rev);
    }

    /**
     * A work item on the wire: the envelope TFS serves, with the field map
     * under {@code fields} and the relations beside it — never flattened, which
     * is the shape the connector has to fold itself.
     */
    private ObjectNode asWorkItem(Item item, ObjectNode values, boolean withRelations) {
        ObjectNode workItem = MAPPER.createObjectNode();
        workItem.put("id", item.id);
        workItem.put("rev", item.revisions.indexOf(values) + 1 > 0
                ? item.revisions.indexOf(values) + 1
                : item.revisions.size());
        workItem.set("fields", values.deepCopy());
        if (withRelations && !item.relations.isEmpty()) {
            ArrayNode relations = workItem.putArray("relations");
            item.relations.forEach(relations::add);
        }
        workItem.put("url", workItemUrl(item.id));
        return workItem;
    }

    // ----------------------------------------------------------------- writes

    private JsonNode create(String teamProject, String type, JsonNode patch) {
        ObjectNode values = MAPPER.createObjectNode();
        values.put(TEAM_PROJECT, teamProject);
        values.put(WORK_ITEM_TYPE, type);
        applyFieldOperations(patch, values, null);
        if (values.path(TITLE).asText().isBlank()) {
            throw ruleValidation("TF401320: Rule Error for field Title. Error code: Required, "
                    + "InvalidEmpty. Invalid fields: " + TITLE);
        }
        values.put(CHANGED_DATE, Instant.parse("2026-08-26T12:00:00Z").toString());
        values.put(CHANGED_BY, "Created By Test <create@example.org>");

        int id = nextId.incrementAndGet();
        items.put(id, new Item(id, values));
        ObjectNode created = asWorkItem(items.get(id), values, false);
        if (omitIdOnNextCreate) {
            omitIdOnNextCreate = false;
            created.remove("id");
        }
        return created;
    }

    private JsonNode update(int id, JsonNode patch) {
        Runnable mutation = beforeNextWrite;
        if (mutation != null) {
            beforeNextWrite = null;
            mutation.run();
        }
        Item item = required(id);
        ObjectNode values = item.current().deepCopy();
        List<JsonNode> relations = new ArrayList<>(item.relations);

        String previousState = values.path(STATE).asText();
        applyFieldOperations(patch, values, relations);
        if (enforceStateTransitions && !previousState.isBlank()) {
            String next = values.path(STATE).asText();
            if (!isPermittedTransition(previousState, next)) {
                throw ruleValidation("TF401320: Rule Error for field State. Error code: "
                        + "InvalidListValue, TransitionNotAllowed — '" + previousState + "' to '" + next
                        + "'. Invalid fields: " + STATE);
            }
        }

        values.put(CHANGED_DATE, Instant.parse("2026-08-26T13:00:00Z").toString());
        item.revisions.add(values);
        item.relations.clear();
        item.relations.addAll(relations);
        return asWorkItem(item, values, true);
    }

    /**
     * The JSON Patch document, applied the way the API applies it: every
     * operation or none.
     *
     * <p>{@code test} is honoured, and its failure fails the whole document —
     * which is the only thing standing between an index that shifted after the
     * connector read the relations and the wrong link being removed
     * (TFS-10.2).
     */
    private void applyFieldOperations(JsonNode patch, ObjectNode values, List<JsonNode> relations) {
        if (!patch.isArray() || patch.isEmpty()) {
            throw badRequest("VS402337", "A work item is written with a non-empty JSON Patch document.");
        }
        // Applied to copies first, so a refused `test` leaves nothing behind.
        ObjectNode stagedValues = values.deepCopy();
        List<JsonNode> stagedRelations = relations == null ? null : new ArrayList<>(relations);

        for (JsonNode operation : patch) {
            String op = operation.path("op").asText();
            String path = operation.path("path").asText();
            JsonNode value = operation.path("value");

            if (path.startsWith("/fields/")) {
                String field = path.substring("/fields/".length());
                switch (op) {
                    case "add", "replace" -> stagedValues.set(field, value);
                    case "remove" -> stagedValues.remove(field);
                    case "test" -> {
                        if (!stagedValues.path(field).equals(value)) {
                            throw testFailed(path);
                        }
                    }
                    default -> throw badRequest("VS402337", "Unsupported operation '" + op + "'.");
                }
                continue;
            }
            if (path.startsWith("/relations")) {
                if (stagedRelations == null) {
                    throw badRequest("VS402337", "Relations cannot be set at creation time.");
                }
                applyRelationOperation(op, path, value, stagedRelations);
                continue;
            }
            throw badRequest("VS402337", "Unsupported patch path '" + path + "'.");
        }

        values.removeAll();
        values.setAll(stagedValues);
        if (relations != null) {
            relations.clear();
            relations.addAll(stagedRelations);
        }
    }

    private void applyRelationOperation(String op, String path, JsonNode value, List<JsonNode> relations) {
        if (path.equals("/relations/-")) {
            if (!op.equals("add")) {
                throw badRequest("VS402337", "Only 'add' addresses /relations/-.");
            }
            relations.add(value);
            return;
        }
        String tail = path.substring("/relations/".length());
        boolean addressesUrl = tail.endsWith("/url");
        int index;
        try {
            index = Integer.parseInt(addressesUrl ? tail.substring(0, tail.length() - "/url".length()) : tail);
        } catch (NumberFormatException e) {
            throw badRequest("VS402337", "Unsupported relation path '" + path + "'.");
        }
        if (index < 0 || index >= relations.size()) {
            throw badRequest("VS402337",
                    "TF401347: The relation index " + index + " is outside the work item's relations.");
        }
        switch (op) {
            case "remove" -> relations.remove(index);
            case "test" -> {
                JsonNode actual = addressesUrl ? relations.get(index).path("url") : relations.get(index);
                if (!actual.equals(value)) {
                    throw testFailed(path);
                }
            }
            default -> throw badRequest("VS402337", "Unsupported relation operation '" + op + "'.");
        }
    }

    private static boolean isPermittedTransition(String from, String to) {
        if (from.equals(to)) {
            return true;
        }
        return switch (from) {
            case "New" -> to.equals("Active") || to.equals("Removed");
            case "Active" -> to.equals("Resolved") || to.equals("New");
            case "Resolved" -> to.equals("Closed") || to.equals("Active");
            case "Closed" -> to.equals("Active");
            default -> false;
        };
    }

    private JsonNode delete(int id) {
        Item removed = items.remove(id);
        if (removed == null) {
            throw new Refusal(404, "WorkItemTrackingResourceNotFoundException",
                    "TF401232: Work item " + id + " does not exist, or you do not have permissions to read it.");
        }
        ObjectNode deleted = MAPPER.createObjectNode();
        deleted.put("id", id);
        deleted.put("code", 200);
        deleted.put("type", removed.current().path(WORK_ITEM_TYPE).asText());
        deleted.put("deletedDate", "2026-08-26T14:00:00Z");
        return deleted;
    }

    // --------------------------------------------------------------- comments

    /**
     * A comment somebody wrote in TFS, outside the platform.
     *
     * <p>Writing one <b>moves the work item's revision</b>, its {@code
     * System.ChangedDate} and its {@code System.CommentCount} together
     * (measured: a comment <em>is</em> a revision), which is what makes an
     * added comment visible to a poll at all (CMT-7).
     */
    public synchronized String withComment(int workItemId, String html, String authorDisplayName) {
        Item item = required(workItemId);
        ObjectNode comment = MAPPER.createObjectNode();
        int id = nextComment.incrementAndGet();
        comment.put("workItemId", workItemId);
        comment.put("id", id);
        comment.put("version", 1);
        comment.put("text", html);
        ObjectNode author = comment.putObject("createdBy");
        author.put("displayName", authorDisplayName);
        author.put("uniqueName", "TFSSRV\\" + authorDisplayName.replace(" ", ""));
        comment.put("createdDate", Instant.now().toString());
        comment.put("url", workItemUrl(workItemId) + "/comments/" + id);
        comments.computeIfAbsent(workItemId, ignored -> new ArrayList<>()).add(comment);
        reviseForComment(item, workItemId, html);
        return String.valueOf(id);
    }

    /**
     * Removes one, and <b>the count goes down with it</b> (measured) — which is
     * why an unchanged count is not a reason to skip a look (CMT-7.3).
     */
    public synchronized void removeComment(int workItemId, String commentId) {
        List<ObjectNode> onItem = comments.getOrDefault(workItemId, new ArrayList<>());
        onItem.removeIf(comment -> commentId.equals(String.valueOf(comment.path("id").asInt())));
        reviseForComment(required(workItemId), workItemId, null);
    }

    /** The identifiers this collection holds for one work item's comments, oldest first. */
    public synchronized List<String> commentIds(int workItemId) {
        return comments.getOrDefault(workItemId, List.of()).stream()
                .map(comment -> String.valueOf(comment.path("id").asInt()))
                .toList();
    }

    /** Serves comments {@code n} at a time, so the walk has more than one page to make. */
    public void pageCommentsBy(int size) {
        this.commentPageSize = size;
    }

    private void reviseForComment(Item item, int workItemId, String newestText) {
        ObjectNode values = item.current().deepCopy();
        values.put("System.CommentCount", comments.getOrDefault(workItemId, List.of()).size());
        if (newestText != null) {
            values.put("System.History", newestText);
        }
        values.put(CHANGED_DATE, Instant.now().toString());
        item.revisions.add(values);
    }

    /**
     * One page, newest first unless {@code order=asc} — measured, and the
     * reason the connector asks for the order it wants rather than reversing
     * what it got.
     *
     * <p>The {@code continuationToken} is the next element's {@code
     * createdDate}, and the last page carries none.
     */
    private JsonNode listComments(int workItemId, Request request) {
        List<ObjectNode> all = new ArrayList<>(comments.getOrDefault(workItemId, List.of()));
        if (!"asc".equalsIgnoreCase(parameter(request, "order").orElse("desc"))) {
            java.util.Collections.reverse(all);
        }
        int from = 0;
        String token = parameter(request, "continuationToken").orElse(null);
        if (token != null) {
            for (int index = 0; index < all.size(); index++) {
                if (token.equals(all.get(index).path("createdDate").asText())) {
                    from = index;
                    break;
                }
            }
        }
        int size = commentPageSize > 0 ? commentPageSize : all.size();
        int to = Math.min(from + Math.max(size, 1), all.size());

        ObjectNode answer = MAPPER.createObjectNode();
        answer.put("totalCount", all.size());
        answer.put("count", to - from);
        ArrayNode page = answer.putArray("comments");
        all.subList(from, to).forEach(comment -> page.add(comment.deepCopy()));
        if (to < all.size()) {
            answer.put("continuationToken", all.get(to).path("createdDate").asText());
        }
        return answer;
    }

    /**
     * {@code POST …/comments} with {@code {"text":…}} — appending, with a fresh
     * identifier, and <b>the author and date in the request ignored</b> in
     * favour of the caller and now (measured). The same text twice is two
     * comments: there is no identity by content.
     */
    private JsonNode addComment(int workItemId, JsonNode body) {
        required(workItemId);
        String id = withComment(workItemId, body.path("text").asText(""), "Integration Account");
        for (ObjectNode comment : comments.get(workItemId)) {
            if (id.equals(String.valueOf(comment.path("id").asInt()))) {
                return comment.deepCopy();
            }
        }
        throw new IllegalStateException("the comment just written is not there");
    }

    /**
     * Measured: {@code api-version=5.0} is refused outright — the resource
     * exists only as a preview. A fixture that served the plain version would
     * let a connector sharing {@link MsTfsWire#API_VERSION} pass here and carry
     * no comment at all against the collection.
     */
    private static void refuseCommentsAtTheNonPreviewVersion(Request request) {
        String version = parameter(request, "api-version").orElse("");
        if (!version.contains("-preview")) {
            throw badRequest("VssInvalidPreviewVersionException",
                    "The requested REST API version of " + version + " is under preview. To access it,"
                            + " you must specify the -preview flag.");
        }
    }

    // ------------------------------------------------------------ attachments

    private JsonNode uploadAttachment(Request request) {
        String fileName = parameter(request, "fileName").orElseThrow(() ->
                badRequest("VS402337", "An attachment upload names its file."));
        String id = "attachment-" + nextAttachment.incrementAndGet();
        attachments.put(id, request.getBody());
        ObjectNode reference = MAPPER.createObjectNode();
        reference.put("id", id);
        reference.put("url", baseUrl + "/_apis/wit/attachments/" + id + "?fileName=" + fileName);
        return reference;
    }

    private Response downloadAttachment(String id) {
        byte[] content = attachments.get(id);
        if (content == null) {
            throw new Refusal(404, "VssResourceNotFoundException",
                    "TF400813: The attachment " + id + " does not exist.");
        }
        return Response.response()
                .status(200)
                .headers(new HttpHeaders(headersOf(Map.of("Content-Type", "application/octet-stream"))))
                .body(content)
                .build();
    }

    // --------------------------------------------------------------- plumbing

    /**
     * What the collection says about itself and about the caller it
     * authenticated — the answer {@code checkAccess} asks for (TFS-22).
     *
     * <p><b>Transcribed, not recorded.</b> No response of this endpoint was
     * captured from the observed collection; the shape here is the one the REST
     * API documents, and the module's README says so in its
     * observed/transcribed table rather than leaving a reader to assume it was
     * measured.
     */
    private JsonNode connectionData() {
        ObjectNode data = MAPPER.createObjectNode();
        data.put("instanceId", "6f9b8e28-0000-4a44-9a2b-1a1f0d0f0001");
        data.put("deploymentId", "1a1f0d0f-0000-4a44-9a2b-6f9b8e280002");
        data.putObject("authenticatedUser")
                .put("id", "3c1f0d0f-0000-4a44-9a2b-6f9b8e280003")
                .put("providerDisplayName", "the integration account");
        return data;
    }

    private Item required(int id) {
        Item item = items.get(id);
        if (item == null) {
            throw new Refusal(404, "WorkItemTrackingResourceNotFoundException",
                    "TF401232: Work item " + id + " does not exist, or you do not have permissions to read it.");
        }
        return item;
    }

    private static boolean expandsRelations(Request request) {
        return parameter(request, "$expand")
                .map(expand -> expand.equalsIgnoreCase("relations") || expand.equalsIgnoreCase("all"))
                .orElse(false);
    }

    private static Optional<String> parameter(Request request, String name) {
        String url = request.getUrl();
        int mark = url.indexOf('?');
        if (mark < 0) {
            return Optional.empty();
        }
        for (String pair : url.substring(mark + 1).split("&")) {
            String[] parts = pair.split("=", 2);
            if (decode(parts[0]).equals(name)) {
                return Optional.of(parts.length > 1 ? decode(parts[1]) : "");
            }
        }
        return Optional.empty();
    }

    private static Optional<Integer> intParameter(Request request, String name) {
        return parameter(request, name).map(Integer::parseInt);
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private static JsonNode body(Request request) {
        String body = request.getBodyAsString();
        if (body == null || body.isBlank()) {
            return MAPPER.createObjectNode();
        }
        try {
            return MAPPER.readTree(body);
        } catch (IOException e) {
            throw badRequest("VS402337", "The request body is not JSON.");
        }
    }

    private static String between(String statement, String from, String to) {
        int start = indexOfIgnoreCase(statement, from);
        int end = indexOfIgnoreCase(statement, to);
        if (start < 0) {
            return "";
        }
        start += from.length();
        return (end < 0 ? statement.substring(start) : statement.substring(start, end)).trim();
    }

    private static String after(String statement, String keyword) {
        int start = indexOfIgnoreCase(statement, keyword);
        return start < 0 ? "" : statement.substring(start + keyword.length()).trim();
    }

    private static int indexOfIgnoreCase(String haystack, String needle) {
        return haystack.toUpperCase(Locale.ROOT).indexOf(needle.toUpperCase(Locale.ROOT));
    }

    private static Response json(int status, JsonNode body) {
        return Response.response()
                .status(status)
                .headers(new HttpHeaders(headersOf(Map.of("Content-Type", "application/json"))))
                .body(body.toString())
                .build();
    }

    private static List<HttpHeader> headersOf(Map<String, String> headers) {
        return headers.entrySet().stream()
                .map(header -> new HttpHeader(header.getKey(), header.getValue()))
                .toList();
    }

    private static Refusal notFound(String message) {
        return new Refusal(404, "VssResourceNotFoundException", message);
    }

    private static Refusal badRequest(String typeKey, String message) {
        return new Refusal(400, typeKey, message);
    }

    private static Refusal ruleValidation(String message) {
        return new Refusal(400, "RuleValidationException", message);
    }

    private static Refusal testFailed(String path) {
        return new Refusal(400, "VssPropertyValidationException",
                "TF401347: Invalid tree state. The 'test' operation on '" + path + "' failed, so no"
                        + " operation in the document was applied.");
    }

    /**
     * A refusal in the shape TFS serves one: a JSON body carrying
     * {@code typeKey} and {@code message}, and — pointedly — no HTTP status the
     * client library keeps hold of.
     */
    private static final class Refusal extends RuntimeException {

        private final int status;
        private final String typeKey;

        private Refusal(int status, String typeKey, String message) {
            super(message);
            this.status = status;
            this.typeKey = typeKey;
        }

        Response asResponse() {
            ObjectNode body = MAPPER.createObjectNode();
            body.put("$id", "1");
            body.putNull("innerException");
            body.put("message", getMessage());
            body.put("typeName", "Microsoft.TeamFoundation.WorkItemTracking.Server." + typeKey
                    + ", Microsoft.TeamFoundation.WorkItemTracking.Server");
            body.put("typeKey", typeKey);
            body.put("errorCode", 0);
            body.put("eventId", 3200);
            return json(status, body);
        }
    }

    /** One work item: its ordered revisions, and the relations it carries now. */
    private static final class Item {

        private final int id;
        private final List<ObjectNode> revisions = new ArrayList<>();
        private final List<JsonNode> relations = new ArrayList<>();

        private Item(int id, ObjectNode initial) {
            this.id = id;
            this.revisions.add(initial);
        }

        private ObjectNode current() {
            return revisions.get(revisions.size() - 1);
        }
    }

}
