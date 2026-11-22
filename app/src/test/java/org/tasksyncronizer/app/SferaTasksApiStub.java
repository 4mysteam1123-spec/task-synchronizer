package org.tasksyncronizer.app;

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
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * sferaTasks for the end-to-end test: the same REST surface the connector
 * module's own fixture serves — {@code /api/v1/entities}, identity by
 * {@code number}, the page envelope with <b>no {@code last}</b> — hosted by
 * WireMock so the backfill's writes can be asserted where they actually happen,
 * at the HTTP boundary rather than at a Java call the test itself arranged.
 *
 * <p>A second copy of the connector module's fixture rather than a shared one:
 * publishing that fixture would make a test double part of a connector's
 * published surface, which is the first step toward a deployable stub connector
 * this platform deliberately does not ship. The shapes here are the ones
 * recorded from a running instance in
 * {@code connectors/sfera-tasks/src/test/resources/recorded/}; that module's
 * tests are what prove them, and this one only needs enough of them to run a
 * flow end to end.
 *
 * <p>Two behaviours are modelled rather than simplified away, because the flow
 * document in this test would not work in production without them:
 *
 * <ul>
 *   <li><b>Creation requires {@code name}, {@code type}, {@code area} and
 *       {@code priority}</b> — the connector substitutes none of them, so the
 *       flow's own mapping has to resolve all four (D-SF16);</li>
 *   <li><b>archived entities are omitted unless the query names their
 *       state</b>, which is why every listing this connector issues names them
 *       (D-SF3) — and why dropping that predicate fails here rather than only
 *       in the connector module's own fixture.</li>
 * </ul>
 */
final class SferaTasksApiStub implements ResponseTransformerV2 {

    private static final String NAME = "sfera-tasks-e2e";
    private static final String ENTITIES_PATH = "/api/v1/entities";
    /** What {@code checkAccess} asks for: the account the configured token belongs to. */
    private static final String CURRENT_USER_PATH = "/api/v1/users/current-user";

    static final String NORMAL = "Normal";
    static final String ARCHIVED = "Archived";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Map<String, ObjectNode> entities = new LinkedHashMap<>();

    /**
     * The bodies this stub was <b>sent</b>, kept apart from what it stored.
     *
     * <p>The two answer different questions and only one of them is asked here:
     * a stored entity carries this stub's own defaults for everything the
     * caller did not send, so reading a value back cannot tell "the flow wrote
     * it" from "the fixture already had it". The creation state of a
     * per-revision replay (D84) is exactly that question.
     */
    private final List<ObjectNode> creationBodies = new ArrayList<>();
    private final List<ObjectNode> patchBodies = new ArrayList<>();

    /**
     * A value this installation refuses to accept in an update, or null.
     *
     * <p>By content rather than by ordinal, and the difference is the whole
     * test: a refusal on "the nth update" is spent the first time it fires, so
     * the retry that follows succeeds and the pair recovers — which is not the
     * situation being modelled. A refusal a <em>revision</em> earns is refused
     * again on every retry, which is what makes it terminal.
     */
    private Map.Entry<String, String> refusedUpdate;
    private final Map<String, Instant> storedChangeTimes = new LinkedHashMap<>();
    private final AtomicInteger createdNumbers = new AtomicInteger();

    /** Comment identifiers, issued per comment and never reused, as the instance does. */
    private final AtomicInteger commentIds = new AtomicInteger(19);

    /** Armed once: the next comment is stored and the connection is dropped before the answer. */
    private boolean dropTheAnswerToTheNextCommentWrite;

    static WireMockServer startServing(SferaTasksApiStub stub) {
        WireMockServer server = new WireMockServer(
                WireMockConfiguration.options().dynamicPort().extensions(stub));
        server.start();
        server.stubFor(WireMock.any(WireMock.anyUrl())
                .willReturn(WireMock.aResponse().withTransformers(NAME)));
        return server;
    }

    /** An entity sferaTasks already holds before the flow is activated. */
    synchronized void seed(String number, Instant changedAt, Map<String, String> fields) {
        seed(number, changedAt, NORMAL, fields);
    }

    synchronized void seed(String number, Instant changedAt, String state, Map<String, String> fields) {
        ObjectNode entity = MAPPER.createObjectNode();
        entity.put("number", number);
        entity.put("type", "task");
        entity.put("area", "PPTS");
        entity.put("priority", "average");
        entity.put("state", state);
        entity.put("status", "created");
        entity.put("createDate", wireTime(changedAt));
        fields.forEach(entity::put);
        entities.put(number, entity);
        changeTime(number, changedAt);
    }

    /**
     * Makes every update setting {@code field} to {@code value} fail on the
     * merits — a {@code 400}, which is not transient and which no retry tier
     * mends.
     */
    synchronized SferaTasksApiStub refuseUpdatesSetting(String field, String value) {
        refusedUpdate = Map.entry(field, value);
        return this;
    }

    /** What was POSTed, in order — never what was stored afterwards. */
    synchronized List<ObjectNode> creationBodies() {
        return List.copyOf(creationBodies);
    }

    /**
     * What was PATCHed and <b>accepted</b>, in order — one entry per update
     * this installation applied. An update refused on the merits is not one.
     */
    synchronized List<ObjectNode> patchBodies() {
        return List.copyOf(patchBodies);
    }

    synchronized int created() {
        return createdNumbers.get();
    }

    /** Every entity's value for one field, for an assertion about what was written. */
    synchronized List<String> valuesOf(String field) {
        List<String> values = new ArrayList<>();
        entities.values().forEach(entity -> values.add(entity.path(field).asText(null)));
        return values;
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public synchronized Response transform(Response response, ServeEvent serveEvent) {
        Request request = serveEvent.getRequest();
        String path = request.getUrl().split("\\?", 2)[0];
        String method = request.getMethod().getName();

        if (path.equals(CURRENT_USER_PATH) && method.equals("GET")) {
            // The one request an activation makes of this side (CONN-22): a
            // context that could not answer it would refuse every activation
            // before a single test reached its subject.
            return answer(200, MAPPER.createObjectNode()
                    .put("id", 1)
                    .put("login", "system_tasks_user"));
        }
        if (path.equals(ENTITIES_PATH) && method.equals("GET")) {
            return list(request);
        }
        if (path.equals(ENTITIES_PATH) && method.equals("POST")) {
            return create(request);
        }
        if (path.startsWith(ENTITIES_PATH + "/") && path.endsWith("/attributes/comments")
                && method.equals("GET")) {
            return comments(numberIn(path));
        }
        if (path.startsWith(ENTITIES_PATH + "/") && method.equals("GET")) {
            return one(numberIn(path));
        }
        if (path.startsWith(ENTITIES_PATH + "/") && method.equals("PATCH")) {
            return patch(numberIn(path), request);
        }
        return answer(404, error(method + " " + path));
    }

    /**
     * The listing, with as much of {@code sfera-dsl} as this flow's selection
     * and the connector's own predicates need: a conjunction of
     * {@code field in (…)} and {@code updateDate >= "…"}.
     *
     * <p>No {@code last} in the envelope, and an empty page omits {@code content}
     * altogether — the shape whose misreading loaded one page per side and
     * reported the load finished (D-SF5).
     */
    private Response list(Request request) {
        int page = intParam(request, "page", 0);
        int size = intParam(request, "size", 20);
        String query = stringParam(request, "query");

        List<ObjectNode> matching = entities.values().stream()
                // Archived entities are omitted from a listing that does not
                // name their state — the rule that makes the connector's
                // `state in (...)` predicate load-bearing (D-SF3). Modelled
                // rather than left to the query terms: without it a regression
                // dropping that predicate still passes here, and the difference
                // between "archived" and "deleted" is exactly what disappears.
                .filter(entity -> !ARCHIVED.equals(entity.path("state").asText()) || namesState(query))
                .filter(entity -> matches(query, entity))
                .sorted(Comparator.comparing(entity -> storedChangeTimes.get(entity.get("number").asText())))
                .toList();

        int start = Math.min(page * size, matching.size());
        int end = Math.min(start + size, matching.size());
        ObjectNode body = MAPPER.createObjectNode();
        if (start < end) {
            ArrayNode content = body.putArray("content");
            matching.subList(start, end).forEach(entity -> {
                ObjectNode row = entity.deepCopy();
                // Measured: the paged projection carries no `comments` key at
                // all, which is what makes a listed record's presence answer
                // UNKNOWN rather than NONE (SFERA-21.1).
                row.remove("comments");
                content.add(row);
            });
        }
        body.put("number", page);
        body.put("totalElements", matching.size());
        body.put("totalPages", (int) Math.ceil(matching.size() / (double) size));
        body.put("size", size);
        return answer(200, body);
    }

    /** Whether the query subscribes to entity states at all. */
    private static boolean namesState(String query) {
        return query != null && query.contains("state ");
    }

    private boolean matches(String query, ObjectNode entity) {
        if (query == null || query.isBlank()) {
            return true;
        }
        for (String term : conjunctsOf(query)) {
            if (!matchesTerm(term.trim(), entity)) {
                return false;
            }
        }
        return true;
    }

    /** Splits on {@code and} at parenthesis depth zero, leaving a grouped selection intact. */
    private static List<String> conjunctsOf(String query) {
        List<String> terms = new ArrayList<>();
        int depth = 0;
        int start = 0;
        boolean quoted = false;
        for (int at = 0; at < query.length(); at++) {
            char character = query.charAt(at);
            if (character == '"') {
                quoted = !quoted;
            } else if (!quoted && character == '(') {
                depth++;
            } else if (!quoted && character == ')') {
                depth--;
            } else if (!quoted && depth == 0 && query.startsWith(" and ", at)) {
                terms.add(query.substring(start, at));
                start = at + " and ".length();
                at = start - 1;
            }
        }
        terms.add(query.substring(start));
        return terms;
    }

    private boolean matchesTerm(String term, ObjectNode entity) {
        if (term.startsWith("(") && term.endsWith(")")) {
            // The connector parenthesizes the declared selection, so an `or`
            // inside it cannot reach out and rebind this conjunction.
            return matches(term.substring(1, term.length() - 1).trim(), entity);
        }
        int in = term.indexOf(" in (");
        if (in > 0) {
            String field = term.substring(0, in);
            String values = term.substring(in + " in (".length(), term.lastIndexOf(')'));
            for (String value : values.split(",")) {
                if (unquote(value.trim()).equals(entity.path(field).asText())) {
                    return true;
                }
            }
            return false;
        }
        int at = term.indexOf(">=");
        if (at > 0) {
            Instant bound = Instant.parse(unquote(term.substring(at + 2).trim()));
            return !storedChangeTimes.get(entity.get("number").asText()).isBefore(bound);
        }
        at = term.indexOf('=');
        if (at > 0) {
            return unquote(term.substring(at + 1).trim())
                    .equals(entity.path(term.substring(0, at).trim()).asText());
        }
        throw new IllegalArgumentException("unsupported sfera-dsl term: " + term);
    }

    /**
     * {@code GET …/attributes/comments} — the array a single read carries, and
     * the paged listing does not ({@code recorded/comments/} in the connector
     * module).
     */
    private Response comments(String number) {
        ObjectNode entity = entities.get(number);
        if (entity == null) {
            return answer(404, error("Сущность с номером " + number + " не найдена"));
        }
        ObjectNode body = MAPPER.createObjectNode();
        body.set("comments", entity.withArray("comments").deepCopy());
        return answer(200, body);
    }

    /** What this installation holds as comments on one entity, oldest first. */
    synchronized List<String> commentTextsOf(String number) {
        List<String> texts = new ArrayList<>();
        ObjectNode entity = entities.get(number);
        if (entity != null) {
            entity.withArray("comments").forEach(comment -> texts.add(comment.path("text").asText()));
        }
        return texts;
    }

    /**
     * Stores the next comment written and then drops the connection before
     * answering — the one window the reservation exists for (CMT-9.1): the
     * system has the comment and the platform never learns its identifier.
     */
    synchronized SferaTasksApiStub dropTheAnswerToTheNextCommentWrite() {
        dropTheAnswerToTheNextCommentWrite = true;
        return this;
    }

    private Response one(String number) {
        ObjectNode entity = entities.get(number);
        return entity == null
                ? answer(404, error("Сущность с номером " + number + " не найдена"))
                : answer(200, entity.deepCopy());
    }

    /** Creation with the four fields the live instance demands, and none supplied here (D-SF16). */
    private Response create(Request request) {
        ObjectNode submitted = body(request);
        for (String required : List.of("name", "type", "area", "priority")) {
            if (!submitted.hasNonNull(required)) {
                return answer(400, error("Атрибут '" + required + "' обязательный"));
            }
        }
        creationBodies.add(submitted.deepCopy());
        String number = "PPTS-" + (100 + createdNumbers.incrementAndGet());
        seed(number, Instant.now(), Map.of());
        ObjectNode stored = entities.get(number);
        submitted.properties().forEach(entry -> stored.set(entry.getKey(), entry.getValue()));
        return answer(201, stored.deepCopy());
    }

    private Response patch(String number, Request request) {
        ObjectNode entity = entities.get(number);
        if (entity == null) {
            return answer(404, error("Сущность с номером " + number + " не найдена"));
        }
        ObjectNode submitted = body(request);
        if (refusedUpdate != null
                && refusedUpdate.getValue().equals(submitted.path(refusedUpdate.getKey()).asText(null))) {
            // Not recorded: patchBodies is what this installation applied, and a
            // refused attempt changed nothing here. Counting it would make the
            // list grow with every retry, so any test that both refuses an
            // update and asserts on the list's size would be racing the
            // scheduler rather than checking a fact.
            return answer(400, error("Значение '" + refusedUpdate.getValue() + "' атрибута '"
                    + refusedUpdate.getKey() + "' отклонено"));
        }
        patchBodies.add(submitted.deepCopy());
        submitted.properties().forEach(entry -> {
            if ("comments".equals(entry.getKey()) && entry.getValue().isArray()) {
                // Always appending, with a fresh identifier, and the author and
                // date the request may carry ignored in favour of the
                // integration account and «now» — all three measured.
                for (JsonNode sent : entry.getValue()) {
                    ObjectNode stored = entity.withArray("comments").addObject();
                    stored.put("id", commentIds.incrementAndGet());
                    stored.put("text", sent.path("text").asText());
                    stored.put("createDate", wireTime(Instant.now()));
                    stored.put("author", "system_tasks_user");
                }
                return;
            }
            entity.set(entry.getKey(), entry.getValue());
        });
        changeTime(number, Instant.now());
        if (submitted.has("comments") && dropTheAnswerToTheNextCommentWrite) {
            dropTheAnswerToTheNextCommentWrite = false;
            return Response.response()
                    .fault(com.github.tomakehurst.wiremock.http.Fault.CONNECTION_RESET_BY_PEER)
                    .build();
        }
        return answer(200, entity.deepCopy());
    }

    private void changeTime(String number, Instant changedAt) {
        storedChangeTimes.put(number, changedAt);
        entities.get(number).put("updateDate", wireTime(changedAt));
    }

    /** Truncated to the second, as this API serializes it (D-SF14). */
    private static String wireTime(Instant changedAt) {
        return changedAt.truncatedTo(ChronoUnit.SECONDS).toString();
    }

    private static String unquote(String value) {
        return value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")
                ? value.substring(1, value.length() - 1)
                : value;
    }

    private static String numberIn(String path) {
        String tail = path.substring((ENTITIES_PATH + "/").length());
        int attribute = tail.indexOf("/attributes/");
        return URLDecoder.decode(attribute < 0 ? tail : tail.substring(0, attribute), StandardCharsets.UTF_8);
    }

    private static ObjectNode error(String message) {
        return MAPPER.createObjectNode().put("message", message);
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
        return Response.response()
                .status(status)
                .headers(new HttpHeaders(HttpHeader.httpHeader("Content-Type", "application/json")))
                .body(body.toString())
                .build();
    }
}
