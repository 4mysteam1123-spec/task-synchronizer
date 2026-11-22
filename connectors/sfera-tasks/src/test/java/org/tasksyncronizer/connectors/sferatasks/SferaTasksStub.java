package org.tasksyncronizer.connectors.sferatasks;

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
import com.github.tomakehurst.wiremock.http.QueryParameter;
import com.github.tomakehurst.wiremock.http.Request;
import com.github.tomakehurst.wiremock.http.Response;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * sferaTasks, as far as this connector is concerned: a real HTTP server behind
 * WireMock, serving the six endpoints {@link SferaTasksConnector} speaks to —
 * <b>in the shapes a running instance actually answered with</b>.
 *
 * <p>Every shape here comes from {@code src/test/resources/recorded/}: the
 * catalogues are served straight out of those files, and the page envelope,
 * the entity payload, the state machine behind deletion and the query
 * refusals are modelled on what the recordings show. Where the published
 * OpenAPI document and a recording disagreed, the recording won (SFERA-16).
 *
 * <p>A fake rather than a set of canned stubs, because the properties under
 * test are about what happens <em>between</em> requests — an entity updated
 * between two page reads, a same-instant group spanning a page boundary, a
 * listing resumed by a fresh connector, a deletion interrupted between its two
 * steps. Canned responses can be made to demonstrate any of those by
 * construction, which is precisely why they would prove nothing.
 *
 * <p>It runs inside WireMock rather than standalone so the request journal
 * stays available: the D99 prohibition ("no full-entity overwrite") and D90
 * ("no credential on the wire") are only observable in the requests the
 * connector issued, not in anything it returns.
 *
 * <p>Four behaviours are worth naming, because a connector built against a
 * politer fake passes and then loses records in production:
 *
 * <ul>
 *   <li><b>The page envelope carries no {@code last}</b>, and an empty result
 *       omits {@code content} altogether (D-SF5).</li>
 *   <li><b>{@code updateDate} is stored with a fraction and served without
 *       one</b>, so an equality predicate built from a served value matches
 *       nothing (D-SF14).</li>
 *   <li><b>There is no server-side tiebreak.</b> A second sort key is ignored,
 *       and {@link #rotateTiesEachListing()} makes the fixture reorder each
 *       same-instant group per request — a connector discarding by id
 *       comparison rather than by membership then loses records (D-SF6).</li>
 *   <li><b>Deletion is two steps</b>, {@code Archived} then {@code Deleted},
 *       and each step refuses a repeat differently (D-SF3).</li>
 * </ul>
 */
final class SferaTasksStub implements ResponseTransformerV2 {

    static final String NAME = "sfera-tasks";
    static final String ENTITIES_PATH = "/api/v1/entities";
    static final String ATTACHMENTS_PATH = "/api/v1/attachments";
    /** What {@code checkAccess} asks for: the account the configured token belongs to (SFERA-19). */
    static final String CURRENT_USER_PATH = "/api/v1/users/current-user";

    /** The instance's own default page size, applied to a listing that names none. */
    static final int DEFAULT_PAGE_SIZE = 20;

    static final String NORMAL = "Normal";
    static final String ARCHIVED = "Archived";
    static final String DELETED = "Deleted";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * The recorded catalogues, kept for the one thing that still reads them:
     * every field code they name is a QL identifier the instance knows. The
     * connector no longer asks for a catalogue at all — schema discovery is
     * gone from the contract (CONN-3, removed) — so these are no longer served
     * over HTTP.
     */
    private static final List<JsonNode> SYSTEM_FIELDS = Recorded.contentOf(
            "catalogs/system-fields-page0.json",
            "catalogs/system-fields-page1.json",
            "catalogs/system-fields-page2.json");
    private static final List<JsonNode> CUSTOM_FIELDS = Recorded.contentOf("catalogs/custom-fields.json");

    /** Every field code the two catalogues name — and so every QL identifier the instance knows. */
    private static final Set<String> KNOWN_IDENTIFIERS = codesOf(SYSTEM_FIELDS, CUSTOM_FIELDS);

    /** The two {@code kind: link} fields measured against the running system (2026-09-23). */
    static final String RELATIONS_FIELD = "relations";
    static final String CHILDREN_FIELD = "children";
    private static final List<String> LINK_FIELDS = List.of(RELATIONS_FIELD, CHILDREN_FIELD);

    /** A process link's own identifier, which the instance issues and a child has none of. */
    static final String RELATION_ID = "relationId";

    /**
     * The relation types this instance's catalogue carries — a fixture's
     * declaration of somebody else's catalogue, and the only reason it is here
     * is that a type outside it is refused «Тип связи … не существует»
     * (measured 2026-09-23). The four are the two the recordings show
     * ({@code entity/PPTS-16-relation-source.json},
     * {@code entity/PPTS-2-mirrored-relation.json}) and the two the flows
     * write. The connector checks no catalogue and must not (D104): this
     * refusal is the only thing that tells a flow's author the type in their
     * document does not exist.
     */
    private static final Set<String> RELATION_TYPES =
            Set.of("blocks", "isBlockedBy", "relatedTo", "duplicates");

    /** The entity's stored change time, at the precision the wire never shows (D-SF14). */
    private final Map<String, Instant> storedChangeTimes = new LinkedHashMap<>();

    private final Map<String, ObjectNode> entities = new LinkedHashMap<>();

    private final SferaTasksQl ql = new SferaTasksQl(KNOWN_IDENTIFIERS);
    private final AtomicInteger createdNumbers = new AtomicInteger();
    /** Comment identifiers, which the instance issues per comment and never reuses. */
    private final AtomicInteger nextCommentId = new AtomicInteger(19);
    /** Relation identifiers, issued by the instance per link and never reused. */
    private final AtomicInteger nextRelationId = new AtomicInteger();
    private final AtomicInteger listings = new AtomicInteger();

    /** Applied to one upcoming response and then discarded, for failure classification. */
    private volatile Integer nextStatusOverride;

    /** How many responses go through untouched before {@link #nextStatusOverride} lands. */
    private final AtomicInteger responsesBeforeOverride = new AtomicInteger();

    /** Served instead of the injected error envelope, when a test names one. */
    private volatile String nextBodyOverride;

    /** The next creation is accepted but answered without a number. */
    private volatile boolean omitNumberOnNextCreate;

    /** Whether creation demands the four fields the live instance demands (D-SF16). */
    private volatile boolean createRequirementsEnforced = true;

    /** Whether each same-instant group comes back in a different order each listing. */
    private volatile boolean rotateTies;

    /** The largest {@code size} this instance honours, as a deployment cap would set it. */
    private volatile int pageSizeCap = Integer.MAX_VALUE;

    // --------------------------------------------------------------- fixture

    static WireMockServer startServing(SferaTasksStub stub) {
        WireMockServer server = new WireMockServer(
                WireMockConfiguration.options().dynamicPort().extensions(stub));
        server.start();
        server.stubFor(WireMock.any(WireMock.anyUrl())
                .willReturn(WireMock.aResponse().withTransformers(NAME)));
        return server;
    }

    /** An entity sferaTasks already holds, in state {@code Normal}. */
    SferaTasksStub seed(String number, Instant changedAt, Map<String, String> fields) {
        return seed(number, changedAt, NORMAL, fields);
    }

    SferaTasksStub seed(String number, Instant changedAt, String state, Map<String, String> fields) {
        ObjectNode entity = MAPPER.createObjectNode();
        entity.put("number", number);
        entity.put("area", "PPTS");
        entity.put("type", "task");
        entity.put("status", "created");
        entity.put("state", state);
        entity.put("priority", "average");
        entity.put("createDate", wireTime(changedAt));
        entity.put("createdBy", "system_tasks_user");
        entity.put("updatedBy", "system_tasks_user");
        entity.put("rank", "0|qzzzzr:");
        // The nineteen keys VmEntity declares none of, as a single read serves
        // them (recorded/entity/PPTS-1.json). A fixture serving only what the
        // schema declares would let a connector reading one of these pass here
        // and fail against the system.
        entity.putArray("children");
        entity.putArray("relations");
        entity.putArray("checklists");
        entity.putArray("attachments");
        entity.putArray("comments");
        entity.putArray("slaCounter");
        entity.putArray("externalLinks");
        entity.putArray("history");
        entity.putArray("label");
        entity.putArray("component");
        entity.putArray("closedSprints");
        entity.putArray("path").addObject().put("number", number).put("type", "task");
        entity.put("directLink", "https://localhost/tasks/task/" + number);
        entity.putObject("securityLevel").put("identifier", "default");
        entity.putObject("worklog");
        // The five interface affordances every payload carries: computed flags
        // about what a UI may offer, not data (D-SF12, SFERA-14).
        entity.putObject("cloneEntityAction").put("cloneEntityAction", true);
        entity.putObject("exportEntityAction").put("exportEntityAction", true);
        entity.putObject("createChildEntityAction").put("createChildEntityAction", true);
        entity.putObject("createRelatedEntityAction").put("createRelatedEntityAction", true);
        entity.putObject("isAllChecklistsCompleted").put("isAllChecklistsCompleted", false);
        entity.put("id", String.valueOf(127 + entities.size()));
        fields.forEach(entity::put);
        entities.put(number, entity);
        changeTime(number, changedAt);
        return this;
    }

    /**
     * Whether the instance already holds this element on that field.
     *
     * <p>{@code path} and not {@code withArray}: the second <em>creates</em>
     * the array when the field is absent, so asking the question would change
     * the answer to a later one — a payload that carries {@code "children": []}
     * where the entity declared no such key. Every entity this fixture holds
     * declares both link fields today, so nothing observes it; a predicate that
     * writes is a hazard on the day one does not.
     */
    boolean holdsLink(String number, String field, JsonNode element) {
        return holdsRelation(entities.get(number).path(field), element);
    }

    /** A link this instance already holds, stamped as the instance stamps one. */
    SferaTasksStub seedLink(String number, String field, JsonNode element) {
        ArrayNode present = entities.get(number).withArray(field);
        if (RELATIONS_FIELD.equals(field) && element.isObject()) {
            ObjectNode stored = ((ObjectNode) element).deepCopy();
            stored.put(RELATION_ID, nextRelationId.incrementAndGet());
            present.add(stored);
            return this;
        }
        present.add(element);
        return this;
    }

    /** The next response, whatever it would have been, comes back with this status. */
    void answerNextWith(int status) {
        answerAfterWith(0, status);
    }

    /**
     * Lets {@code letThrough} responses past and then injects this status.
     *
     * <p>For a failure on the <em>second</em> step of a two-step write, where
     * what the first step answered is part of what is under test.
     */
    void answerAfterWith(int letThrough, int status) {
        this.responsesBeforeOverride.set(letThrough);
        this.nextBodyOverride = null;
        this.nextStatusOverride = status;
    }

    /**
     * The next response comes back with this status and <em>these bytes</em>.
     *
     * <p>For an answer that is well-formed and says nothing — what something
     * standing in front of the instance answers, as opposed to the instance
     * itself refusing. {@link #answerNextWith} cannot express it: it injects an
     * error envelope, which is a body that does say something.
     */
    void answerNextWithBody(int status, String body) {
        this.responsesBeforeOverride.set(0);
        this.nextBodyOverride = body;
        this.nextStatusOverride = status;
    }

    /** The next creation succeeds but answers without a number, as a broken API would. */
    void omitNumberOnNextCreate() {
        this.omitNumberOnNextCreate = true;
    }

    /**
     * Stops the fixture demanding {@code name}/{@code type}/{@code area}/{@code
     * priority} on creation.
     *
     * <p>For the compliance suite alone, which states outright that it checks
     * nothing about an external system's semantics — "whether a Jira transition
     * is legal, whether a CRM requires an owner — those are that connector's own
     * tests" — and creates with the single field it was handed. The requirement
     * itself is exercised by this module's own write tests, where it belongs.
     */
    void acceptAnyCreation() {
        this.createRequirementsEnforced = false;
    }

    /**
     * Returns each same-instant group in a different rotation on every listing.
     *
     * <p>Permitted by an API that offers no tiebreak, and fatal to a connector
     * that discards an already-read prefix by comparing ids (D-SF6).
     */
    void rotateTiesEachListing() {
        this.rotateTies = true;
    }

    /**
     * Caps {@code size} the way a deployment does, serving at most this many
     * records however many are asked for.
     *
     * <p>A Spring {@code max-page-size} is one line of configuration, and no
     * recording establishes that the running instance has none: nothing ever
     * asked it for more than thirty, while a deployed connector asks for a
     * hundred. Without this knob the fixture honours any {@code size}
     * unconditionally and cannot expose the assumption even in principle — so a
     * connector reading exhaustion out of "fewer came back than I asked for"
     * passes here and reports every side fully read after one capped page.
     *
     * <p>The offset is computed from the capped size, as Spring computes it, so
     * {@code page} keeps addressing consecutive slices.
     */
    void capPageSizeAt(int cap) {
        this.pageSizeCap = cap;
    }

    void touch(String number, Instant changedAt) {
        changeTime(number, changedAt);
    }

    Optional<ObjectNode> entity(String number) {
        return Optional.ofNullable(entities.get(number))
                .filter(entity -> !DELETED.equals(entity.path("state").asText()));
    }

    /** Every entity the instance still shows, deleted ones excluded (D-SF11). */
    List<String> visibleNumbers() {
        return entities.values().stream()
                .filter(entity -> !DELETED.equals(entity.path("state").asText()))
                .map(entity -> entity.get("number").asText())
                .toList();
    }

    private void changeTime(String number, Instant changedAt) {
        storedChangeTimes.put(number, changedAt);
        entities.get(number).put("updateDate", wireTime(changedAt));
    }

    /**
     * What the wire shows: the stored instant truncated to the second. The
     * fraction is kept only in {@link #storedChangeTimes}, which is what makes
     * {@code updateDate = <a value this API served>} match nothing (D-SF14).
     */
    private static String wireTime(Instant changedAt) {
        return changedAt.truncatedTo(ChronoUnit.SECONDS).toString();
    }

    // ----------------------------------------------------------- attachments

    /**
     * The attachment store, flat and by {@code storageId} — a blob belongs to
     * the instance rather than to an entity, which is why one may be attached
     * to several.
     *
     * <p>Modelled on {@code recorded/attachments/} (captured 2026-09-16): a
     * fresh identifier per upload, an upload answering with the metadata an
     * attach has to send back, a {@code size} in kilobytes, and an identifier
     * the store does not hold accepted by the attach and refused by the
     * download. {@code SferaTasksFixtureFidelityTest} replays the recorded
     * attach sequence against this fixture.
     */
    private final Map<String, byte[]> blobs = new LinkedHashMap<>();

    private final AtomicInteger nextStorageId = new AtomicInteger();

    private final AtomicInteger nextAttachmentId = new AtomicInteger();

    private Response storeBlob(Request request) {
        byte[] body = request.getBody();
        String storageId = "00000000-0000-4000-8000-" + String.format("%012d", nextStorageId.incrementAndGet());
        byte[] content = multipartPayload(body);
        blobs.put(storageId, content);
        String name = multipartFileName(body);
        int dot = name.lastIndexOf('.');
        return answer(200, MAPPER.createObjectNode()
                .put("name", name)
                .put("fileType", dot >= 0 ? name.substring(dot + 1) : "undefined")
                // Kilobytes, rounded down: 0 for the recorded 26-byte file.
                .put("size", content.length / 1024)
                .put("storageId", storageId));
    }

    private Response serveBlob(String storageId) {
        byte[] content = blobs.get(storageId);
        if (content == null) {
            // The whole reason an attach of an unknown storageId is not caught
            // at the attach: it answers 200 there and 404 only here.
            return answer(404, error("Вложение с идентификатором " + storageId + " не найдено"));
        }
        return Response.response()
                .status(200)
                .headers(new HttpHeaders(
                        HttpHeader.httpHeader("Content-Type", "application/octet-stream"),
                        HttpHeader.httpHeader("Content-Length", String.valueOf(content.length))))
                .body(content)
                .build();
    }

    /** The {@code filename} a {@code multipart/form-data} part declares. */
    private static String multipartFileName(byte[] body) {
        String text = new String(body, StandardCharsets.UTF_8);
        int headersEnd = text.indexOf("\r\n\r\n");
        String headers = headersEnd < 0 ? text : text.substring(0, headersEnd);
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("filename=\"([^\"]*)\"").matcher(headers);
        return matcher.find() ? matcher.group(1) : "file";
    }

    /** The one part of a {@code multipart/form-data} body this fixture is handed. */
    private static byte[] multipartPayload(byte[] body) {
        String text = new String(body, StandardCharsets.ISO_8859_1);
        int headersEnd = text.indexOf("\r\n\r\n");
        int trailer = text.lastIndexOf("\r\n--");
        if (headersEnd < 0 || trailer < headersEnd) {
            return body;
        }
        return text.substring(headersEnd + 4, trailer).getBytes(StandardCharsets.ISO_8859_1);
    }

    // ------------------------------------------------------------- transport

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public Response transform(Response response, ServeEvent serveEvent) {
        Request request = serveEvent.getRequest();
        Integer override = nextStatusOverride;
        if (override != null && responsesBeforeOverride.getAndDecrement() <= 0) {
            nextStatusOverride = null;
            String body = nextBodyOverride;
            nextBodyOverride = null;
            return body != null ? answer(override, body) : answer(override, error("injected " + override));
        }
        try {
            return route(request);
        } catch (SferaTasksQl.Refused e) {
            return answer(400, error(e.getMessage()));
        } catch (RuntimeException e) {
            return answer(500, error(String.valueOf(e.getMessage())));
        }
    }

    private Response route(Request request) {
        String path = request.getUrl().split("\\?", 2)[0];
        String method = request.getMethod().getName();

        if (path.equals(CURRENT_USER_PATH) && method.equals("GET")) {
            return answer(200, Recorded.json("catalogs/current-user.json"));
        }
        if (path.equals(ENTITIES_PATH) && method.equals("GET")) {
            return list(request);
        }
        if (path.equals(ENTITIES_PATH) && method.equals("POST")) {
            return create(request);
        }
        if (path.startsWith(ENTITIES_PATH + "/") && attributeIn(path) != null
                && method.equals("GET")) {
            // One attribute rather than the whole entity — the shape
            // `…/attributes/comments` was already measured in, and `relations`
            // and `children` answer the same way.
            return attribute(numberIn(path), attributeIn(path));
        }
        if (path.startsWith(ENTITIES_PATH + "/") && addressedElementIn(path) != null
                && method.equals("DELETE")) {
            // Measured: removal is its own call, addressed by the identifier
            // this system uses for the element — `relationId` for a process
            // link, the target's number for a child — and answers 204.
            return detachElement(numberIn(path), addressedElementIn(path)[0], addressedElementIn(path)[1]);
        }
        if (path.startsWith(ENTITIES_PATH + "/") && method.equals("GET")) {
            return one(numberIn(path));
        }
        if (path.startsWith(ENTITIES_PATH + "/") && method.equals("PATCH")) {
            return patch(numberIn(path), request);
        }
        if (path.equals(ATTACHMENTS_PATH + "/upload") && method.equals("POST")) {
            return storeBlob(request);
        }
        if (path.startsWith(ATTACHMENTS_PATH + "/") && method.equals("GET")) {
            return serveBlob(path.substring((ATTACHMENTS_PATH + "/").length()));
        }
        return answer(404, error("no such endpoint: " + method + " " + path));
    }

    /**
     * The listing endpoint: one {@code query} in sferaTasks' own QL, Spring's
     * {@code page}/{@code size}, and a {@code sort} whose <em>second</em> key is
     * dropped on the floor exactly as the instance drops it.
     *
     * <p>Deleted entities are invisible to every query, including one naming
     * {@code Deleted} — that is what makes deletion undetectable here (D-SF11).
     * Archived ones are invisible unless the query names their state, which is
     * why the connector names states on every listing (D-SF3).
     */
    private Response list(Request request) {
        listings.incrementAndGet();
        int page = intParam(request, "page", 0);
        int size = honouredSize(intParam(request, "size", DEFAULT_PAGE_SIZE));
        String query = stringParam(request, "query");

        List<ObjectNode> matching = new ArrayList<>();
        for (ObjectNode entity : entities.values()) {
            String state = entity.path("state").asText();
            if (DELETED.equals(state)) {
                continue;
            }
            if (ARCHIVED.equals(state) && !namesState(query)) {
                continue;
            }
            if (ql.matches(query, entity, storedChangeTimes.get(entity.get("number").asText()))) {
                matching.add(entity);
            }
        }
        matching = sorted(matching, request);

        int start = Math.min(page * size, matching.size());
        int end = Math.min(start + size, matching.size());
        ObjectNode body = MAPPER.createObjectNode();
        if (start < end) {
            ArrayNode content = body.putArray("content");
            matching.subList(start, end).forEach(entity -> content.add(projected(entity)));
        }
        // No `last`. An exhausted listing is one whose page came back short —
        // or, when the count divides evenly, one more request answering with no
        // `content` key at all (D-SF5).
        body.put("number", page);
        body.put("totalElements", matching.size());
        body.put("totalPages", (int) Math.ceil(matching.size() / (double) size));
        body.put("size", size);
        return answer(200, body);
    }

    /** As much of the {@code size} asked for as this instance is configured to serve. */
    private int honouredSize(int asked) {
        return Math.min(asked, pageSizeCap);
    }

    /** Whether the query subscribes to entity states at all. */
    private static boolean namesState(String query) {
        return query != null && query.contains("state ");
    }

    /**
     * Ascending on the <em>first</em> sort key only. A second key is accepted
     * and ignored, which is what leaves a same-instant group in an order the
     * caller cannot request (D-SF6, {@code sorting/updateDate-then-id-asc.json}).
     */
    private List<ObjectNode> sorted(List<ObjectNode> matching, Request request) {
        QueryParameter sort = request.queryParameter("sort");
        String key = sort.isPresent() ? sort.firstValue().split(",")[0] : null;
        if (key == null) {
            return matching;
        }
        Comparator<ObjectNode> order = key.equals("updateDate")
                ? Comparator.comparing(entity -> storedChangeTimes.get(entity.get("number").asText())
                        .truncatedTo(ChronoUnit.SECONDS))
                : Comparator.comparing(entity -> entity.path(key).asText());
        List<ObjectNode> ordered = new ArrayList<>(matching);
        ordered.sort(order);
        return rotateTies ? withTiesRotated(ordered, key) : ordered;
    }

    /** Each same-instant run rotated by one more position on every listing. */
    private List<ObjectNode> withTiesRotated(List<ObjectNode> ordered, String key) {
        if (!key.equals("updateDate")) {
            return ordered;
        }
        List<ObjectNode> rotated = new ArrayList<>();
        int at = 0;
        while (at < ordered.size()) {
            int end = at;
            String instant = ordered.get(at).path("updateDate").asText();
            while (end < ordered.size() && ordered.get(end).path("updateDate").asText().equals(instant)) {
                end++;
            }
            List<ObjectNode> group = new ArrayList<>(ordered.subList(at, end));
            int by = listings.get() % Math.max(1, group.size());
            for (int index = 0; index < group.size(); index++) {
                rotated.add(group.get((index + by) % group.size()));
            }
            at = end;
        }
        return rotated;
    }

    /**
     * {@code GET …/attributes/comments} → {@code {"comments":[…]}}
     * ({@code attribute-read-200.json}).
     *
     * <p>A record this system does not hold answers 404 here as everywhere,
     * which is what keeps «no such record» from arriving as «no comments».
     */
    /**
     * {@code GET …/attributes/{field}} — that field alone, under its own key.
     *
     * <p>Measured for {@code comments} and, on 2026-09-23, for {@code
     * relations} and {@code children}: the answer is the attribute wrapped in
     * an object, never the whole entity. A fixture serving the whole entity
     * would let a connector read a key the subresource does not carry and pass
     * here while failing against the system.
     */
    private Response attribute(String number, String field) {
        return entity(number)
                .map(entity -> {
                    ObjectNode body = MAPPER.createObjectNode();
                    // An array even where the entity carries no such key:
                    // `attribute-read-200.json` holds `comments` as an array,
                    // and `path` on an absent key serialises as `null`. The
                    // connector reads both the same way today; a future
                    // `isArray()` in front of the read would diverge from the
                    // system precisely where this fixture exists to agree.
                    body.set(field, entity.has(field)
                            ? entity.path(field).deepCopy()
                            : MAPPER.createArrayNode());
                    return answer(200, body);
                })
                .orElseGet(() -> answer(404, error("Сущность с номером " + number + " не найдена")));
    }

    /**
     * {@code DELETE …/attributes/{field}/{address}} → {@code 204}, the one way
     * an element leaves a link field: an empty list clears nothing, and a list
     * without the element merely appends the rest.
     *
     * <p>The address is the identifier the system itself uses — a process
     * link's own {@code relationId}, a child's target number — which is why it
     * has to come out of a read rather than out of the canonical value.
     */
    private Response detachElement(String number, String field, String address) {
        ObjectNode entity = entities.get(number);
        if (entity == null || DELETED.equals(entity.path("state").asText())) {
            return answer(404, error("Сущность с номером " + number + " не найдена"));
        }
        ArrayNode present = entity.withArray(field);
        ArrayNode kept = MAPPER.createArrayNode();
        boolean removed = false;
        for (JsonNode candidate : present) {
            if (!removed && address.equals(addressOf(candidate))) {
                removed = true;
                continue;
            }
            kept.add(candidate);
        }
        if (!removed) {
            // Measured 2026-09-24 (`relations/detach-again-400.json`,
            // `children-detach-again-400.json`): removing an element that is
            // not there is REFUSED, not taken as the postcondition already
            // reached. The connector never sends one — it removes only what its
            // own read showed — so this is reachable by a race alone, and it is
            // reproduced so that a connector which stopped filtering meets here
            // what it would meet against the instance.
            return answer(400, error("Entity with id: " + entity.path("id").asText()
                    + " (code: " + field + ") contains non-clearable attributes: " + address));
        }
        entity.set(field, kept);
        // Measured 2026-09-24, and the two link fields DIFFER: removing a
        // process link leaves `updateDate` where it was
        // (`relations/host-before-detach.json` → `host-after-detach.json`, and
        // the same on the other end, which loses the inverse), while removing a
        // child moves it (`relations/parent-before-detach.json` →
        // `parent-after-detach.json`). So a link removal in sferaTasks is
        // invisible to polling exactly where a process link is concerned — the
        // shape LINK-19 already rests on for attachments — and visible for the
        // hierarchy. Reproduced rather than smoothed over: a fixture that moved
        // the time for both would hide the invisible case, which is the one
        // that costs.
        if (CHILDREN_FIELD.equals(field)) {
            changeTime(number, Instant.now());
        }
        return answer(204, "");
    }

    /** How this system addresses one element: its own identifier, or itself. */
    private static String addressOf(JsonNode element) {
        if (element.isObject()) {
            return element.hasNonNull(RELATION_ID) ? element.path(RELATION_ID).asText() : null;
        }
        return element.asText();
    }

    /**
     * A comment somebody wrote in sferaTasks, outside the platform.
     *
     * <p>Adding one moves the entity's {@code updateDate}, measured
     * ({@code host-before.json} → {@code host-after-add.json}), which is what
     * makes a new comment visible to a poll at all (CMT-7).
     */
    SferaTasksStub withComment(String number, String text, String author) {
        ObjectNode entity = entities.get(number);
        ObjectNode comment = entity.withArray("comments").addObject();
        comment.put("id", nextCommentId.incrementAndGet());
        comment.put("text", text);
        comment.put("createDate", wireTime(Instant.now()));
        comment.put("author", author);
        changeTime(number, Instant.now());
        return this;
    }

    private Response one(String number) {
        return entity(number)
                .map(entity -> answer(200, entity.deepCopy()))
                .orElseGet(() -> answer(404, error("Сущность с номером " + number + " не найдена")));
    }

    /**
     * Creation, with the four fields the live instance demands and the schema
     * declares two of (D-SF16), and its refusal of a field it does not know.
     */
    private Response create(Request request) {
        ObjectNode submitted = body(request);
        if (createRequirementsEnforced) {
            Optional<Response> refusal = refuseIncompleteCreation(submitted);
            if (refusal.isPresent()) {
                return refusal.get();
            }
        }
        Optional<String> unknown = firstUnknownFieldOf(submitted);
        if (unknown.isPresent()) {
            return answer(400, error("Пользовательское поле с кодом '" + unknown.get()
                    + "' не привязано к сущности с кодом 'task'"));
        }

        String number = "PPTS-" + (100 + createdNumbers.incrementAndGet());
        seed(number, Instant.now(), Map.of());
        ObjectNode stored = entities.get(number);
        // Whatever shape the draft carried, kept as it arrived: a fixture that
        // flattened an array here would hide a connector sending one.
        submitted.properties().forEach(entry -> stored.set(entry.getKey(), entry.getValue()));
        ObjectNode created = stored.deepCopy();
        if (omitNumberOnNextCreate) {
            omitNumberOnNextCreate = false;
            created.remove("number");
        }
        return answer(201, created);
    }

    private Optional<Response> refuseIncompleteCreation(ObjectNode submitted) {
        if (!submitted.hasNonNull("type")) {
            return Optional.of(answer(400, error("Некорректный запрос: Validation failed for argument [0]"
                    + " ... Field error in object 'vmCreateEntity' on field 'type'")));
        }
        if (!submitted.hasNonNull("area")) {
            return Optional.of(answer(400,
                    error("Некорректный запрос: Area must be defined for status model determination.")));
        }
        if (!submitted.hasNonNull("priority")) {
            return Optional.of(answer(400, error("Атрибут 'priority' обязательный")));
        }
        if (!submitted.hasNonNull("name")) {
            return Optional.of(answer(400, error("Атрибут 'name' обязательный")));
        }
        return Optional.empty();
    }

    private Optional<String> firstUnknownFieldOf(ObjectNode submitted) {
        List<String> names = new ArrayList<>();
        submitted.fieldNames().forEachRemaining(names::add);
        return names.stream().filter(name -> !KNOWN_IDENTIFIERS.contains(name)).findFirst();
    }

    /**
     * Partial update, including the lifecycle transitions deletion is made of:
     * {@code Normal → Archived → Deleted}, with the direct step refused and each
     * repeat refused in its own way (D-SF3).
     */
    private Response patch(String number, Request request) {
        ObjectNode entity = entities.get(number);
        if (entity == null || DELETED.equals(entity.path("state").asText())) {
            return answer(404, error("Сущность с номером " + number + " не найдена"));
        }
        ObjectNode submitted = body(request);
        Optional<String> unknown = firstUnknownFieldOf(submitted);
        if (unknown.isPresent()) {
            return answer(400, error("Пользовательское поле с кодом '" + unknown.get()
                    + "' не привязано к сущности с кодом 'task'"));
        }
        Optional<Response> attachRefusal = refuseIncompleteAttachment(submitted);
        if (attachRefusal.isPresent()) {
            return attachRefusal.get();
        }
        Optional<Response> linkRefusal = refuseUnacceptableLinkWrite(entity, submitted);
        if (linkRefusal.isPresent()) {
            return linkRefusal.get();
        }
        if (submitted.has("state")) {
            Optional<Response> refusal = refuseIllegalTransition(number, entity, submitted.path("state").asText());
            if (refusal.isPresent()) {
                return refusal.get();
            }
        }
        submitted.properties().forEach(entry -> applyOne(entity, entry.getKey(), entry.getValue()));
        changeTime(number, Instant.now());
        return answer(200, entity.deepCopy());
    }

    /**
     * Recorded ({@code attach-storage-id-only-400.json}): {@code name} and
     * {@code size} are {@code NOT NULL} in the instance's own table, so an
     * attach naming a {@code storageId} alone is refused, and nothing of the
     * patch is applied.
     */
    private static Optional<Response> refuseIncompleteAttachment(ObjectNode submitted) {
        for (JsonNode element : submitted.path("attachments")) {
            for (String column : List.of("name", "size")) {
                if (!element.hasNonNull(column)) {
                    return Optional.of(answer(400, error("Некорректный запрос: ERROR: null value in column \""
                            + column + "\" of relation \"attachments\" violates not-null constraint")));
                }
            }
        }
        return Optional.empty();
    }

    /**
     * The four refusals measured on a link write (2026-09-23, re-taken with
     * recordings on 2026-09-24), every one of which turns down the <b>whole</b>
     * patch rather than one element.
     *
     * <p>The wrapper {@code {"add": […], "remove": […]}} is refused whatever it
     * holds — identifiers or objects — so a stub accepting it would check
     * nothing at all; the list of elements is the only shape taken. It is the
     * one refusal here the instance answers in <b>Spring's own envelope</b>
     * rather than its {@code {message, traceId}} one, because the body never
     * parses into the request type at all
     * ({@code relations/wrapper-add-remove-objects-400.json}) — reproduced,
     * since a connector reading a refusal out of {@code message} alone would
     * find nothing there.
     *
     * <p>A repeat of an existing <b>process link</b> is refused
     * ({@code «Такая связь уже существует»}), and a repeat of an existing
     * <b>child</b> is not. The asymmetry is the system's and is reproduced here
     * precisely because the connector must not depend on it: it filters for
     * both fields.
     *
     * <p>The remaining two guard the {@code type} inside each element: absent,
     * and unknown to the instance's catalogue. They are what a projection down
     * to a bare target, or a normalization that dropped the type, would meet
     * against the running system on every link of every record — and would meet
     * nowhere else, which is why the texts are the measured ones.
     */
    private static Optional<Response> refuseUnacceptableLinkWrite(ObjectNode entity, ObjectNode submitted) {
        for (String field : LINK_FIELDS) {
            JsonNode sent = submitted.get(field);
            if (sent == null) {
                continue;
            }
            if (sent.isObject() && (sent.has("add") || sent.has("remove"))) {
                return Optional.of(answer(400, problemDetail("/api/v1/entities/"
                        + entity.path("number").asText())));
            }
            if (!RELATIONS_FIELD.equals(field)) {
                continue;
            }
            for (JsonNode element : sent) {
                if (!element.hasNonNull("type")) {
                    return Optional.of(answer(400, error("Некорректный запрос: 400 BAD_REQUEST \"0 ["
                            + field + "]: Relation type is not present\"")));
                }
                if (!RELATION_TYPES.contains(element.path("type").asText())) {
                    return Optional.of(answer(400, error("Тип связи '"
                            + element.path("type").asText() + "' не существует")));
                }
                // `path` and never `withArray`: a check that writes is a check
                // that has changed what the next request sees.
                if (holdsRelation(entity.path(field), element)) {
                    return Optional.of(answer(400, error("Такая связь уже существует")));
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Sameness as this system judges it: «Такая связь уже существует» is about
     * the link a request named, matched against what the entity holds.
     *
     * <p>On what the request <b>named</b>, and not on «the held element apart
     * from {@code relationId}»: the schema this system publishes for
     * {@code relations} declares {@code properties} beside the identifier
     * ({@code catalogs/entity-type-task-attributes.json}), omitted only while
     * empty, so a held element legitimately carries keys no request ever sends.
     * Judged the other way round, this fixture would <em>accept</em> a repeat
     * the running system turns down — and a connector that had stopped
     * filtering would pass here and refuse every patch against the stand.
     */
    private static boolean holdsRelation(JsonNode present, JsonNode element) {
        for (JsonNode candidate : present) {
            if (sameLink(candidate, element)) {
                return true;
            }
        }
        return false;
    }

    private static boolean sameLink(JsonNode held, JsonNode named) {
        if (!named.isObject() || !held.isObject() || named.isEmpty()) {
            return held.equals(named);
        }
        for (Map.Entry<String, JsonNode> declared : named.properties()) {
            if (!declared.getValue().equals(held.path(declared.getKey()))) {
                return false;
            }
        }
        return true;
    }

    private Optional<Response> refuseIllegalTransition(String number, ObjectNode entity, String target) {
        String current = entity.path("state").asText();
        if (DELETED.equals(target) && !ARCHIVED.equals(current)) {
            return Optional.of(answer(400, error("Некорректный запрос: 400 BAD_REQUEST \"0 [state]: Entity with"
                    + " number = " + number + " cannot be deleted unless it is archived\"")));
        }
        if (ARCHIVED.equals(target) && ARCHIVED.equals(current)) {
            return Optional.of(answer(400, error("Сущность с номером " + number + " уже архивирована")));
        }
        return Optional.empty();
    }

    /**
     * What an {@code attachments} patch leaves on the entity, as the recordings
     * show it rather than as any documented semantics: onto an entity holding
     * <b>exactly one</b> attachment the elements sent are added to it
     * ({@code attach-single-onto-one-adds-200.json}); onto any other the
     * elements sent <b>replace</b> the collection
     * ({@code attach-single-onto-two-replaces-200.json},
     * {@code attach-empty-clears-200.json}). The full set is therefore the one
     * form that leaves exactly what was sent. An element whose {@code
     * storageId} is already held keeps its row, so a repeat adds nothing.
     */
    private ArrayNode attached(ArrayNode present, JsonNode sent) {
        Map<String, JsonNode> held = new LinkedHashMap<>();
        present.forEach(element -> held.put(element.path("storageId").asText(), element));
        ArrayNode result = MAPPER.createArrayNode();
        java.util.Set<String> kept = new java.util.HashSet<>();
        if (present.size() == 1 && !sent.isEmpty()) {
            JsonNode only = present.get(0);
            result.add(only);
            kept.add(only.path("storageId").asText());
        }
        for (JsonNode element : sent) {
            String storageId = element.path("storageId").asText();
            if (!kept.add(storageId)) {
                continue;
            }
            JsonNode row = held.get(storageId);
            if (row == null) {
                ObjectNode created = MAPPER.createObjectNode();
                created.put("id", nextAttachmentId.incrementAndGet());
                created.put("name", element.path("name").asText());
                created.put("fileType", element.path("fileType").asText("undefined"));
                created.put("fileTypeIcon", "/api/v1/icons/undefined");
                created.put("size", element.path("size").asInt());
                created.put("storageId", storageId);
                created.put("createDate", wireTime(Instant.now()));
                // An object, not a login — the shape a mapping has to project
                // away (LINK-34).
                created.putObject("createdBy")
                        .put("identifier", "system_tasks_user")
                        .put("name", " Системный пользователь ");
                row = created;
            }
            result.add(row);
        }
        return result;
    }

    /**
     * A value replaces the field; an {@code {add, remove}} object edits an array
     * field element by element, which is the shape a many-cardinality link
     * change takes (D117).
     */
    private void applyOne(ObjectNode entity, String field, JsonNode value) {
        if ("comments".equals(field) && value.isArray()) {
            // ALWAYS APPENDING, onto a record holding none, two or five
            // (`add-onto-two-appends-200.json`) — unlike `attachments`, where
            // one element onto two replaces them. And `author`/`createDate` in
            // the request are discarded in favour of the integration account
            // and «now» (`add-author-and-date-ignored-200.json`), which is the
            // whole reason attribution has to be written into the text (CMT-5).
            ArrayNode present = entity.withArray(field);
            for (JsonNode element : value) {
                ObjectNode added = present.addObject();
                added.put("id", nextCommentId.incrementAndGet());
                added.put("text", element.path("text").asText());
                added.put("createDate", wireTime(Instant.now()));
                added.put("author", "system_tasks_user");
            }
            return;
        }
        if ("attachments".equals(field) && value.isArray()) {
            entity.set(field, attached(entity.withArray(field), value));
            return;
        }
        if (LINK_FIELDS.contains(field) && value.isArray()) {
            // ALWAYS APPENDING, measured on both fields: `[A]` then `[B]` leaves
            // both, and an empty list leaves the collection alone while still
            // moving `updateDate`. Nothing here ever removes — that is the
            // separate DELETE, addressed by the identifier this system uses.
            ArrayNode present = entity.withArray(field);
            for (JsonNode element : value) {
                if (RELATIONS_FIELD.equals(field) && element.isObject()) {
                    // The instance stamps the link with an identifier of its
                    // own, which is the only thing that can address its removal.
                    ObjectNode stored = ((ObjectNode) element).deepCopy();
                    stored.put(RELATION_ID, nextRelationId.incrementAndGet());
                    present.add(stored);
                    continue;
                }
                present.add(element);
            }
            return;
        }
        entity.set(field, value);
    }

    // ----------------------------------------------------------------- utils

    private static Set<String> codesOf(List<JsonNode> systemFields, List<JsonNode> customFields) {
        Set<String> codes = new LinkedHashSet<>();
        systemFields.forEach(field -> codes.add(field.path("code").asText()));
        customFields.forEach(field -> codes.add(field.path("code").asText()));
        return codes;
    }

    /**
     * One row of the paged listing: the entity <b>without its comments</b>.
     *
     * <p>Measured ({@code listing-projection-without-comments.json}): the
     * projection carries {@code attachments} and no {@code comments} key at
     * all. A fixture that served them would let a connector answer
     * {@link org.tasksyncronizer.core.connector.CommentPresence#NONE} off a
     * listed record and take every record of this side out of the comment job,
     * silently (SFERA-21.1).
     */
    private static ObjectNode projected(ObjectNode entity) {
        ObjectNode row = entity.deepCopy();
        row.remove("comments");
        return row;
    }

    /** The attribute a {@code …/attributes/{field}} path names, or null. */
    private static String attributeIn(String path) {
        String[] parts = segmentsAfterAttributesIn(path);
        return parts != null && parts.length == 1 ? parts[0] : null;
    }

    /** {@code {field, address}} of a {@code …/attributes/{field}/{address}} path, or null. */
    private static String[] addressedElementIn(String path) {
        String[] parts = segmentsAfterAttributesIn(path);
        return parts != null && parts.length == 2 ? parts : null;
    }

    private static String[] segmentsAfterAttributesIn(String path) {
        int mark = path.indexOf("/attributes/");
        if (mark < 0) {
            return null;
        }
        String tail = path.substring(mark + "/attributes/".length());
        if (tail.isBlank()) {
            return null;
        }
        String[] parts = tail.split("/");
        for (int i = 0; i < parts.length; i++) {
            parts[i] = URLDecoder.decode(parts[i], StandardCharsets.UTF_8);
        }
        return parts;
    }

    private static String numberIn(String path) {
        String tail = path.substring((ENTITIES_PATH + "/").length());
        int attribute = tail.indexOf("/attributes/");
        return URLDecoder.decode(attribute < 0 ? tail : tail.substring(0, attribute), StandardCharsets.UTF_8);
    }

    /**
     * The envelope Spring answers with when a body does not parse into the
     * request type at all — no {@code message}, no {@code traceId}
     * ({@code relations/wrapper-add-remove-objects-400.json}).
     */
    private static ObjectNode problemDetail(String instance) {
        ObjectNode body = MAPPER.createObjectNode();
        body.put("type", "about:blank");
        body.put("title", "Bad Request");
        body.put("status", 400);
        body.put("detail", "Failed to read request");
        body.put("instance", instance);
        return body;
    }

    private static ObjectNode error(String message) {
        return MAPPER.createObjectNode().put("message", message).put("traceId", "fixture");
    }

    private static String stringParam(Request request, String name) {
        QueryParameter parameter = request.queryParameter(name);
        return parameter.isPresent() ? parameter.firstValue() : null;
    }

    private static int intParam(Request request, String name, int fallback) {
        QueryParameter parameter = request.queryParameter(name);
        return parameter.isPresent() ? Integer.parseInt(parameter.firstValue()) : fallback;
    }

    private static ObjectNode body(Request request) {
        try {
            return (ObjectNode) MAPPER.readTree(request.getBodyAsString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Response answer(int status, JsonNode body) {
        return answer(status, body.toString());
    }

    /** The same, for bytes a test named itself — an empty body among them. */
    private static Response answer(int status, String body) {
        return Response.response()
                .status(status)
                .headers(new HttpHeaders(HttpHeader.httpHeader("Content-Type", "application/json")))
                .body(body)
                .build();
    }
}
