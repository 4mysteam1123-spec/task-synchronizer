package org.tasksyncronizer.core.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A minimal but real REST connector, used as the subject of this capability's
 * HTTP-level tests: schema change detection (task 2.3), "update never
 * overwrites the whole entity" (task 3.7), rate-limit behavior (tasks 4.2/4.3),
 * and the contract suite's own self-check (task 9.1).
 *
 * <p>It exists because those requirements are only observable at the wire: an
 * in-memory fake can be made to "not overwrite" by construction, whereas the
 * actual guarantee is about the HTTP request that leaves the process.
 *
 * <p>It is also the shape a real connector takes, and doubles as the worked
 * example {@code docs/connector-authoring.md} points at:
 * <ul>
 *   <li>native JSON in and out — no canonization, no enum or user resolution
 *       (D104);</li>
 *   <li>{@code update} issues {@code PATCH} carrying only the patch's fields,
 *       never a whole-resource {@code PUT} (D99);</li>
 *   <li>{@code scope} is validated and applied by the connector, and read by
 *       nobody else (D98);</li>
 *   <li>credentials, if it had any, would be acquired here and handed to this
 *       client — the core has nowhere to put them (D90, N10).</li>
 * </ul>
 */
final class RestStubConnector implements Connector {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String baseUrl;
    private final HttpClient http;
    private final ExternalApiGuard guard;
    private final ConnectorCapabilities capabilities;

    RestStubConnector(String baseUrl) {
        this(baseUrl, ExternalApiGuard.unrestricted("rest-stub"),
                ConnectorCapabilities.builder()
                        .partialUpdate(PartialUpdateSupport.supported())
                        .supportsIdCursorPagination(true)
                        .supportsRevisions(true)
                        .build());
    }

    RestStubConnector(String baseUrl, ExternalApiGuard guard, ConnectorCapabilities capabilities) {
        this.baseUrl = baseUrl;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        this.guard = guard;
        this.capabilities = capabilities;
    }

    @Override
    public ConnectorCapabilities capabilities() {
        return capabilities;
    }

    @Override
    public void checkAccess() {
        // A real request, because that is the whole of what the method promises
        // (CONN-22): a stub answering from its own state would pass the suite
        // while proving nothing about the system behind it.
        send("GET", "/api/whoami", null);
    }

    @Override
    public Page<ExternalEntity> listChanged(ScopeDescriptor scope, Instant since, Optional<PageCursor> cursor) {
        String path = "/api/issue?project=" + project(scope)
                + "&since=" + encode(since.toString())
                + cursor.map(value -> "&cursor=" + encode(value.value())).orElse("");
        JsonNode body = send("GET", path, null);

        List<ExternalEntity> items = new ArrayList<>();
        body.withArray("items").forEach(item -> items.add(new ExternalEntity(
                item.get("id").asText(),
                Instant.parse(item.get("updatedAt").asText()),
                item.path("deleted").asBoolean(false),
                item.get("fields"))));
        return nextCursorOf(body).map(next -> Page.of(items, next)).orElseGet(() -> Page.last(items));
    }

    @Override
    public Page<String> listIds(ScopeDescriptor scope, Optional<PageCursor> cursor) {
        String path = "/api/issue/ids?project=" + project(scope)
                + cursor.map(value -> "&cursor=" + encode(value.value())).orElse("");
        JsonNode body = send("GET", path, null);

        List<String> ids = new ArrayList<>();
        body.withArray("ids").forEach(id -> ids.add(id.asText()));
        return nextCursorOf(body).map(next -> Page.of(ids, next)).orElseGet(() -> Page.last(ids));
    }

    @Override
    public Optional<ExternalEntity> get(String id) {
        JsonNode body = sendAllowingNotFound("GET", "/api/issue/" + id);
        if (body == null) {
            return Optional.empty();
        }
        return Optional.of(new ExternalEntity(
                body.get("id").asText(),
                Instant.parse(body.get("updatedAt").asText()),
                body.path("deleted").asBoolean(false),
                body.get("fields")));
    }

    /**
     * History, oldest first. {@code since} is passed to the external system,
     * which either narrows the range or — for a system that cannot — ignores
     * it; both are conforming (D83). A {@code since} the system does not know
     * comes back 404 and therefore as a {@link ConnectorException}, never as
     * an unanchored full history.
     */
    @Override
    public List<RevisionRef> listRevisions(String id, Optional<String> sinceRevision) {
        String path = "/api/issue/" + id + "/revisions"
                + sinceRevision.map(revision -> "?since=" + encode(revision)).orElse("");
        JsonNode body = send("GET", path, null);

        List<RevisionRef> revisions = new ArrayList<>();
        body.withArray("revisions").forEach(node -> revisions.add(new RevisionRef(
                node.get("revision").asText(),
                Instant.parse(node.get("changedAt").asText()))));
        return revisions;
    }

    /**
     * One revision's full state, in the same shape {@link #get} returns. The
     * revision's own author and change date are ordinary native fields here —
     * the connector resolves neither (D85, D104).
     */
    @Override
    public ExternalEntity getAtRevision(String id, String revision) {
        JsonNode body = send("GET", "/api/issue/" + id + "/revisions/" + encode(revision), null);
        return new ExternalEntity(
                body.get("id").asText(),
                Instant.parse(body.get("updatedAt").asText()),
                body.path("deleted").asBoolean(false),
                body.get("fields"));
    }

    @Override
    public String create(EntityDraft draft) {
        ObjectNode fields = MAPPER.createObjectNode();
        draft.values().forEach(value -> fields.set(value.nativeField(), value.nativeValue()));
        // The draft's type is not sent. Where a system requires a type on
        // creation, that value arrives as a mapped field like any other — a
        // connector substituting the flow's label would file every
        // synchronized record under one type and report nothing (D-S3, flow-selection).
        ObjectNode request = MAPPER.createObjectNode();
        request.set("fields", fields);

        return send("POST", "/api/issue", request).get("id").asText();
    }

    /**
     * PATCH with only the patch's fields (D99). Two things are load-bearing and
     * neither is incidental: the method is not PUT, and the body is built from
     * {@code patch.changes()} alone — never from a previously fetched entity,
     * which would both reintroduce read-before-write and put unmapped fields
     * back on the wire where a later write could clobber them.
     */
    @Override
    public void update(String id, EntityPatch patch) {
        ObjectNode fields = MAPPER.createObjectNode();
        ObjectNode linkOps = MAPPER.createObjectNode();

        for (CanonFieldChange change : patch.changes()) {
            switch (change) {
                case CanonFieldChange.ResolvedValue value -> fields.set(value.nativeField(), value.nativeValue());
                case CanonFieldChange.LinkSetChange links -> {
                    // Separate add/remove operations, the shape most external
                    // systems actually offer for links (D117) — no bulk replace,
                    // so no need to know the current link set.
                    ObjectNode operation = linkOps.putObject(links.nativeField());
                    ArrayNode added = operation.putArray("add");
                    links.added().forEach(added::add);
                    ArrayNode removed = operation.putArray("remove");
                    links.removed().forEach(removed::add);
                }
            }
        }

        ObjectNode request = MAPPER.createObjectNode();
        if (!fields.isEmpty()) {
            request.set("fields", fields);
        }
        if (!linkOps.isEmpty()) {
            request.set("links", linkOps);
        }
        // 404 here is CONN-23's named refusal and not an ordinary failure:
        // the core turns it into one addressed read of the pair in the same
        // tick and reaches its own verdict about a deletion from the answer
        // (DEL-8). `notFoundIsEmpty` tells a 404 apart from every other refusal
        // without anyone matching on a message.
        if (exchange("PATCH", "/api/issue/" + id, request, true) == null) {
            throw new TargetMissingException(id,
                    "PATCH /api/issue/" + id + " returned 404: there is no such issue to update");
        }
    }

    @Override
    public void delete(String id) {
        sendAllowingNotFound("DELETE", "/api/issue/" + id);
    }

    @Override
    public AttachmentContent downloadAttachment(String attachmentId) {
        HttpResponse<byte[]> response = guard.call(() -> {
            try {
                return http.send(
                        HttpRequest.newBuilder(URI.create(
                                        baseUrl + "/api/attachments/" + attachmentId))
                                .GET().build(),
                        HttpResponse.BodyHandlers.ofByteArray());
            } catch (IOException e) {
                throw new TransientConnectorException("Attachment download failed", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ConnectorException("Interrupted downloading attachment", e);
            }
        });
        if (response.statusCode() == 404) {
            throw new TargetMissingException(attachmentId, "there is no attachment " + attachmentId);
        }
        return new AttachmentContent(
                response.body().length, new ByteArrayInputStream(response.body()));
    }

    @Override
    public AttachmentRef uploadAttachment(String entityId, AttachmentUpload upload) {
        byte[] content;
        try {
            content = upload.open().readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        ObjectNode request = MAPPER.createObjectNode();
        request.put("fileName", upload.fileName());
        request.put("contentType", upload.contentType());
        request.put("content", java.util.Base64.getEncoder().encodeToString(content));

        JsonNode body = send("POST", "/api/issue/" + entityId + "/attachments", request);
        return new AttachmentRef(
                body.get("id").asText(), upload.fileName(), upload.contentType(), content.length,
                body.path("sha256").asText(null));
    }

    /**
     * Out of the payload the caller already read, with no call at all (CONN-25.1).
     *
     * <p>A system that does not publish a count says nothing, and
     * {@link CommentPresence#UNKNOWN} is the honest answer: {@code NONE} is the
     * one value that stops the comment job looking, so it is the one a
     * connector may not reach for when its answer does not say.
     */
    @Override
    public CommentPresence commentPresence(ExternalEntity entity) {
        JsonNode count = entity.nativePayload().get("commentCount");
        if (count == null || !count.isNumber()) {
            return CommentPresence.UNKNOWN;
        }
        return count.asInt() == 0 ? CommentPresence.NONE : CommentPresence.PRESENT;
    }

    @Override
    public List<ExternalComment> listComments(String entityId) {
        JsonNode body = sendAllowingNotFound("GET", "/api/issue/" + entityId + "/comments");
        if (body == null) {
            throw new TargetMissingException(entityId,
                    "GET /api/issue/" + entityId + "/comments returned 404: there is no such issue");
        }
        List<ExternalComment> comments = new ArrayList<>();
        body.withArray("comments").forEach(node -> comments.add(new ExternalComment(
                node.get("id").asText(),
                node.path("text").asText(""),
                CommentTextFormat.PLAIN,
                node.path("author").asText(null),
                Instant.parse(node.get("createdAt").asText()))));
        return comments;
    }

    /**
     * One request, and one only (CMT-9). The guard's retry is deliberately not
     * in the path: this system gives a comment no identity of its own, so a
     * second attempt after a response that never came is a second comment, and
     * the reservation that exists to settle the first would meet two.
     */
    @Override
    public ExternalComment addComment(String entityId, CommentDraft draft) {
        ObjectNode request = MAPPER.createObjectNode();
        request.put("text", draft.text());

        JsonNode body = exchangeOnce("POST", "/api/issue/" + entityId + "/comments", request);
        if (body == null) {
            throw new TargetMissingException(entityId,
                    "POST /api/issue/" + entityId + "/comments returned 404: there is no such issue");
        }
        return new ExternalComment(
                body.get("id").asText(),
                body.path("text").asText(draft.text()),
                CommentTextFormat.PLAIN,
                body.path("author").asText(null),
                Instant.parse(body.get("createdAt").asText()));
    }

    // -------------------------------------------------------------- transport

    /**
     * Applying the scope is the connector's job, not the core's (D98) — which
     * includes rejecting one it cannot honor rather than quietly listing
     * everything.
     */
    private static String project(ScopeDescriptor scope) {
        JsonNode project = scope.asJson().get("project");
        if (project == null || !project.isTextual()) {
            throw new ConnectorException("scope must carry a textual 'project' for this connector");
        }
        return encode(project.asText());
    }

    private static Optional<PageCursor> nextCursorOf(JsonNode body) {
        JsonNode cursor = body.get("nextCursor");
        return cursor == null || cursor.isNull() ? Optional.empty() : Optional.of(new PageCursor(cursor.asText()));
    }

    private JsonNode send(String method, String path, ObjectNode body) {
        JsonNode response = exchange(method, path, body, false);
        return response == null ? MAPPER.createObjectNode() : response;
    }

    private JsonNode sendAllowingNotFound(String method, String path) {
        return exchange(method, path, null, true);
    }

    /**
     * {@link #exchange} without the retry — the throttle and the breaker stay
     * (CMT-9).
     */
    private JsonNode exchangeOnce(String method, String path, ObjectNode body) {
        return guard.callOnce(() -> call(method, path, body, true));
    }

    private JsonNode exchange(String method, String path, ObjectNode body, boolean notFoundIsEmpty) {
        return guard.call(() -> call(method, path, body, notFoundIsEmpty));
    }

    private JsonNode call(String method, String path, ObjectNode body, boolean notFoundIsEmpty) {
        HttpRequest.BodyPublisher publisher = body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body.toString());
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .header("Content-Type", "application/json")
                .method(method, publisher)
                .timeout(Duration.ofSeconds(5))
                .build();

        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new TransientConnectorException(method + " " + path + " failed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ConnectorException("Interrupted on " + method + " " + path, e);
        }

        int status = response.statusCode();
        if (status == 404 && notFoundIsEmpty) {
            return null;
        }
        if (status == 409 || status == 412) {
            throw new ConcurrentModificationIncident(path, "External system reported a version conflict");
        }
        if (status == 429 || status >= 500) {
            throw new TransientConnectorException(method + " " + path + " returned " + status);
        }
        if (status == 400 && "POST".equals(method) && "/api/issue".equals(path)) {
            // This system's answer to a creation it did not take: nothing was
            // written, and saying so is the connector's alone (CONN-26).
            throw new CreateRefusedException(method + " " + path + " returned " + status);
        }
        if (status >= 400) {
            throw new ConnectorException(method + " " + path + " returned " + status);
        }
        return parse(response.body());
    }

    private static JsonNode parse(String body) {
        if (body == null || body.isBlank()) {
            return MAPPER.createObjectNode();
        }
        try {
            return MAPPER.readTree(body);
        } catch (IOException e) {
            throw new ConnectorException("External system returned a body that is not JSON", e);
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
