package org.tasksyncronizer.core.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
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
 * The other half of D108: a connector whose external API accepts only
 * whole-resource writes, declaring {@code supportsPartialUpdate: false} and
 * going through {@link ReadModifyWriteUpdater}.
 *
 * <p>It exists because the contract suite has two sanctioned write paths and,
 * until this, only one of them was ever run. The differences are not cosmetic —
 * this connector legitimately issues {@code PUT}, legitimately reads before
 * writing, and expresses a link removal by <em>omitting</em> the element rather
 * than naming it — so every check the suite writes has to be true of this shape
 * too, or D108's {@code false} branch is a promise with no way to keep it.
 *
 * <p>Its native names deliberately differ from the canonical ones
 * ({@code title → summary}, {@code related → issuelinks}), which is the ordinary
 * case for a real system and the one where a template that assumed they
 * coincided would write to a field the external system does not have.
 */
final class PutOnlyRestStubConnector implements Connector {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String baseUrl;
    private final HttpClient http;
    private final Updater updater = new Updater();

    PutOnlyRestStubConnector(String baseUrl) {
        this.baseUrl = baseUrl;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    }

    @Override
    public ConnectorCapabilities capabilities() {
        return ConnectorCapabilities.builder()
                .partialUpdate(PartialUpdateSupport.unsupported(OptimisticConcurrency.ETAG))
                .supportsIdCursorPagination(true)
                .build();
    }

    @Override
    public void checkAccess() {
        send("GET", "/api/whoami", null);
    }

    @Override
    public Page<ExternalEntity> listChanged(ScopeDescriptor scope, Instant since, Optional<PageCursor> cursor) {
        JsonNode body = send("GET", "/api/issue?project=" + project(scope)
                + "&since=" + encode(since.toString()), null);

        List<ExternalEntity> items = new ArrayList<>();
        body.withArray("items").forEach(item -> items.add(new ExternalEntity(
                item.get("id").asText(),
                Instant.parse(item.get("updatedAt").asText()),
                item.path("deleted").asBoolean(false),
                item.get("fields"))));
        return Page.last(items);
    }

    @Override
    public Page<String> listIds(ScopeDescriptor scope, Optional<PageCursor> cursor) {
        JsonNode body = send("GET", "/api/issue/ids?project=" + project(scope), null);
        List<String> ids = new ArrayList<>();
        body.withArray("ids").forEach(id -> ids.add(id.asText()));
        return Page.last(ids);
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
     * D108's {@code false} branch, delegated whole to the template — the read,
     * the merge from the patch alone, and the ETag precondition are exactly the
     * parts a connector should not be reimplementing.
     */
    @Override
    public void update(String id, EntityPatch patch) {
        updater.apply(id, patch);
    }

    @Override
    public void delete(String id) {
        sendAllowingNotFound("DELETE", "/api/issue/" + id);
    }

    @Override
    public AttachmentContent downloadAttachment(String attachmentId) {
        throw new ConnectorException("This external system has no attachments");
    }

    @Override
    public AttachmentRef uploadAttachment(String entityId, AttachmentUpload upload) {
        throw new ConnectorException("This external system has no attachments");
    }

    /**
     * Says nothing rather than «there are none» (CONN-25.2): this system has no
     * comment channel at all, and {@code NONE} is a positive statement about a
     * record that this answer cannot make.
     */
    @Override
    public CommentPresence commentPresence(ExternalEntity entity) {
        return CommentPresence.UNKNOWN;
    }

    /**
     * Refused, never answered emptily (CMT-6): an empty list reads at the core
     * as «this record has no comments» and the transfer would report itself
     * finished having carried nothing. The refusal costs one incident per pair
     * (CMT-10) and sends an operator to the right place.
     */
    @Override
    public List<ExternalComment> listComments(String entityId) {
        throw new ConnectorException("This external system has no comments");
    }

    @Override
    public ExternalComment addComment(String entityId, CommentDraft draft) {
        throw new ConnectorException("This external system has no comments");
    }

    /** The template, wired to this connector's transport. */
    private final class Updater extends ReadModifyWriteUpdater {

        @Override
        protected Optional<VersionedEntity> read(String id) {
            JsonNode body = sendAllowingNotFound("GET", "/api/issue/" + id);
            if (body == null) {
                return Optional.empty();
            }
            return Optional.of(new VersionedEntity(
                    body.path("etag").asText("etag-1"), (ObjectNode) body.get("fields")));
        }

        @Override
        protected void write(String id, JsonNode wholeEntity, String expectedVersion) {
            ObjectNode request = MAPPER.createObjectNode();
            request.put("etag", expectedVersion);
            request.set("fields", wholeEntity);
            send("PUT", "/api/issue/" + id, request);
        }
    }

    // -------------------------------------------------------------- transport

    private static String project(ScopeDescriptor scope) {
        JsonNode project = scope.asJson().get("project");
        if (project == null || !project.isTextual()) {
            throw new ConnectorException("scope must carry a textual 'project' for this connector");
        }
        return encode(project.asText());
    }

    private JsonNode send(String method, String path, ObjectNode body) {
        JsonNode response = exchange(method, path, body, false);
        return response == null ? MAPPER.createObjectNode() : response;
    }

    private JsonNode sendAllowingNotFound(String method, String path) {
        return exchange(method, path, null, true);
    }

    private JsonNode exchange(String method, String path, ObjectNode body, boolean notFoundIsEmpty) {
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
