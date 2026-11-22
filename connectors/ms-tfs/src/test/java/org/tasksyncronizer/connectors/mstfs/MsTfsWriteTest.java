package org.tasksyncronizer.connectors.mstfs;

import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.CanonFieldChange;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.CreateRefusedException;
import org.tasksyncronizer.core.connector.EntityDraft;
import org.tasksyncronizer.core.connector.EntityPatch;
import org.tasksyncronizer.core.connector.FieldKind;
import org.tasksyncronizer.core.connector.TransientConnectorException;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Task 7: writing — a JSON Patch document, addressed by the native name the
 * change carried, routed by its kind, and never preceded by a read (TFS-8,
 * TFS-9, TFS-10).
 */
class MsTfsWriteTest extends MsTfsTestBase {

    private static final Instant NOON = Instant.parse("2026-08-20T12:00:00Z");

    // ---------------------------------------------------------------- create

    @Test
    @DisplayName("TFS-8.1: creation returns the id TFS assigned")
    void createReturnsTheAssignedId() {
        String id = connector(10).create(draft(
                value("work_item_type", MsTfsConnector.WORK_ITEM_TYPE_FIELD, "Bug"),
                value("team_project", MsTfsConnector.TEAM_PROJECT_FIELD, PROJECT),
                value("title", "System.Title", "a created bug")));

        assertThat(tfs.item(Integer.parseInt(id))).get()
                .extracting(item -> item.path("System.Title").asText())
                .isEqualTo("a created bug");
    }

    @Test
    @DisplayName("TFS-8: the type and the team project address the path and are not sent as field operations")
    void theTypeAndProjectAddressThePath() {
        connector(10).create(draft(
                value("work_item_type", MsTfsConnector.WORK_ITEM_TYPE_FIELD, "Bug"),
                value("team_project", MsTfsConnector.TEAM_PROJECT_FIELD, PROJECT),
                value("title", "System.Title", "a created bug")));

        LoggedRequest creation = requests().stream()
                .filter(request -> request.getMethod().getName().equals("POST"))
                .findFirst().orElseThrow();
        assertThat(creation.getUrl()).contains("/Contoso/_apis/wit/workitems/$Bug");
        assertThat(creation.getBodyAsString())
                .as("TFS computes both from the path and refuses a write to either, so sending them"
                        + " again as field operations would fail every creation")
                .doesNotContain(MsTfsConnector.WORK_ITEM_TYPE_FIELD)
                .doesNotContain(MsTfsConnector.TEAM_PROJECT_FIELD);
    }

    @Test
    @DisplayName("TFS-8.2: a draft resolving no work item type raises, naming the field, and reaches no server")
    void aDraftWithoutATypeRaises() {
        var connector = connector(10);
        wireMock.resetRequests();

        assertThatThrownBy(() -> connector.create(draft(
                value("team_project", MsTfsConnector.TEAM_PROJECT_FIELD, PROJECT),
                value("title", "System.Title", "no type"))))
                .as("nothing went out, and saying so is this connector's: unnamed, the core reads the"
                        + " failure as a work item that may exist (TFS-24, CONN-26.2)")
                .isInstanceOf(CreateRefusedException.class)
                .hasMessageContaining(MsTfsConnector.WORK_ITEM_TYPE_FIELD);

        assertThat(wireMock.getAllServeEvents())
                .as("neither the selection label nor a default of the connector's goes on the wire")
                .isEmpty();
    }

    @Test
    @DisplayName("TFS-8.2: a draft resolving no team project raises, naming the field")
    void aDraftWithoutATeamProjectRaises() {
        var connector = connector(10);

        assertThatThrownBy(() -> connector.create(draft(
                value("work_item_type", MsTfsConnector.WORK_ITEM_TYPE_FIELD, "Bug"),
                value("title", "System.Title", "no project"))))
                .isInstanceOf(CreateRefusedException.class)
                .hasMessageContaining(MsTfsConnector.TEAM_PROJECT_FIELD);
    }

    @Test
    @DisplayName("TFS-8.3: a creation TFS refuses by its own rules is non-transient and names the invalid field")
    void aRefusedCreationIsNonTransient() {
        var connector = connector(10);

        assertThatThrownBy(() -> connector.create(draft(
                value("work_item_type", MsTfsConnector.WORK_ITEM_TYPE_FIELD, "Bug"),
                value("team_project", MsTfsConnector.TEAM_PROJECT_FIELD, PROJECT),
                value("priority", "Microsoft.VSTS.Common.Priority", "2"))))
                .as("TFS did not take it and wrote nothing (TFS-24)")
                .isInstanceOf(CreateRefusedException.class)
                .isNotInstanceOf(TransientConnectorException.class)
                .as("during a revision replay this message is the only report of why history stopped")
                .hasMessageContaining("System.Title");
    }

    @Test
    @DisplayName("TFS-8: a creation TFS answers without a usable id raises rather than returning")
    void aCreationWithoutAnIdRaises() {
        var connector = connector(10);
        tfs.omitIdOnNextCreate();

        assertThatThrownBy(() -> connector.create(draft(
                value("work_item_type", MsTfsConnector.WORK_ITEM_TYPE_FIELD, "Bug"),
                value("team_project", MsTfsConnector.TEAM_PROJECT_FIELD, PROJECT),
                value("title", "System.Title", "unrecordable"))))
                .isInstanceOf(ConnectorException.class)
                .as("TFS took this one, so the work item may well be there (CONN-26.3)")
                .isNotInstanceOf(CreateRefusedException.class)
                .hasMessageContaining("cannot be recorded onto its pair");
    }

    @Test
    @DisplayName("TFS-24.3: a draft with nothing to send besides the type and project is refused before the wire")
    void aDraftWithNothingToSendIsRefusedBeforeTheWire() {
        var connector = connector(10);
        wireMock.resetRequests();

        assertThatThrownBy(() -> connector.create(draft(
                value("work_item_type", MsTfsConnector.WORK_ITEM_TYPE_FIELD, "Bug"),
                value("team_project", MsTfsConnector.TEAM_PROJECT_FIELD, PROJECT))))
                .isInstanceOf(CreateRefusedException.class);
        assertThat(wireMock.getAllServeEvents()).isEmpty();
    }

    // ---------------------------------------------------------------- update

    @Test
    @DisplayName("TFS-9.1: a one-field patch puts only that field on the wire, as a patch and not a rewrite")
    void aOneFieldPatchCarriesOnlyThatField() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of(
                "System.Title", "before", "System.State", "New", "Microsoft.VSTS.Common.Priority", 3));
        var connector = connector(10);
        wireMock.resetRequests();

        connector.update(String.valueOf(id), new EntityPatch(List.of(
                value("title", "System.Title", "after"))));

        LoggedRequest write = onlyWrite();
        assertThat(write.getMethod().getName()).isEqualTo("PATCH");
        assertThat(write.getBodyAsString())
                .isEqualTo("[{\"op\":\"add\",\"path\":\"/fields/System.Title\",\"value\":\"after\"}]");
        assertThat(tfs.item(id)).get()
                .extracting(item -> item.path("Microsoft.VSTS.Common.Priority").asInt())
                .as("a field outside the patch is neither invented nor overwritten")
                .isEqualTo(3);
    }

    @Test
    @DisplayName("TFS-9.2: a field patch issues no read of the work item first")
    void aFieldPatchReadsNothing() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "before"));
        var connector = connector(10);
        wireMock.resetRequests();

        connector.update(String.valueOf(id), new EntityPatch(List.of(
                value("title", "System.Title", "after"))));

        assertThat(requests()).extracting(request -> request.getMethod().getName())
                .as("supportsPartialUpdate: true is a promise that update needs no current state")
                .doesNotContain("GET");
    }

    @Test
    @DisplayName("TFS-9.3: one canonical field arriving under two reference names is written under both")
    void doesNotSettleOnTheFirstReferenceNameItSaw() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));
        var connector = connector(10);

        connector.update(String.valueOf(id), new EntityPatch(List.of(
                value("due_date", "Microsoft.VSTS.Scheduling.FinishDate", "2026-09-01T00:00:00Z"))));
        wireMock.resetRequests();
        connector.update(String.valueOf(id), new EntityPatch(List.of(
                value("due_date", "Microsoft.VSTS.Scheduling.TargetDate", "2026-10-01T00:00:00Z"))));

        assertThat(onlyWrite().getBodyAsString())
                .as("in TFS one concept living in different fields on different work item types is the"
                        + " norm, so 'the reference name of this canonical field' is not a fact to remember")
                .contains("/fields/Microsoft.VSTS.Scheduling.TargetDate")
                .doesNotContain("FinishDate");
        assertThat(tfs.item(id)).get().satisfies(item -> {
            assertThat(item.path("Microsoft.VSTS.Scheduling.FinishDate").asText())
                    .isEqualTo("2026-09-01T00:00:00Z");
            assertThat(item.path("Microsoft.VSTS.Scheduling.TargetDate").asText())
                    .isEqualTo("2026-10-01T00:00:00Z");
        });
    }

    @Test
    @DisplayName("TFS-9.4: where a change lands is decided by its kind, and the write path reads no schema")
    void routingIsByKind() {
        int target = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "the target"));
        int id = tfs.seed(PROJECT, "Bug", NOON.plusSeconds(1), Map.of("System.Title", "the source"));
        var connector = connector(10);
        wireMock.resetRequests();

        connector.update(String.valueOf(id), new EntityPatch(List.of(
                new CanonFieldChange.ResolvedValue("parent", "System.LinkTypes.Hierarchy-Reverse",
                        FieldKind.LINK, new TextNode(String.valueOf(target))),
                value("title", "System.Title", "renamed"))));

        List<String> bodies = requests().stream()
                .filter(request -> request.getMethod().getName().equals("PATCH"))
                .map(LoggedRequest::getBodyAsString)
                .toList();
        assertThat(bodies).anySatisfy(body -> assertThat(body)
                .contains("\"path\":\"/relations/-\"")
                .contains("System.LinkTypes.Hierarchy-Reverse"));
        assertThat(bodies).anySatisfy(body -> assertThat(body).contains("/fields/System.Title"));
        assertThat(requests()).extracting(request -> request.getMethod().getName())
                .as("consulting the schema in the write path would be a GET, which is what the"
                        + " no-read-before-write promise counts as broken")
                .doesNotContain("GET");
    }

    // ----------------------------------------------------------------- links

    @Test
    @DisplayName("TFS-10.1: a many-link change adds one target and removes another, naming both")
    void aLinkSetChangeAddsAndRemoves() {
        int kept = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "kept"));
        int dropped = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "dropped"));
        int added = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "added"));
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "the source"));
        tfs.link(id, "System.LinkTypes.Related", kept);
        tfs.link(id, "System.LinkTypes.Related", dropped);
        var connector = connector(10);
        wireMock.resetRequests();

        connector.update(String.valueOf(id), new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange("related", "System.LinkTypes.Related",
                        List.of(new TextNode(String.valueOf(added))),
                        List.of(new TextNode(String.valueOf(dropped)))))));

        assertThat(tfs.relationsOf(id)).extracting(relation -> relation.path("url").asText())
                .anySatisfy(url -> assertThat(url).endsWith("/" + kept))
                .anySatisfy(url -> assertThat(url).endsWith("/" + added))
                .noneSatisfy(url -> assertThat(url).endsWith("/" + dropped));
        assertThat(onlyWrite().getBodyAsString())
                .as("a partial write names what it removes; there is nothing else in the request that"
                        + " could say it (D117)")
                .contains("\"op\":\"test\"")
                .contains("/" + dropped);
    }

    @Test
    @DisplayName("TFS-10: the current relations are read only when a removal needs a position")
    void relationsAreReadOnlyForARemoval() {
        int target = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "the target"));
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "the source"));
        var connector = connector(10);
        wireMock.resetRequests();

        connector.update(String.valueOf(id), new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange("related", "System.LinkTypes.Related",
                        List.of(new TextNode(String.valueOf(target))), List.of()))));

        assertThat(requests()).extracting(request -> request.getMethod().getName())
                .as("an addition needs no position, so it needs no read")
                .doesNotContain("GET");
    }

    @Test
    @DisplayName("TFS-16.1: the relations read for a removal do not survive the call")
    void readRelationsAreNotCachedBetweenCalls() {
        int first = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "first"));
        int second = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "second"));
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "the source"));
        tfs.link(id, "System.LinkTypes.Related", first);
        tfs.link(id, "System.LinkTypes.Related", second);
        var connector = connector(10);

        connector.update(String.valueOf(id), new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange("related", "System.LinkTypes.Related",
                        List.of(), List.of(new TextNode(String.valueOf(first)))))));
        // The second removal's position is 0 now, not 1: a cached read would
        // remove at the position the first call saw and drop nothing at all.
        connector.update(String.valueOf(id), new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange("related", "System.LinkTypes.Related",
                        List.of(), List.of(new TextNode(String.valueOf(second)))))));

        assertThat(tfs.relationsOf(id)).isEmpty();
    }

    @Test
    @DisplayName("TFS-10.2: a position that shifted between the read and the write fails the whole document")
    void aShiftedPositionFailsRatherThanRemovingTheWrongLink() {
        int first = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "first"));
        int second = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "second"));
        int third = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "third"));
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "the source"));
        tfs.link(id, "System.LinkTypes.Related", first);
        tfs.link(id, "System.LinkTypes.Related", second);
        tfs.link(id, "System.LinkTypes.Related", third);
        var connector = connector(10);

        // Somebody else drops the first relation between this connector's read
        // of the positions and its write, so position 0 — the one the write is
        // about to address — now holds `second` instead of `first`. In range,
        // and the wrong link: exactly what the test operation is there for.
        tfs.beforeNextWrite(() -> tfs.unlink(id, 0));

        assertThatThrownBy(() -> connector.update(String.valueOf(id), new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange("related", "System.LinkTypes.Related",
                        List.of(), List.of(new TextNode(String.valueOf(first))))))))
                .isInstanceOf(ConnectorException.class)
                .hasMessageContaining("test");

        assertThat(tfs.relationsOf(id))
                .as("no relation is removed at all: the server refuses the document whole, rather than"
                        + " dropping whatever had moved into that position")
                .extracting(relation -> relation.path("url").asText())
                .anySatisfy(url -> assertThat(url).endsWith("/" + second))
                .anySatisfy(url -> assertThat(url).endsWith("/" + third));
    }

    @Test
    @DisplayName("TFS-10.3: creation carries no links, because the core attaches them in a later phase")
    void creationCarriesNoLinks() {
        var connector = connector(10);

        String id = connector.create(draft(
                value("work_item_type", MsTfsConnector.WORK_ITEM_TYPE_FIELD, "Bug"),
                value("team_project", MsTfsConnector.TEAM_PROJECT_FIELD, PROJECT),
                value("title", "System.Title", "no links at creation")));

        assertThat(tfs.relationsOf(Integer.parseInt(id))).isEmpty();
        assertThat(requests()).extracting(LoggedRequest::getBodyAsString)
                .allSatisfy(body -> assertThat(body).doesNotContain("/relations"));
    }

    @Test
    @DisplayName("TFS-10.3: a link value in a draft is left out of the creation rather than laid out as a field")
    void creationRoutesByKindRatherThanTrustingTheDraft() {
        var connector = connector(10);

        String id = connector.create(draft(
                value("work_item_type", MsTfsConnector.WORK_ITEM_TYPE_FIELD, "Bug"),
                value("team_project", MsTfsConnector.TEAM_PROJECT_FIELD, PROJECT),
                value("title", "System.Title", "created with a link in the draft"),
                new CanonFieldChange.ResolvedValue("parent", "System.LinkTypes.Hierarchy-Reverse",
                        FieldKind.LINK, new TextNode("101"))));

        assertThat(tfs.relationsOf(Integer.parseInt(id)))
                .as("the core creates without links and a later phase attaches them (D29, D31)")
                .isEmpty();
        assertThat(requests()).extracting(LoggedRequest::getBodyAsString)
                .as("TFS has no /fields/<link type>; one link laid out as a field operation is refused,"
                        + " and the refusal takes the whole creation with it")
                .allSatisfy(body -> assertThat(body).doesNotContain("System.LinkTypes.Hierarchy-Reverse"));
    }

    @Test
    @DisplayName("TFS-9: a patch of three fields is one document, so a rule refusal leaves nothing half-written")
    void thePatchIsOneDocument() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "before"));
        var connector = connector(10);
        wireMock.resetRequests();

        connector.update(String.valueOf(id), new EntityPatch(List.of(
                value("title", "System.Title", "after"),
                value("state", "System.State", "Active"),
                value("priority", "Microsoft.VSTS.Common.Priority", "1"))));

        assertThat(requests()).extracting(request -> request.getMethod().getName())
                .as("the API takes one document and applies it atomically; one request per field"
                        + " leaves the work item half-written when the second is refused, and adds a"
                        + " revision per field to the one connector that serves its history back")
                .containsExactly("PATCH");
        assertThat(tfs.revisionCount(id))
                .as("one write, one revision")
                .isEqualTo(2);
    }

    @Test
    @DisplayName("D4: re-applying a link removal that already happened sends nothing and does not fail")
    void aRemovalAlreadyAppliedIsANoOp() {
        int dropped = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "dropped"));
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "the source"));
        var connector = connector(10);
        EntityPatch removal = new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange("related", "System.LinkTypes.Related",
                        List.of(), List.of(new TextNode(String.valueOf(dropped))))));
        tfs.link(id, "System.LinkTypes.Related", dropped);
        connector.update(String.valueOf(id), removal);
        wireMock.resetRequests();

        connector.update(String.valueOf(id), removal);

        assertThat(requests()).extracting(request -> request.getMethod().getName())
                .as("an empty JSON Patch document is a 400, so a retry whose postcondition already"
                        + " holds would fail for good — which is the case D4 exists for")
                .doesNotContain("PATCH");
        assertThat(tfs.relationsOf(id)).isEmpty();
    }

    @Test
    @DisplayName("a cleared cardinality-one link removes the relation rather than adding one named 'null'")
    void clearingALinkRemovesIt() {
        int target = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "the target"));
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "the source"));
        tfs.link(id, "System.LinkTypes.Hierarchy-Reverse", target);
        var connector = connector(10);

        connector.update(String.valueOf(id), new EntityPatch(List.of(
                new CanonFieldChange.ResolvedValue("parent", "System.LinkTypes.Hierarchy-Reverse",
                        FieldKind.LINK, NullNode.getInstance()))));

        assertThat(tfs.relationsOf(id))
                .as("a JSON null is a cleared field, not a target called \"null\": laid out as an"
                        + " addition it leaves the link in place and adds a junk relation beside it")
                .isEmpty();
    }

    @Test
    @DisplayName("an attachment reference is addressed as an attachment, not as a work item")
    void anAttachmentReferenceNamesTheAttachmentResource() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "the source"));
        var connector = connector(10);

        connector.update(String.valueOf(id), new EntityPatch(List.of(
                new CanonFieldChange.ResolvedValue("attachment", "System.Attachments",
                        FieldKind.ATTACHMENT_REF, new TextNode("attachment-7")))));

        assertThat(tfs.relationsOf(id)).singleElement()
                .extracting(relation -> relation.path("url").asText())
                .as("built under /workItems/ it names a work item that does not exist, and"
                        + " listAttachments would afterwards read the id back out of that path")
                .isEqualTo(wireMock.baseUrl() + "/_apis/wit/attachments/attachment-7");
    }

    // ------------------------------------------------------------------ tools

    private static EntityDraft draft(CanonFieldChange.ResolvedValue... values) {
        return new EntityDraft("issue", List.of(values));
    }

    private static CanonFieldChange.ResolvedValue value(
            String canonField, String nativeField, String nativeValue) {
        return new CanonFieldChange.ResolvedValue(
                canonField, nativeField, FieldKind.SCALAR, new TextNode(nativeValue));
    }

    private List<LoggedRequest> requests() {
        return wireMock.getAllServeEvents().stream()
                .map(event -> (LoggedRequest) event.getRequest())
                .toList();
    }

    private LoggedRequest onlyWrite() {
        List<LoggedRequest> writes = requests().stream()
                .filter(request -> !request.getMethod().getName().equals("GET"))
                .toList();
        assertThat(writes).hasSize(1);
        return writes.get(0);
    }
}
