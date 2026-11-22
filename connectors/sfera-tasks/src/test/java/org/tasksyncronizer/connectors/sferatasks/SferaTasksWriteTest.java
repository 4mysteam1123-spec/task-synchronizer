package org.tasksyncronizer.connectors.sferatasks;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.tasksyncronizer.core.connector.AttachmentUpload;
import org.tasksyncronizer.core.connector.CommentDraft;
import org.tasksyncronizer.core.connector.CommentTextFormat;
import org.tasksyncronizer.core.connector.CanonFieldChange;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.CreateRefusedException;
import org.tasksyncronizer.core.connector.EntityDraft;
import org.tasksyncronizer.core.connector.EntityPatch;
import org.tasksyncronizer.core.connector.FieldKind;
import org.tasksyncronizer.core.connector.TransientConnectorException;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tasks 4.3-4.9 and 5.1: how this connector writes to the real API, what it
 * refuses to substitute, and how it deletes through a lifecycle that takes two
 * steps.
 */
class SferaTasksWriteTest extends SferaTasksTestBase {

    private static final Instant T1 = Instant.parse("2026-08-19T10:00:01Z");

    /** The four values sferaTasks demands of a creation, all of them mapped fields. */
    private static final List<CanonFieldChange.ResolvedValue> COMPLETE_DRAFT = List.of(
            value("title", "name", "a new task"),
            value("kind", "type", "task"),
            value("space", "area", "PPTS"),
            value("urgency", "priority", "average"));

    // ---------------------------------------------------------------- create

    @Test
    void creationSubmitsTheResolvedDraftAndReturnsTheNumberSferaTasksAssigned() {
        String number = connector(10).create(new EntityDraft("task", COMPLETE_DRAFT));

        assertThat(number)
                .as("identity is the entity's number, which is what the pair records (D-SF6)")
                .startsWith("PPTS-");
        assertThat(stub.entity(number)).hasValueSatisfying(entity -> {
            assertThat(entity.get("name").asText()).isEqualTo("a new task");
            assertThat(entity.get("type").asText()).isEqualTo("task");
        });
    }

    /**
     * Task 4.2, on the write side. A custom field goes in flat, beside the
     * system ones — the shape reads use, so canonization and write-back address
     * the same place (D-SF7). The instance accepts it nested too, and the
     * connector does not, deliberately.
     */
    @Test
    void aCustomFieldIsWrittenFlatAtTheTopLevelAndReadsBackFromThere() {
        List<CanonFieldChange.ResolvedValue> draft = new ArrayList<>(COMPLETE_DRAFT);
        draft.add(value("workflowStatus", "status", "inProgress"));

        String number = connector(10).create(new EntityDraft("task", draft));

        assertThat(bodiesIssued("POST")).singleElement().satisfies(body -> assertThat(body)
                .as("no routing table and no schema lookup: `status` is a custom field and is addressed "
                        + "exactly like `name` (D-SF7, observed)")
                .contains("\"status\":\"inProgress\""));
        assertThat(stub.entity(number))
                .hasValueSatisfying(entity -> assertThat(entity.get("status").asText()).isEqualTo("inProgress"));
    }

    /**
     * Task 4.4-4.5. sferaTasks requires four fields on creation and its own
     * schema declares two of them (D-SF16). The connector substitutes none: a
     * default chosen here would file every record the flow synchronizes under
     * one guess, succeed, and leave no error anywhere.
     */
    @Test
    void aCreationMissingAFieldSferaTasksRequiresFailsNamingItAndCreatesNothing() {
        for (String missing : List.of("type", "area", "priority")) {
            List<CanonFieldChange.ResolvedValue> incomplete = COMPLETE_DRAFT.stream()
                    .filter(change -> !change.nativeField().equals(missing))
                    .toList();

            assertThatThrownBy(() -> connector(10).create(new EntityDraft("task", incomplete)))
                    .as("the refusal is sferaTasks' own and names what is absent; inventing a value here "
                            + "would substitute the connector's judgement for the flow's mapping (D-SF1)")
                    .as("and it is named as a creation sferaTasks did not take (SFERA-23): unnamed, the"
                            + " core reads it as a counterpart that may exist and reserves the pair for ever")
                    .isInstanceOf(CreateRefusedException.class);
            assertThat(stub.visibleNumbers())
                    .as("a refused creation creates nothing")
                    .isEmpty();
        }
    }

    /**
     * Task 4.5's second half, and SFERA-7.4. A mapping naming a native field
     * sferaTasks does not have is refused by sferaTasks itself, and that
     * refusal has to reach the caller: a write reported as successful would
     * leave the field unsynchronized forever.
     */
    @Test
    void aFieldSferaTasksDoesNotKnowIsRefusedByItAndTheRefusalIsPassedOnNamingTheField() {
        List<CanonFieldChange.ResolvedValue> draft = new ArrayList<>(COMPLETE_DRAFT);
        draft.add(value("whatever", "garbageField", "x"));

        assertThatThrownBy(() -> connector(10).create(new EntityDraft("task", draft)))
                .as("a creation refusal and not a field refusal: sferaTasks names the field only in its"
                        + " text, and a connector unsure which field was refused does not guess (SFERA-23)")
                .isInstanceOf(CreateRefusedException.class)
                .hasMessageContaining("garbageField");
    }

    @Test
    void theSelectionLabelNeverReachesTheRequestAsATypeCode() {
        connector(10).create(new EntityDraft("a-label-the-analyst-chose", COMPLETE_DRAFT));

        assertThat(bodiesIssued("POST")).allSatisfy(body -> assertThat(body)
                .as("`type` is a mapped field like any other; the flow's label for a selection is not a "
                        + "sferaTasks type code, and substituting it files every record under one type")
                .doesNotContain("a-label-the-analyst-chose"));
    }

    @Test
    void aCreationAnsweredWithoutANumberRaisesRatherThanReturningQuietly() {
        stub.omitNumberOnNextCreate();

        assertThatThrownBy(() -> connector(10).create(new EntityDraft("task", COMPLETE_DRAFT)))
                .as("the core records the returned id onto the reserved pair the instant create returns; "
                        + "a creation that cannot be recorded is an entity nothing names")
                .isInstanceOf(ConnectorException.class)
                .as("sferaTasks took this one, so the record may well be there: named as a refusal it"
                        + " would be created a second time (SFERA-23.2, CONN-26.3)")
                .isNotInstanceOf(CreateRefusedException.class);
    }

    /**
     * Every creation refusal recorded against a running sferaTasks, served as it
     * answered — and after none of them did a record appear (SFERA-23).
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "write/create-without-area-400.json",
            "write/create-without-priority-400.json",
            "write/create-without-type-400.json",
            "write/create-name-and-type-only-400.json",
            "write/create-unknown-field-400.json"})
    void aRecordedCreationRefusalIsTheNamedRefusal(String recording) {
        // A bare server rather than the stub: the stub's transformer answers
        // every request itself, and this is the recording as sferaTasks sent it.
        com.github.tomakehurst.wiremock.WireMockServer recorded = new com.github.tomakehurst.wiremock.WireMockServer(
                com.github.tomakehurst.wiremock.core.WireMockConfiguration.options().dynamicPort());
        recorded.start();
        try {
            recorded.stubFor(post(urlPathEqualTo("/api/v1/entities"))
                    .willReturn(aResponse().withStatus(400)
                            .withHeader("Content-Type", "application/json")
                            .withBody(Recorded.json(recording).toString())));
            SferaTasksConnector connector = new SferaTasksConnector(
                    SferaTasksSettings.from(Map.of(
                            SferaTasksSettings.BASE_URL_VARIABLE, recorded.baseUrl(),
                            SferaTasksSettings.TOKEN_VARIABLE, FAKE_TOKEN)::get),
                    org.tasksyncronizer.core.connector.ExternalApiGuard.unrestricted("sfera-tasks"),
                    10);

            assertThatThrownBy(() -> connector.create(new EntityDraft("task", COMPLETE_DRAFT)))
                    .isInstanceOf(CreateRefusedException.class);
        } finally {
            recorded.stop();
        }
    }

    // ---------------------------------------------------------------- update

    @Test
    void aOneFieldPatchIssuesOnePartialWriteCarryingThatFieldAloneAndReadsNothingFirst() {
        stub.seed("PPTS-1", T1, Map.of("name", "before", "description", "untouched"));

        connector(10).update("PPTS-1", new EntityPatch(List.of(value("title", "name", "after"))));

        List<LoggedRequest> issued = requestsIssued();
        assertThat(issued).singleElement().satisfies(request -> {
            assertThat(request.getUrl()).isEqualTo("/api/v1/entities/PPTS-1");
            assertThat(request.getMethod().getName())
                    .as("a whole-resource PUT discards every sferaTasks field outside this flow's "
                            + "mapping, on every cycle (D99)")
                    .isEqualTo("PATCH");
            assertThat(request.getBodyAsString()).contains("after").doesNotContain("description");
        });
        assertThat(issued)
                .as("supportsPartialUpdate: true is a promise that update needs no current state (D108)")
                .noneSatisfy(request -> assertThat(request.getMethod().getName()).isEqualTo("GET"));
        assertThat(stub.entity("PPTS-1")).hasValueSatisfying(entity -> {
            assertThat(entity.get("name").asText()).isEqualTo("after");
            assertThat(entity.get("description").asText())
                    .as("a field the patch did not name is untouched")
                    .isEqualTo("untouched");
        });
    }

    /**
     * SFERA-22.4 and task 3.4, replacing the check that asserted the
     * {@code {add, remove}} body: the running system refuses that shape, so a
     * stub taking it proved nothing. The delta is still the core's (D117) —
     * what changed is how it reaches sferaTasks.
     *
     * <p>Removals go first. A change that drops one target and adds another
     * under the same type would, in the reverse order, offer a link the entity
     * still holds and be refused together with everything else in the patch.
     */
    @Test
    void aRemovalIsItsOwnCallAddressedByTheIdentifierTheReadShowedAndItPrecedesTheAdditions() {
        stub.seed("PPTS-1", T1, Map.of("name", "linked"));
        stub.seedLink("PPTS-1", "children", new TextNode("PPTS-9"));

        connector(10).update("PPTS-1", new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange("child_tasks", "children",
                        List.of(new TextNode("PPTS-8")), List.of(new TextNode("PPTS-9"))))));

        assertThat(writesIssued())
                .as("the removal is addressed by what the read showed, and it comes first")
                .containsExactly(
                        "DELETE /api/v1/entities/PPTS-1/attributes/children/PPTS-9",
                        "PATCH /api/v1/entities/PPTS-1");
        assertThat(bodiesIssued("PATCH"))
                .as("neither an empty list nor a list without the target says 'remove' here: one clears "
                        + "nothing and the other merely appends")
                .containsExactly("{\"children\":[\"PPTS-8\"]}");
        assertThat(targetsOf("PPTS-1", "children")).containsExactly("PPTS-8");
    }

    /**
     * SFERA-22.4 on the field whose elements carry an identifier of their own:
     * a process link is addressed by its {@code relationId}, a child by the
     * target's number — and the connector tells the two apart by the shape of
     * what it read, not by the field's name (D104).
     */
    @Test
    void aProcessLinkIsRemovedByItsOwnIdentifierAndAChildByItsTargetNumber() {
        stub.seed("MONOREPO-5", T1, Map.of("name", "linked"));
        stub.seedLink("MONOREPO-5", "relations", relation("relatedTo", "MONOREPO-6"));

        connector(10).update("MONOREPO-5", new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange("related_tasks", "relations",
                        List.of(), List.of(relation("relatedTo", "MONOREPO-6"))))));

        assertThat(writesIssued())
                .as("the relation's own identifier is what the system removes by, and it exists only in "
                        + "what was read — the canonical value has no such thing")
                .containsExactly("DELETE /api/v1/entities/MONOREPO-5/attributes/relations/1");
        assertThat(targetsOf("MONOREPO-5", "relations")).isEmpty();
    }

    /**
     * Task 3.3. The postcondition a removal asks for is that the link is not
     * there, and for a link the read does not show it already holds (D4).
     * Hunting it with a second request would answer a question nothing asked.
     */
    @Test
    void aLinkTheReadDoesNotShowCountsAsAlreadyRemovedAndRaisesNothing() {
        stub.seed("PPTS-1", T1, Map.of("name", "linked"));

        assertThatCode(() -> connector(10).update("PPTS-1", new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange("child_tasks", "children",
                        List.of(), List.of(new TextNode("PPTS-9")))))))
                .doesNotThrowAnyException();

        assertThat(writesIssued())
                .as("nothing is there to remove and nothing is left to add, so no write is made at all")
                .isEmpty();
    }

    // ----------------------------------------------------------------- links

    /**
     * SFERA-22.1. The body sferaTasks takes is a <b>top-level list</b>, and the
     * {@code {add, remove}} wrapper the D117 delta falls into naturally is
     * taken by nothing here: measured against the running system, a list of
     * identifiers inside such a wrapper and a list of objects inside one are
     * both refused {@code 400}, while the bare list is accepted.
     */
    @Test
    void aLinkChangeIsSentAsATopLevelListAndNeverAsAnAddRemoveWrapper() {
        stub.seed("PPTS-1", T1, Map.of("name", "linked"));

        connector(10).update("PPTS-1", new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange(
                        "child_tasks", "children", List.of(new TextNode("PPTS-9")), List.of()))));

        assertThat(bodiesIssued("PATCH")).singleElement().satisfies(body -> assertThat(body)
                .as("the wrapper is refused by the running system in both of its forms")
                .isEqualTo("{\"children\":[\"PPTS-9\"]}"));
    }

    /**
     * SFERA-22.2. The element is what the flow's write expression produced —
     * for a process link an object carrying its type (D104). The connector
     * neither substitutes a type, nor derives one from the native field name,
     * nor checks it against the system's relation-type catalogue: an unknown
     * type is refused by sferaTasks itself, and that refusal is a message about
     * the flow's configuration.
     *
     * <p>Both halves are asserted, because separately either is satisfied by
     * the wrong thing: the element has to leave this process <b>untouched</b>,
     * and what turns it down has to be the <b>system</b> — «Тип связи … не
     * существует», measured 2026-09-23 and reproduced by the fixture. A
     * connector that vetted the type would refuse before any request, and a
     * fixture that took an unknown type would leave a wrong document looking
     * correct here for ever.
     */
    @Test
    void theTypeTheWriteExpressionProducedTravelsUntouchedAndIsRefusedByTheSystemAndNotHere() {
        stub.seed("MONOREPO-5", T1, Map.of("name", "linked"));

        assertThatThrownBy(() -> connector(10).update("MONOREPO-5", new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange("related_tasks", "relations",
                        List.of(element("{\"type\":\"aTypeThisConnectorHasNeverHeardOf\","
                                + "\"entity\":\"MONOREPO-6\"}")),
                        List.of())))))
                .as("refused by the system and named by it, which is what reaches the flow's author")
                .isInstanceOf(ConnectorException.class)
                .hasMessageContaining("aTypeThisConnectorHasNeverHeardOf");

        assertThat(bodiesIssued("PATCH")).singleElement().satisfies(body -> assertThat(body)
                .as("the type is data the flow resolved, not a decision of the connector (D104)")
                .isEqualTo("{\"relations\":[{\"type\":\"aTypeThisConnectorHasNeverHeardOf\","
                        + "\"entity\":\"MONOREPO-6\"}]}"));
        assertThat(targetsOf("MONOREPO-5", "relations"))
                .as("the whole patch is turned down, not the one element")
                .isEmpty();
    }

    /**
     * SFERA-22.3 and SFERA-15.3. The second entity of a mirrored pair already
     * carries the link, because sferaTasks wrote the inverse itself when the
     * first one was written (SFERA-15) — and a repeat is refused together with
     * the <b>whole</b> patch, so one already-present element would take every
     * other link of the same change down with it.
     */
    @Test
    void aLinkTheEntityAlreadyCarriesIsNotSentAndTheRestOfTheChangeIsStillWritten() {
        stub.seed("MONOREPO-6", T1, Map.of("name", "the mirrored side"));
        stub.seedLink("MONOREPO-6", "relations", relation("relatedTo", "MONOREPO-5"));

        connector(10).update("MONOREPO-6", new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange("related_tasks", "relations",
                        List.of(relation("relatedTo", "MONOREPO-5"), relation("relatedTo", "MONOREPO-7")),
                        List.of()))));

        assertThat(bodiesIssued("PATCH")).singleElement().satisfies(body -> assertThat(body)
                .as("sferaTasks refuses a repeat together with the whole patch, so the one it already "
                        + "holds would carry the other away with it")
                .contains("MONOREPO-7")
                .doesNotContain("MONOREPO-5"));
        assertThat(targetsOf("MONOREPO-6", "relations"))
                .as("the link the change asked for is on the entity either way")
                .containsExactly("MONOREPO-5", "MONOREPO-7");
    }

    /**
     * Task 2.3. One target is legitimately linked under several types at once,
     * so what is already held is a <b>pair</b> of type and target. Filtering on
     * the target alone would drop the second link silently.
     */
    @Test
    void aTargetAlreadyLinkedUnderOneTypeIsStillSentUnderAnother() {
        stub.seed("MONOREPO-6", T1, Map.of("name", "two links, one target"));
        stub.seedLink("MONOREPO-6", "relations", relation("relatedTo", "MONOREPO-5"));

        connector(10).update("MONOREPO-6", new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange("duplicate_tasks", "relations",
                        List.of(relation("duplicates", "MONOREPO-5")), List.of()))));

        assertThat(bodiesIssued("PATCH")).singleElement().satisfies(body -> assertThat(body)
                .as("what is held is the pair; the same target under another type is a different link")
                .contains("duplicates"));
        assertThat(stub.entity("MONOREPO-6")).hasValueSatisfying(entity ->
                assertThat(entity.withArray("relations")).hasSize(2));
    }

    /**
     * SFERA-15.2 and SFERA-15.3 together: the filter governs the outgoing body
     * and nothing else. What the connector reports about the entity is still
     * everything the system holds — the mirrored link included, unmarked.
     */
    @Test
    void filteringNarrowsTheRequestAndNeverWhatTheConnectorReportsAboutTheEntity() {
        stub.seed("MONOREPO-6", T1, Map.of("name", "the mirrored side"));
        stub.seedLink("MONOREPO-6", "relations", relation("relatedTo", "MONOREPO-5"));

        assertThatCode(() -> connector(10).update("MONOREPO-6", new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange("related_tasks", "relations",
                        List.of(relation("relatedTo", "MONOREPO-5")), List.of())))))
                .as("the link the change asked for is already there: that is not a failure")
                .doesNotThrowAnyException();

        assertThat(bodiesIssued("PATCH"))
                .as("nothing was left to send, so nothing is sent — an empty list would only move "
                        + "updateDate and have the next poll read the platform's own write")
                .isEmpty();
        assertThat(connector(10).get("MONOREPO-6"))
                .hasValueSatisfying(entity -> assertThat(entity.nativePayload().withArray("relations").toString())
                        .as("the filter touches the request; what is read back is the whole set, and the "
                                + "mirrored link is not marked as derived (SFERA-15.2)")
                        .contains("MONOREPO-5"));
    }

    /**
     * SFERA-22.3 and the key that is not {@code relationId}. The schema
     * sferaTasks publishes for {@code relations} declares <b>four</b> keys —
     * {@code relationId}, {@code type}, {@code entity} and {@code properties}
     * ({@code recorded/catalogs/entity-type-task-attributes.json}) — and
     * {@code properties} is omitted only while it is empty. So a held element
     * carries more than a flow's write expression ever produces, and sameness
     * cannot be "everything apart from the one key we know the system assigns":
     * the next key it assigns stops every repeat being filtered, silently, and
     * a repeat is refused together with the whole patch, every cycle, for ever.
     *
     * <p>What is compared is therefore what the flow <b>declared</b> — the pair
     * of type and target here — against what is held, whatever else the system
     * put beside it.
     */
    @Test
    void aHeldLinkIsRecognisedThroughWhateverKeysTheSystemPutBesideTheDeclaredPair() {
        stub.seed("MONOREPO-6", T1, Map.of("name", "a link the system enriched"));
        stub.seedLink("MONOREPO-6", "relations", element(
                "{\"type\":\"relatedTo\",\"entity\":\"MONOREPO-5\",\"properties\":{\"weight\":\"1\"}}"));

        connector(10).update("MONOREPO-6", new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange("related_tasks", "relations",
                        List.of(relation("relatedTo", "MONOREPO-5")), List.of()))));

        assertThat(writesIssued())
                .as("the link is already there; offering it again is refused together with everything "
                        + "else the same patch carries")
                .isEmpty();
    }

    /**
     * The other half of that comparison, and the silent one: a removal that
     * does not recognise the held element issues no {@code DELETE} at all and
     * returns normally — so the core advances the snapshot by a link that is
     * still on the record, with no refusal, no incident and no log line.
     */
    @Test
    void aRemovalRecognisesTheHeldLinkThroughThoseSameKeysAndIsActuallyIssued() {
        stub.seed("MONOREPO-6", T1, Map.of("name", "a link the system enriched"));
        stub.seedLink("MONOREPO-6", "relations", element(
                "{\"type\":\"relatedTo\",\"entity\":\"MONOREPO-5\",\"properties\":{\"weight\":\"1\"}}"));

        connector(10).update("MONOREPO-6", new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange("related_tasks", "relations",
                        List.of(), List.of(relation("relatedTo", "MONOREPO-5"))))));

        assertThat(writesIssued())
                .as("the removal is addressed by the identifier the read showed, and it is made")
                .containsExactly("DELETE /api/v1/entities/MONOREPO-6/attributes/relations/1");
        assertThat(targetsOf("MONOREPO-6", "relations")).isEmpty();
    }

    /**
     * The read belongs to the <b>native field</b> and not to the change. Two
     * canonical fields legitimately address one native field — {@code
     * duplicateTasks} and {@code relatedTasks} both write to {@code relations}
     * in {@code config/flows/sfera-tfs-monorepo/flow.json} — and the core hands
     * those over as two changes (D117). Read per change, a patch carrying both
     * costs two reads where one answers, on every record of a backfill and
     * under the flow's advisory lock; and the second read answers about a
     * record the first write has already moved.
     */
    @Test
    void twoCanonicalFieldsAddressingOneNativeFieldReadItOnce() {
        stub.seed("MONOREPO-6", T1, Map.of("name", "two canonical fields, one native"));

        connector(10).update("MONOREPO-6", new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange("duplicate_tasks", "relations",
                        List.of(relation("duplicates", "MONOREPO-5")), List.of()),
                new CanonFieldChange.LinkSetChange("related_tasks", "relations",
                        List.of(relation("relatedTo", "MONOREPO-7")), List.of()))));

        assertThat(readsIssued())
                .as("the subresource belongs to the field, and one update reads it once")
                .containsExactly("/api/v1/entities/MONOREPO-6/attributes/relations");
        assertThat(targetsOf("MONOREPO-6", "relations"))
                .as("both changes are still carried")
                .containsExactly("MONOREPO-5", "MONOREPO-7");
    }

    /**
     * What one change wrote is part of what the next change of the same native
     * field must not offer again — which is the price of reading once, and the
     * reason the read is kept current by this connector rather than by asking
     * again. A stale set offers the element a second time, and a repeat takes
     * the whole patch down with it.
     */
    @Test
    void whatOneChangeWroteIsNotOfferedAgainByTheNextChangeOfTheSameNativeField() {
        stub.seed("MONOREPO-6", T1, Map.of("name", "one link named by two changes"));

        connector(10).update("MONOREPO-6", new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange("duplicate_tasks", "relations",
                        List.of(relation("duplicates", "MONOREPO-5")), List.of()),
                new CanonFieldChange.LinkSetChange("related_tasks", "relations",
                        List.of(relation("duplicates", "MONOREPO-5")), List.of()))));

        assertThat(bodiesIssued("PATCH"))
                .as("a set held from before the first write offers it again, and «Такая связь уже "
                        + "существует» refuses the whole patch")
                .containsExactly("{\"relations\":[{\"type\":\"duplicates\",\"entity\":\"MONOREPO-5\"}]}");
    }

    /**
     * SFERA-22.2 from the fixture's side. The type is mandatory and is not the
     * connector's to supply — so the fixture has to refuse an element without
     * one, exactly as the running system does (measured 2026-09-23). Accepted
     * by the fixture, an edit that projected an element down to its target, or
     * dropped the type while normalising, leaves this module's tests and the
     * contract suite green and gives {@code 400} on every link of every record
     * against the stand.
     */
    @Test
    void anElementWithNoTypeIsRefusedHereAsTheRunningSystemRefusesIt() {
        stub.seed("MONOREPO-6", T1, Map.of("name", "linked"));

        assertThatThrownBy(() -> connector(10).update("MONOREPO-6", new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange("related_tasks", "relations",
                        List.of(element("{\"entity\":\"MONOREPO-5\"}")), List.of())))))
                .isInstanceOf(ConnectorException.class);
        assertThat(targetsOf("MONOREPO-6", "relations"))
                .as("the whole patch is turned down, not the one element")
                .isEmpty();
    }

    /**
     * SFERA-7.5. The read this change adds is bounded by the field that forces
     * it: a patch carrying a scalar and a link reads before the link write and
     * never before the scalar one — and it reads the <b>link field's own
     * subresource</b>, not the entity.
     */
    @Test
    void theReadPrecedesTheLinkWriteAloneAndIsOfThatFieldsSubresource() {
        stub.seed("PPTS-1", T1, Map.of("name", "before"));

        connector(10).update("PPTS-1", new EntityPatch(List.of(
                value("title", "name", "after"),
                new CanonFieldChange.LinkSetChange(
                        "child_tasks", "children", List.of(new TextNode("PPTS-9")), List.of()))));
        connector(10).create(new EntityDraft("task", COMPLETE_DRAFT));

        assertThat(readsIssued())
                .as("one read, of the link field's own subresource — never of the entity, and never on "
                        + "the scalar or the creation path (SFERA-7.1)")
                .containsExactly("/api/v1/entities/PPTS-1/attributes/children");
    }

    /**
     * Task 2.5, stated as it is true rather than as the change's delta first
     * put it. Writing a comment reads nothing, and the ban holds there.
     *
     * <p>Uploading an attachment <b>does</b> read the entity, and always has:
     * an element sent alone onto an entity holding two <em>replaces</em> them,
     * so the connector reads and patches the full set (SFERA-19, measured
     * 2026-09-16). That read predates this change and is a separate named
     * exception to SFERA-7; what matters here is that the link read did not
     * spread to it — no path but the link write reads a link subresource.
     */
    @Test
    void theCommentPathReadsNothingAndNoPathButTheLinkWriteReadsALinkSubresource() {
        stub.seed("PPTS-1", T1, Map.of("name", "before"));

        connector(10).addComment("PPTS-1", new CommentDraft("перенесённый текст", CommentTextFormat.PLAIN));

        assertThat(readsIssued())
                .as("a comment is appended by the system, so there is nothing to read first (SFERA-7.1)")
                .isEmpty();

        connector(10).uploadAttachment("PPTS-1", new AttachmentUpload(
                "report.txt", "text/plain", 5,
                () -> new ByteArrayInputStream("hello".getBytes(StandardCharsets.UTF_8))));

        assertThat(readsIssued())
                .as("the attachment path's own read is of the entity and predates this change; no path "
                        + "other than a link write reads a link field's subresource")
                .allSatisfy(path -> assertThat(path).doesNotContain("/attributes/children")
                        .doesNotContain("/attributes/relations"));
    }

    // -------------------------------------------------------------- deletion

    /**
     * Task 4.7-4.8. Two steps, in order: a direct {@code Normal → Deleted} patch
     * is refused with {@code 400 "cannot be deleted unless it is archived"}
     * (D-SF3).
     */
    @Test
    void deletionArchivesFirstAndThenDeletes() {
        stub.seed("PPTS-22", T1, Map.of("name", "probe delete"));

        connector(10).delete("PPTS-22");

        assertThat(bodiesIssued("PATCH"))
                .as("the order had to be established against the running system: a list of permitted "
                        + "values says nothing about the transitions permitted between them")
                .containsExactly("{\"state\":\"Archived\"}", "{\"state\":\"Deleted\"}");
        assertThat(stub.entity("PPTS-22")).isEmpty();
        assertThat(stub.visibleNumbers()).doesNotContain("PPTS-22");
    }

    @Test
    void aDeletedEntityIsAbsentFromReadsAndFromEveryListingIncludingOneNamingItsState() {
        stub.seed("PPTS-22", T1, Map.of("name", "probe delete"));
        stub.seed("PPTS-1", T1, Map.of("name", "still here"));

        connector(10).delete("PPTS-22");

        assertThat(connector(10).get("PPTS-22"))
                .as("deletion here can be performed and not detected: the entity is simply gone, and a "
                        + "watermark poll cannot tell 'deleted' from 'unchanged since T' (D-SF11)")
                .isEmpty();
        assertThat(connector(10).listChanged(WHOLE_SELECTION, Instant.EPOCH, Optional.empty()).items())
                .extracting(entity -> entity.id())
                .containsExactly("PPTS-1");
    }

    @Test
    void deletingSomethingAlreadyDeletedSucceedsBecauseTheStateAskedForAlreadyHolds() {
        stub.seed("PPTS-22", T1, Map.of("name", "probe delete"));
        connector(10).delete("PPTS-22");

        assertThatCode(() -> connector(10).delete("PPTS-22"))
                .as("a retried tick will do exactly this, and D4 requires it to succeed")
                .doesNotThrowAnyException();
        assertThatCode(() -> connector(10).delete("PPTS-never-existed")).doesNotThrowAnyException();
    }

    /**
     * Task 4.8a. A crash between the two steps leaves the entity archived —
     * alive and visible to listings, by D-SF3 — and the retried deletion has to
     * carry it the rest of the way. The archive step then answers {@code 400
     * "уже архивирована"}, which must not raise.
     */
    @Test
    void aDeletionInterruptedBetweenItsStepsIsCarriedThroughByARetry() {
        stub.seed("PPTS-21", T1, SferaTasksStub.ARCHIVED, Map.of("name", "left archived by a crash"));

        assertThatCode(() -> connector(10).delete("PPTS-21"))
                .as("a connector raising on that 400 would make an interrupted deletion permanently "
                        + "unrecoverable, leaving the entity archived and visible to the flow")
                .doesNotThrowAnyException();
        assertThat(stub.entity("PPTS-21")).isEmpty();
        assertThat(bodiesIssued("PATCH"))
                .as("the archive refusal is an uncertainty the next step resolves — not a message to "
                        + "match on: those strings change with the system's version and locale")
                .containsExactly("{\"state\":\"Archived\"}", "{\"state\":\"Deleted\"}");
    }

    /**
     * D35's retry tiers key on the classification, and
     * {@code TransientConnectorException} <em>is</em> a
     * {@code ConnectorException} — so a {@code catch} on the supertype collects
     * a 503 or a dropped connection on the archive step as though sferaTasks
     * had refused the transition. The delete step is then issued against an
     * entity still {@code Normal}, refused {@code 400 "cannot be deleted unless
     * it is archived"}, and the two are reported together as a permanent
     * failure naming a cause that never happened: a network blip permanently
     * fails a deletion a retry would have carried through.
     */
    @Test
    void aBlipOnTheArchiveStepStaysRetryableInsteadOfBecomingAPermanentRefusal() {
        stub.seed("PPTS-22", T1, Map.of("name", "probe delete"));
        stub.answerNextWith(503);

        assertThatThrownBy(() -> connector(10).delete("PPTS-22"))
                .isInstanceOf(TransientConnectorException.class);
        assertThat(bodiesIssued("PATCH"))
                .as("the delete step is not attempted after a failure that says nothing about the "
                        + "entity's state; the entity is still Normal and would refuse it")
                .containsExactly("{\"state\":\"Archived\"}");
        assertThat(stub.entity("PPTS-22"))
                .as("nothing was deleted, so the retry tiers get to try again")
                .isPresent();
    }

    @Test
    void aBlipOnTheDeleteStepStaysRetryableEvenWhenTheArchiveStepWasGenuinelyRefused() {
        stub.seed("PPTS-21", T1, SferaTasksStub.ARCHIVED, Map.of("name", "left archived by a crash"));

        SferaTasksConnector connector = connector(10);
        // The archive step answers 400 "уже архивирована" — a real refusal the
        // next step is meant to resolve — and the next step then blips.
        stub.answerAfterWith(1, 503);

        assertThatThrownBy(() -> connector.delete("PPTS-21"))
                .as("rewrapping this as a plain ConnectorException would retire the deletion on a "
                        + "failure that says nothing about whether it can be done")
                .isInstanceOf(TransientConnectorException.class);
        assertThat(stub.entity("PPTS-21")).isPresent();
    }

    // --------------------------------------------------- declared absences

    /**
     * Task 5.1. sferaTasks does keep and list per-entity history; what it cannot
     * do is return a past state — reading any version answers with the entity's
     * current one (D-SF4). A replay built on that computes empty patches and
     * reports a completed migration having moved nothing, which is worse than a
     * method that throws.
     */
    @Test
    void revisionHistoryIsDeclaredAbsentAndAskingForItAnywayFailsLoudly() {
        SferaTasksConnector connector = connector(10);

        assertThat(connector.capabilities().supportsRevisions()).isFalse();
        assertThatThrownBy(() -> connector.listRevisions("PPTS-1", Optional.empty()))
                .as("an empty history would read as 'this entity never changed' (D83)")
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> connector.getAtRevision("PPTS-1", "r1"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(requestsIssued())
                .as("no history endpoint is reached for: this connector declares none, and the two "
                        + "conditional methods keep their throwing defaults")
                .isEmpty();
    }

    @Test
    void everyDeclarationMatchesWhatTheSystemWasObservedToDo() {
        var capabilities = connector(10).capabilities();

        assertThat(capabilities.supportsPartialUpdate()).isTrue();
        assertThat(capabilities.supportsDeletion())
                .as("deletion is served, through `state`, in two steps (D-SF3)")
                .isTrue();
        assertThat(capabilities.supportsIdCursorPagination())
                .as("a second sort key is ignored, `number` refuses ordering comparisons and an `id` "
                        + "filter matches nothing: there is no tiebreak to declare (D-SF6)")
                .isFalse();
        assertThat(capabilities.supportsRevisions()).isFalse();
    }

    // ---------------------------------------------------------------- utils

    private static CanonFieldChange.ResolvedValue value(String canonField, String nativeField, String written) {
        return new CanonFieldChange.ResolvedValue(
                canonField, nativeField, FieldKind.SCALAR, new TextNode(written));
    }

    /** A process link as the flow's write expression produces one: type and target. */
    private static JsonNode relation(String type, String target) {
        return MAPPER.createObjectNode().put("type", type).put("entity", target);
    }

    /** What the instance holds on a link field, by target, however it stores the element. */
    private List<String> targetsOf(String number, String field) {
        List<String> targets = new ArrayList<>();
        stub.entity(number).orElseThrow().withArray(field).forEach(element ->
                targets.add(element.isObject() ? element.path("entity").asText() : element.asText()));
        return targets;
    }

    /** Every modifying request this connector made, as method and path, oldest first. */
    private List<String> writesIssued() {
        return requestsIssued().stream()
                .filter(request -> !request.getMethod().getName().equals("GET"))
                .map(request -> request.getMethod().getName() + " " + request.getUrl())
                .toList();
    }

    /** Every path this connector read, oldest first. */
    private List<String> readsIssued() {
        return requestsIssued().stream()
                .filter(request -> request.getMethod().getName().equals("GET"))
                .map(LoggedRequest::getUrl)
                .toList();
    }

    /** A link element as a flow's write expression hands one over: parsed JSON. */
    private static JsonNode element(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private List<String> bodiesIssued(String method) {
        return requestsIssued().stream()
                .filter(request -> request.getMethod().getName().equals(method))
                .map(LoggedRequest::getBodyAsString)
                .toList();
    }

    /**
     * The requests issued, oldest first. WireMock's journal is newest-first, and
     * the order is the assertion here: deletion is two steps whose <em>order</em>
     * is what the running system requires (D-SF3).
     */
    private List<LoggedRequest> requestsIssued() {
        List<LoggedRequest> chronological = new ArrayList<>(
                wireMock.getAllServeEvents().stream().map(ServeEvent::getRequest).toList());
        java.util.Collections.reverse(chronological);
        return chronological;
    }
}
