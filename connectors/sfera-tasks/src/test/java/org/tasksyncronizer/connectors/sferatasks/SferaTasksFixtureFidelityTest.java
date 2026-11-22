package org.tasksyncronizer.connectors.sferatasks;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SFERA-16: the wire format is proved against the system that serves it.
 *
 * <p>Two claims, and they check different things:
 *
 * <ol>
 *   <li><b>The recordings satisfy the published contract.</b> Every response in
 *       {@code recorded/} that belongs to one of the eight operations this
 *       connector uses validates against the schema sferaTasks publishes for
 *       that operation. This is what makes {@code recorded/openapi/} evidence
 *       rather than decoration.</li>
 *   <li><b>The fixture has not drifted from the recordings.</b> Every body
 *       {@link SferaTasksStub} serves validates against the same schemas — so a
 *       fixture edited into a shape the real system would not produce is a
 *       failing test rather than a production discovery.</li>
 * </ol>
 *
 * <p><b>The two known divergences are pinned by name rather than validated
 * around.</b> {@code VmEntity} declares a property called
 * {@code additionalProperties} that no payload carries, and every payload
 * carries nineteen fields {@code VmEntity} does not declare. Both are asserted
 * here explicitly, and neither is handled by relaxing the check: a check
 * loosened whole to walk past a known divergence stops noticing unknown ones,
 * which is the failure this requirement exists to prevent.
 */
class SferaTasksFixtureFidelityTest extends SferaTasksTestBase {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final JsonNode CONTRACT = Recorded.json("openapi/sfera-tasks-openapi-subset.json");

    /**
     * The validator speaks Jackson 3 while this module speaks Jackson 2, so a
     * document crosses that boundary as JSON text — the one representation both
     * agree on, and the same crossing {@code core}'s {@code JsonSchemas} makes.
     */
    private static final SchemaRegistry SCHEMAS =
            SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);

    /** The response schema each of the operations this connector issues declares. */
    private static final String ENTITY = "VmEntity";
    private static final String ENTITY_PAGE = "VmEntityPage";
    private static final String HISTORY_VERSIONS = "VmEntityHistoryVersionArray";
    private static final String API_ERROR = "VmApiError";

    /**
     * The six schemas, compiled once.
     *
     * <p>They are a closed set known at class-load time, and both loops below
     * validate dozens of bodies against them. Resolved per body, each
     * validation re-serializes the whole {@code components} closure — the bulk
     * of {@code recorded/openapi/sfera-tasks-openapi-subset.json} — and
     * recompiles the schema from it, which is the same work over and over for
     * an answer that cannot change.
     */
    private static final Map<String, Schema> COMPILED = Map.of(
            ENTITY, compile(ENTITY),
            ENTITY_PAGE, compile(ENTITY_PAGE),
            HISTORY_VERSIONS, compile(HISTORY_VERSIONS),
            API_ERROR, compile(API_ERROR));

    /**
     * The nineteen keys every payload carries and {@code VmEntity} declares
     * none of. Written out rather than counted, so a twentieth — or one of these
     * disappearing — is a failing test and not a silently adjusted number.
     */
    private static final Set<String> UNDECLARED_BY_THE_SCHEMA = new LinkedHashSet<>(List.of(
            "id", "checklists", "comments", "attachments", "slaCounter", "externalLinks", "worklog",
            "securityLevel", "directLink", "closedSprints", "component", "label", "path", "history",
            "cloneEntityAction", "exportEntityAction", "createChildEntityAction",
            "createRelatedEntityAction", "isAllChecklistsCompleted"));

    // ------------------------------------------------- the recordings themselves

    @Test
    void everyRecordedResponseValidatesAgainstTheSchemaSferaTasksPublishesForItsOperation() {
        List<String> checked = new ArrayList<>();
        List<String> violations = new ArrayList<>();

        for (Recorded.Entry entry : Recorded.manifest()) {
            Optional<String> schema = schemaFor(entry.method(), entry.path(), entry.status());
            if (schema.isEmpty()) {
                continue;
            }
            checked.add(entry.file());
            for (Error failure : validate(schema.get(), Recorded.json(entry.file()))) {
                violations.add(entry.file() + " " + failure.getInstanceLocation() + ": "
                        + failure.getMessage());
            }
        }

        assertThat(checked)
                .as("the eight operations this connector uses, plus their refusals")
                .hasSizeGreaterThan(30);
        assertThat(violations)
                .as("where a recording and the published schema disagree, the recording wins — but the "
                        + "disagreement has to be a named one, not a surprise (SFERA-16.2)")
                .isEmpty();
    }

    @Test
    void theRecordedEntitiesCarryExactlyTheNineteenFieldsTheSchemaDoesNotDeclare() {
        JsonNode recorded = Recorded.json("entity/PPTS-1.json");
        Set<String> declared = declaredPropertiesOf(ENTITY);

        List<String> undeclared = new ArrayList<>();
        recorded.fieldNames().forEachRemaining(name -> {
            if (!declared.contains(name)) {
                undeclared.add(name);
            }
        });

        assertThat(undeclared)
                .as("both directions, deliberately: `containsAll` catches a twentieth key and never one "
                        + "of these disappearing, so a recording that lost `attachments`, `comments` and "
                        + "`worklog` — the fields the attachment and comment story rests on — would pass")
                .containsExactlyInAnyOrderElementsOf(UNDECLARED_BY_THE_SCHEMA);
    }

    /**
     * The digest {@code record.sh} took of every capture, checked against the
     * file that capture produced.
     *
     * <p>Without it the manifest's {@code sha256} is written and never read,
     * and the one failure this class exists to prevent stays open: schema
     * validation only proves a body is still <em>shaped</em> like a
     * {@code VmEntityPage}, which is exactly what a hand-tuned edit made to
     * quiet a failing test would preserve. The digest is what makes
     * {@code recorded/} evidence of what a running instance answered rather
     * than a directory of files anyone may adjust.
     */
    @Test
    void everyRecordingStillHashesToWhatWasCapturedFromTheRunningInstance() {
        List<String> altered = new ArrayList<>();

        for (Recorded.Entry entry : Recorded.manifest()) {
            byte[] raw = Recorded.bytes(entry.file());
            String digest = sha256Of(raw);
            if (!digest.equals(entry.sha256()) || raw.length != entry.bytes()) {
                altered.add(entry.file() + ": manifest says " + entry.bytes() + " bytes / "
                        + entry.sha256() + ", file is " + raw.length + " bytes / " + digest);
            }
        }

        assertThat(Recorded.manifest())
                .as("every manifest line carries the digest, so none of them may be exempt")
                .isNotEmpty()
                .allSatisfy(entry -> assertThat(entry.sha256()).hasSize(64));
        assertThat(altered)
                .as("a recording that no longer matches what was captured is not evidence of anything; "
                        + "re-take it with record.sh rather than editing it (SFERA-16)")
                .isEmpty();
    }

    @Test
    void noRecordedPayloadCarriesTheAdditionalPropertiesObjectTheSchemaDeclares() {
        assertThat(declaredPropertiesOf(ENTITY))
                .as("the schema does declare it — which is what made the flat/nested question real")
                .contains("additionalProperties");

        for (Recorded.Entry entry : Recorded.manifest()) {
            if (!entry.file().startsWith("entity/") && !entry.file().startsWith("listing/")) {
                continue;
            }
            assertThat(Recorded.json(entry.file()).toString())
                    .as("%s — custom fields are flat: `status` sits beside `type` at the top level, so a "
                            + "nativeField is written the same way for a system and a custom field, and "
                            + "the connector needs no routing table (D-SF7)", entry.file())
                    .doesNotContain("\"additionalProperties\"");
        }
    }

    // ------------------------------------------------------- the fixture itself

    /**
     * The recorded attach sequence, replayed request by request against the
     * fixture: each answer's status and the {@code storageId}s it leaves on the
     * entity have to be what the running instance answered. The rule the
     * fixture follows is read off these recordings rather than off any
     * documented semantics, so this is what keeps it from being a guess.
     */
    @Test
    void theFixtureAnswersTheRecordedAttachSequenceAsTheInstanceDid() throws Exception {
        stub.seed("PPTS-31", Instant.parse("2026-09-16T09:19:17Z"), Map.of("name", "probe attachments"));
        java.net.http.HttpClient http = java.net.http.HttpClient.newHttpClient();

        // The manifest is sorted by file name, so the order record.sh took them
        // in is written out here; the detach between the last two is not an
        // attach and is left out, which the empty list makes immaterial.
        List<String> recordedOrder = List.of(
                "attachments/attach-storage-id-only-400.json",
                "attachments/attach-200.json",
                "attachments/attach-again-idempotent-200.json",
                "attachments/attach-single-onto-one-adds-200.json",
                "attachments/attach-single-onto-two-replaces-200.json",
                "attachments/attach-full-set-200.json",
                "attachments/attach-unknown-storage-id-200.json",
                "attachments/attach-empty-clears-200.json");
        Map<String, Recorded.Entry> byFile = new java.util.HashMap<>();
        Recorded.manifest().forEach(entry -> byFile.put(entry.file(), entry));

        List<String> replayed = new ArrayList<>();
        for (String file : recordedOrder) {
            Recorded.Entry entry = byFile.get(file);
            assertThat(entry).as("%s is in the manifest", file).isNotNull();
            String request = new String(Recorded.bytes(
                    entry.file().replace(".json", ".request.json")), java.nio.charset.StandardCharsets.UTF_8);
            java.net.http.HttpResponse<String> answered = http.send(
                    java.net.http.HttpRequest.newBuilder(java.net.URI.create(wireMock.baseUrl() + entry.path()))
                            .header("Authorization", "Bearer " + FAKE_TOKEN)
                            .header("Content-Type", "application/json")
                            .method("PATCH", java.net.http.HttpRequest.BodyPublishers.ofString(request))
                            .build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            replayed.add(entry.file());

            assertThat(answered.statusCode()).as(entry.file()).isEqualTo(entry.status());
            if (entry.status() == 200) {
                assertThat(storageIdsIn(parse(answered.body())))
                        .as("%s — the attachments the fixture leaves on the entity", entry.file())
                        .containsExactlyElementsOf(storageIdsIn(Recorded.json(entry.file())));
            }
        }

        assertThat(byFile.keySet().stream().filter(file -> file.startsWith("attachments/attach-")
                        && !file.endsWith(".request.json")))
                .as("every recorded attach is replayed — a new one added to record.sh belongs in the order above")
                .containsExactlyInAnyOrderElementsOf(replayed);
    }

    /**
     * The subresource answers the attribute under <b>its own key</b>, and as an
     * <b>array</b> even where the entity carries no such key.
     *
     * <p>There is no published schema for these paths, so the loops above skip
     * them and this is the whole of what holds the fixture to the recordings.
     * The shape is read off {@code comments/attribute-read-200.json}, the one
     * recording of such a read this module has; the absent-key case is not
     * recorded and is served the way the recorded one is rather than as
     * {@code null}, which is what a bare {@code path} serialises to. Both
     * matter to a reader of this fixture and neither is visible from the
     * connector today: it walks the value either way, and an {@code isArray()}
     * put in front of that read tomorrow would diverge from the system exactly
     * where the subresource has a fixture at all.
     */
    @Test
    void aSubresourceAnswersUnderItsOwnKeyAndAsAnArrayEvenWhereTheEntityHasNoSuchKey() throws Exception {
        assertThat(Recorded.json("comments/attribute-read-200.json").path("comments").isArray())
                .as("the recorded shape: the attribute alone, under its own key, as a list")
                .isTrue();

        stub.seed("PPTS-1", Instant.parse("2026-08-19T10:00:00Z"), Map.of("name", "a task"));
        JsonNode served = parse(java.net.http.HttpClient.newHttpClient().send(
                java.net.http.HttpRequest.newBuilder(java.net.URI.create(
                                wireMock.baseUrl() + "/api/v1/entities/PPTS-1/attributes/aKeyThisEntityHasNot"))
                        .header("Authorization", "Bearer " + FAKE_TOKEN)
                        .GET()
                        .build(),
                java.net.http.HttpResponse.BodyHandlers.ofString()).body());

        assertThat(served.has("aKeyThisEntityHasNot"))
                .as("the answer is the attribute wrapped in an object, never the whole entity")
                .isTrue();
        assertThat(served.path("aKeyThisEntityHasNot").isArray())
                .as("and a list, because `null` is not a shape this system was ever seen to answer")
                .isTrue();
    }

    /**
     * <b>The reading the whole link write path rests on</b>, and until
     * 2026-09-24 the one carried over by analogy: {@code currentLinks} reads
     * {@code body.path(nativeField)}, so if a link subresource answered a bare
     * array instead of wrapping it, the held list would come back empty —
     * nothing would ever be filtered and nothing would ever be removed, without
     * a single refusal. Measured now for both link fields rather than inferred
     * from {@code comments}.
     */
    @Test
    void bothLinkFieldsAnswerTheirSubresourceUnderTheirOwnKey() {
        for (String field : List.of("relations", "children")) {
            JsonNode empty = Recorded.json(field.equals("relations")
                    ? "relations/attribute-read-empty-200.json"
                    : "relations/children-attribute-read-empty-200.json");
            assertThat(empty.has(field))
                    .as("%s: the array is wrapped under the field's own key, which is what "
                            + "`currentLinks` reads it out of", field)
                    .isTrue();
            assertThat(empty.path(field).isArray()).isTrue();
        }

        JsonNode held = Recorded.json("relations/attribute-read-after-add-200.json");
        assertThat(held.path("relations")).hasSize(1);
        assertThat(held.path("relations").get(0).has("relationId"))
                .as("and a process link comes back carrying the identifier its removal is addressed by "
                        + "— the one thing the canonical value does not hold")
                .isTrue();
        assertThat(Recorded.json("relations/children-attribute-read-after-add-200.json")
                .path("children").get(0).isTextual())
                .as("while a child comes back as a bare identifier, addressed by itself")
                .isTrue();
    }

    /**
     * Removal: {@code 204} for both fields, and the change time moves for
     * exactly one of them.
     *
     * <p>The asymmetry is the measurement task 5.1 was owed and the fixture had
     * been asserting conservatively without it. It matters beyond the fixture:
     * a process link removed in sferaTasks is <b>invisible to polling</b>,
     * which is the same shape LINK-19 rests on for a detached attachment, while
     * a child removed there is visible.
     */
    @Test
    void aLinkRemovalAnswers204AndMovesTheChangeTimeForTheHierarchyAlone() {
        assertThat(Recorded.entry("relations/detach-204.json").status()).isEqualTo(204);
        assertThat(Recorded.entry("relations/children-detach-204.json").status()).isEqualTo(204);

        assertThat(changeTimeOf("relations/host-after-detach.json"))
                .as("a process link removed: the entity's change time stays where it was, so a poll "
                        + "never learns of it")
                .isEqualTo(changeTimeOf("relations/host-before-detach.json"));
        assertThat(changeTimeOf("relations/target-after-detach.json"))
                .as("and the same on the other end, which loses the inverse in the same request")
                .isEqualTo(changeTimeOf("relations/target-before-detach.json"));

        assertThat(changeTimeOf("relations/parent-after-detach.json"))
                .as("a child removed: the change time DOES move — the two link fields differ, and a "
                        + "fixture moving it for both would hide the invisible case")
                .isAfter(changeTimeOf("relations/parent-before-detach.json"));
    }

    /**
     * The inverse sferaTasks writes onto the other entity for itself, and the
     * two things measured about it on 2026-09-24.
     *
     * <p><b>Its type follows the catalogue's own inverse</b>, which for
     * {@code duplicates} is {@code duplicates} itself — so both records of a
     * duplicate pair read the link back, where a directional type leaves the
     * other end carrying something else. And <b>that write does not move the
     * other entity's change time</b>, so the mirror is not delivered to a poll
     * of the counterpart.
     */
    @Test
    void theInverseIsWrittenWithTheCataloguesOwnInverseTypeAndMovesNoChangeTimeThere() {
        assertThat(Recorded.json("relations/mirror-on-target-200.json").path("relations").get(0)
                .path("type").asText())
                .as("`relatedTo` is its own inverse")
                .isEqualTo("relatedTo");
        assertThat(Recorded.json("relations/duplicates-symmetric-inverse-200.json").path("relations")
                .get(0).path("type").asText())
                .as("and so is `duplicates` — which is what makes the counterpart's canonical set "
                        + "non-empty, not empty as this module read it before the measurement")
                .isEqualTo("duplicates");
        assertThat(Recorded.json("relations/directed-inverse-is-another-type-200.json").path("relations")
                .get(0).path("type").asText())
                .as("a directional type for contrast: the other end holds the inverse, under a name of "
                        + "its own")
                .isEqualTo("isBlockedBy");

        assertThat(changeTimeOf("relations/host-after-add.json"))
                .as("the write moves the change time of the entity it was addressed to")
                .isAfter(changeTimeOf("relations/host-before-add.json"));
        assertThat(changeTimeOf("relations/target-after-add.json"))
                .as("and leaves the OTHER entity's where it was, although it now holds the inverse — so "
                        + "a poll of the counterpart is not woken by a link the platform never wrote "
                        + "for it")
                .isEqualTo(changeTimeOf("relations/target-before-add.json"));
    }

    /**
     * A named divergence, and one the schema check above cannot see:
     * {@code VmApiError} declares no required property, so a refusal carrying
     * no {@code message} at all validates against it vacuously.
     *
     * <p>sferaTasks answers the {@code {add, remove}} wrapper in <b>Spring's
     * own</b> envelope, because that body never parses into the request type.
     * The connector already reads this correctly — it falls back to the whole
     * body where {@code message} is absent — and the point of pinning it is
     * that nothing else would report a connector which stopped doing so.
     */
    @Test
    void aRefusalMayArriveInAnEnvelopeCarryingNoMessageAtAll() {
        JsonNode refused = Recorded.json("relations/wrapper-add-remove-objects-400.json");

        assertThat(refused.has("message"))
                .as("the envelope this system's own contract describes is not the only one it answers")
                .isFalse();
        assertThat(refused.path("detail").asText()).isEqualTo("Failed to read request");
        assertThat(validate(API_ERROR, refused))
                .as("and the published schema cannot tell: it requires nothing, so this validates as a "
                        + "VmApiError — which is why the divergence is named here rather than left to "
                        + "the loop above")
                .isEmpty();
    }

    /**
     * A field name this entity type does not have — the one value on the link
     * path written by hand in a flow's document, and so the one that can be
     * wrong. It is refused {@code 400} and named, not answered with an empty
     * list, so a typo in a {@code nativeField} arrives as something rather than
     * as nothing.
     */
    @Test
    void aLinkFieldNameTheTypeDoesNotHaveIsRefusedAndNamed() {
        assertThat(Recorded.entry("relations/unknown-attribute-name-400.json").status())
                .as("not a 404, so it is not the branch `absentRecordOrRefusedField` settles by asking "
                        + "the record, and not a 200 with an empty list either")
                .isEqualTo(400);
        assertThat(Recorded.json("relations/unknown-attribute-name-400.json").path("message").asText())
                .contains("nosuchfield");
    }

    /** The entity's change time as the wire serves it. */
    private static Instant changeTimeOf(String recording) {
        return Instant.parse(Recorded.json(recording).path("updateDate").asText());
    }

    private static List<String> storageIdsIn(JsonNode entity) {
        List<String> ids = new ArrayList<>();
        entity.path("attachments").forEach(element -> ids.add(element.path("storageId").asText()));
        return ids;
    }

    @Test
    void everyBodyTheFixtureServesValidatesAgainstThePublishedSchemaForThatOperation() {
        stub.seed("PPTS-1", Instant.parse("2026-08-21T11:17:31Z"), Map.of("name", "a task"));
        SferaTasksConnector connector = connector(5);

        connector.listChanged(WHOLE_SELECTION, Instant.EPOCH, Optional.empty());
        connector.get("PPTS-1");
        connector.get("PPTS-does-not-exist");
        connector.update("PPTS-1", new org.tasksyncronizer.core.connector.EntityPatch(List.of(
                new org.tasksyncronizer.core.connector.CanonFieldChange.ResolvedValue(
                        "title", "name", org.tasksyncronizer.core.connector.FieldKind.SCALAR,
                        JSON.getNodeFactory().textNode("patched")))));

        List<String> violations = new ArrayList<>();
        int checked = 0;
        for (ServeEvent event : wireMock.getAllServeEvents()) {
            String path = event.getRequest().getUrl().split("\\?", 2)[0];
            String method = event.getRequest().getMethod().getName();
            int status = event.getResponse().getStatus();
            Optional<String> schema = schemaFor(method, path, status);
            if (schema.isEmpty()) {
                continue;
            }
            checked++;
            JsonNode body = parse(event.getResponse().getBodyAsString());
            for (Error failure : validate(schema.get(), body)) {
                violations.add(method + " " + path + " " + failure.getInstanceLocation() + ": "
                        + failure.getMessage());
            }
        }

        assertThat(checked)
                .as("a listing, two reads and a write — the calls above that the published subset"
                        + " carries a schema for")
                .isGreaterThanOrEqualTo(4);
        assertThat(violations)
                .as("a fixture drifting from the contract is a failing test, not a discovery in "
                        + "production (SFERA-16.1)")
                .isEmpty();
    }

    @Test
    void theFixtureServesTheSameNineteenUndeclaredFieldsTheRealSystemDoes() {
        stub.seed("PPTS-1", Instant.parse("2026-08-21T11:17:31Z"), Map.of("name", "a task"));
        Set<String> declared = declaredPropertiesOf(ENTITY);

        JsonNode served = connector(5).get("PPTS-1").orElseThrow().nativePayload();

        List<String> undeclared = new ArrayList<>();
        served.fieldNames().forEachRemaining(name -> {
            if (!declared.contains(name)) {
                undeclared.add(name);
            }
        });
        assertThat(undeclared)
                .as("a fixture serving only what the schema declares would let a connector reading one of "
                        + "the other nineteen pass here and fail against the system — and a fixture that "
                        + "quietly stopped serving one of them has to fail here too")
                .containsExactlyInAnyOrderElementsOf(UNDECLARED_BY_THE_SCHEMA);
    }

    // ---------------------------------------------------------------- utils

    /** Which published schema an answer to this request has to satisfy. */
    private static Optional<String> schemaFor(String method, String path, int status) {
        if (status >= 400) {
            return path.startsWith("/api/v1/entities")
                    ? Optional.of(API_ERROR)
                    : Optional.empty();
        }
        if (path.equals("/api/v1/entities")) {
            return Optional.of(method.equals("POST") ? ENTITY : ENTITY_PAGE);
        }
        if (path.endsWith("/history-versions")) {
            return Optional.of(HISTORY_VERSIONS);
        }
        // The generic attribute operations answer with the attribute alone
        // (`{"comments":[…]}`), not with an entity, and are not among the eight
        // operations the trimmed contract keeps — so there is nothing published
        // to hold them to. Their refusals still are, above.
        if (path.contains("/attributes/")) {
            return Optional.empty();
        }
        if (path.startsWith("/api/v1/entities/")) {
            return Optional.of(ENTITY);
        }
        return Optional.empty();
    }

    /**
     * The published schema, resolved inside the contract document so its
     * {@code $ref} closure resolves — which is why the recording keeps that
     * closure rather than one schema in isolation.
     */
    private static Iterable<Error> validate(String schemaName, JsonNode instance) {
        return COMPILED.get(schemaName).validate(instance.toString(), InputFormat.JSON);
    }

    private static Schema compile(String name) {
        ObjectNode wrapper = JSON.createObjectNode();
        if (name.equals(HISTORY_VERSIONS)) {
            wrapper.put("type", "array")
                    .putObject("items")
                    .put("$ref", "#/components/schemas/VmEntityHistoryVersion");
        } else {
            wrapper.put("$ref", "#/components/schemas/" + name);
        }
        wrapper.set("components", CONTRACT.get("components"));
        return SCHEMAS.getSchema(wrapper.toString(), InputFormat.JSON);
    }

    private static Set<String> declaredPropertiesOf(String schema) {
        Set<String> declared = new LinkedHashSet<>();
        CONTRACT.path("components").path("schemas").path(schema).path("properties")
                .fieldNames().forEachRemaining(declared::add);
        return declared;
    }

    private static String sha256Of(byte[] raw) {
        try {
            StringBuilder hex = new StringBuilder(64);
            for (byte digested : MessageDigest.getInstance("SHA-256").digest(raw)) {
                hex.append(Character.forDigit((digested >> 4) & 0xF, 16))
                        .append(Character.forDigit(digested & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required of every JVM", e);
        }
    }

    private static JsonNode parse(String body) {
        try {
            return JSON.readTree(body);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
