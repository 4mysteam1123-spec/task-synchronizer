package org.tasksyncronizer.connectors.mstfs;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.ExternalApiGuard;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.Page;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.RevisionRef;
import org.tasksyncronizer.core.connector.ScopeDescriptor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Task 13.1: the same scenarios, against a <b>real</b> TFS collection.
 *
 * <p><b>This is the gate, not a formality.</b> Every other test in this module
 * is green against a wire shape written from the REST API documentation, and
 * that is a weaker claim than it looks. This repository has already measured
 * what it is worth: the first connector's suite was green in exactly this way,
 * and when it was finally run against a live instance <b>not one of twelve
 * assumptions about the wire format held</b> — with one discrepancy silently
 * losing data. Nothing here should be pointed at a production collection before
 * this test has been run against a real one and whatever it found has been
 * fixed.
 *
 * <p>Opt-in, and skipped rather than failed when the environment carries no
 * collection: a build must not need a reachable TFS (TFS-17.1).
 *
 * <pre>
 * MS_TFS_COLLECTION_URL=https://tfs.example.org/DefaultCollection \
 * MS_TFS_PAT=… \
 * MS_TFS_LIVE_TEAM_PROJECT=Contoso \
 *   ./gradlew :connectors:ms-tfs:test -PliveTfs --tests '*MsTfsLiveTest*'
 * </pre>
 *
 * <p><b>It reads and never writes.</b> Creation, update and deletion are
 * deliberately absent: a test that created work items in somebody's collection
 * to prove a point leaves them there. What a live run is for is the half that
 * cannot be checked any other way — that the shapes these fixtures serve are
 * the shapes a real collection serves — and every read path exercises that.
 * The write path's own conformance is checked on the bytes it sends, which the
 * compliance suite does without a server.
 *
 * <p>What each assertion below is really asking is "did the documentation-derived
 * fixture get this right", so a failure here is a fixture to correct (and, per
 * task 13.3, to re-record) rather than a connector to defend.
 */
@Tag("live")
class MsTfsLiveTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** The team project to read, since a collection has no lawful "everything" (D-T7). */
    private static final String TEAM_PROJECT_VARIABLE = "MS_TFS_LIVE_TEAM_PROJECT";

    /** A second team project of the same collection, for the selection scenario (TFS-20.1). */
    private static final String OTHER_TEAM_PROJECT_VARIABLE = "MS_TFS_LIVE_OTHER_TEAM_PROJECT";

    /**
     * A work item this collection lists and hydrates but refuses to read one at
     * a time — one whose team project was deleted (TFS-21.1). A clean
     * collection has none, so the scenario is skipped rather than failed.
     */
    private static final String ORPHANED_WORK_ITEM_VARIABLE = "MS_TFS_LIVE_ORPHANED_WORK_ITEM";

    private MsTfsConnector connector() {
        String collection = System.getenv(MsTfsSettings.COLLECTION_URL_VARIABLE);
        String token = System.getenv(MsTfsSettings.PAT_VARIABLE);
        assumeTrue(collection != null && !collection.isBlank() && token != null && !token.isBlank(),
                "no live TFS collection in the environment; set "
                        + MsTfsSettings.COLLECTION_URL_VARIABLE + " and " + MsTfsSettings.PAT_VARIABLE);
        return new MsTfsConnector(
                MsTfsSettings.fromEnvironment(),
                ExternalApiGuard.of(MsTfsConnector.NAME,
                        org.tasksyncronizer.core.connector.ExternalApiGuardSettings.DEFAULTS),
                25);
    }

    private ScopeDescriptor scope() {
        String teamProject = System.getenv(TEAM_PROJECT_VARIABLE);
        assumeTrue(teamProject != null && !teamProject.isBlank(),
                "set " + TEAM_PROJECT_VARIABLE + " to the team project this run may read");
        ObjectNode declared = JSON.createObjectNode().put("teamProject", teamProject);
        return ScopeDescriptor.of(declared);
    }

    @Test
    @DisplayName("TFS-22: the collection answers the access check, and its shape is what the stub serves")
    void checksAccessAgainstTheRealCollection() {
        String collection = System.getenv(MsTfsSettings.COLLECTION_URL_VARIABLE);
        String token = System.getenv(MsTfsSettings.PAT_VARIABLE);
        assumeTrue(collection != null && !collection.isBlank() && token != null && !token.isBlank(),
                "no live TFS collection in the environment");

        assertThatCode(() -> connector().checkAccess())
                .as("the credential this run was given is accepted, or nothing below means anything")
                .doesNotThrowAnyException();

        // The half that only a live collection can answer, and the reason this
        // test exists rather than the line above alone. Both the endpoint's
        // envelope and the api-version it is asked under are *transcribed* in
        // this module's README — no run ever captured either — and each fails
        // in a way nothing else here would notice. A collection answering a
        // different envelope leaves `checkAccess` reading `authenticatedUser`
        // off a body that has no such member, which is how a check meant to
        // catch an unauthenticated request comes to pass one. And the module
        // pins one api-version for every request (TFS-18.3): if this route does
        // not serve it, the answer is a 400 the classifier calls non-transient,
        // and no TFS flow activates, ever.
        //
        // Sent outside the connector for the same reason TFS-19.3's check is:
        // the assertion is about what the collection served, so it must not run
        // through the code whose assumptions are under test.
        //
        // MEASURED (2026-09-03, an onPremises collection at api-version 5.0):
        // `connectionData` refuses the module's pinned version outright —
        // `VssInvalidPreviewVersionException`, "-preview" required — where the
        // REST reference had only been transcribed as documenting the route
        // under a released version. `MsTfsWire.connectionDataUrl()` now asks
        // for it under "5.0-preview" for exactly this reason, and this
        // assertion follows the same version so it measures the collection's
        // answer to what the connector actually sends, not to the assumption
        // that turned out false.
        HttpResponse<String> answer = send(collection.replaceAll("/$", "")
                + MsTfsConnector.CONNECTION_DATA_PATH + "?api-version=" + MsTfsWire.API_VERSION + "-preview", token);

        assertThat(answer.statusCode())
                .as("the version the connector actually asks connectionData under; a 400 here is the"
                        + " failure that would refuse every activation, and it is invisible to every"
                        + " other test in this module because the stub ignores api-version")
                .isEqualTo(200);

        JsonNode body = parsed(answer.body());
        assertThat(body.path("authenticatedUser").path("id").asText(""))
                .as("the member checkAccess reads: a collection whose envelope names the caller"
                        + " elsewhere leaves the check reading an absent node on every call")
                .isNotBlank()
                .isNotEqualTo(MsTfsConnector.ANONYMOUS_IDENTITY);
        assertThat(body.hasNonNull("instanceId"))
                .as("the rest of the shape the stub serves, so a stub that drifted from the collection"
                        + " is found here rather than by a reader trusting the fixture")
                .isTrue();
    }

    private static JsonNode parsed(String body) {
        try {
            return JSON.readTree(body);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new AssertionError("the collection answered " + MsTfsConnector.CONNECTION_DATA_PATH
                    + " with a body that is not JSON", e);
        }
    }

    @Test
    @DisplayName("a listing pages in order and terminates, and its cursor resumes on a fresh connector")
    void readsPagesInOrderAndResumes() {
        MsTfsConnector connector = connector();
        ScopeDescriptor scope = scope();

        Page<ExternalEntity> first = connector.listChanged(scope, Instant.EPOCH, Optional.empty());
        assumeTrue(!first.items().isEmpty(), "the named team project holds no work items to read");

        assertThat(first.items())
                .as("ascending change time, then id — the ordering D119 rests on")
                .isSortedAccordingTo((left, right) -> {
                    int byTime = left.updatedAt().compareTo(right.updatedAt());
                    return byTime != 0 ? byTime
                            : Long.compare(Long.parseLong(left.id()), Long.parseLong(right.id()));
                });
        assertThat(first.items()).allSatisfy(entity -> {
            assertThat(entity.updatedAt()).isNotNull();
            assertThat(entity.nativePayload().has("System.Title"))
                    .as("payload keys are reference names at the top level, as the schema reports them")
                    .isTrue();
        });

        if (first.nextCursor().isPresent()) {
            // A different instance, as a restarted node would be.
            List<String> seen = new ArrayList<>(first.items().stream().map(ExternalEntity::id).toList());
            Optional<PageCursor> cursor = first.nextCursor();
            Page<ExternalEntity> second = connector().listChanged(scope, Instant.EPOCH, cursor);
            assertThat(second.items()).extracting(ExternalEntity::id)
                    .as("a resumption may repeat a record (D4) but must not start over")
                    .doesNotContainAnyElementsOf(seen.subList(0, seen.size() - 1));
        }
    }

    @Test
    @DisplayName("a work item reads back by id, and one that does not exist reads as absent")
    void readsOneWorkItemAndAnAbsentOne() {
        MsTfsConnector connector = connector();
        Page<ExternalEntity> page = connector.listChanged(scope(), Instant.EPOCH, Optional.empty());
        assumeTrue(!page.items().isEmpty(), "the named team project holds no work items to read");

        String id = page.items().get(0).id();
        assertThat(connector.get(id)).get()
                .extracting(ExternalEntity::id)
                .isEqualTo(id);
        assertThat(connector.get("2147483000"))
                .as("gone is an outcome the deletion path acts on, not a failure to retry (TFS-7.1)")
                .isEmpty();
    }

    @Test
    @DisplayName("revision history is ordered, stable, narrowable and readable as full state")
    void readsRealRevisionHistory() {
        MsTfsConnector connector = connector();
        Page<ExternalEntity> page = connector.listChanged(scope(), Instant.EPOCH, Optional.empty());
        assumeTrue(!page.items().isEmpty(), "the named team project holds no work items to read");

        String id = page.items().stream()
                .map(ExternalEntity::id)
                .filter(candidate -> connector.listRevisions(candidate, Optional.empty()).size() >= 2)
                .findFirst()
                .orElse(null);
        assumeTrue(id != null, "no work item in this page has more than one revision");

        List<RevisionRef> history = connector.listRevisions(id, Optional.empty());
        assertThat(history).isSortedAccordingTo(java.util.Comparator.comparing(RevisionRef::changedAt));
        assertThat(connector.listRevisions(id, Optional.empty()))
                .extracting(RevisionRef::revision)
                .isEqualTo(history.stream().map(RevisionRef::revision).toList());
        assertThat(connector.listRevisions(id, Optional.of(history.get(0).revision())))
                .isEqualTo(history.subList(1, history.size()));

        ExternalEntity atFirst = connector.getAtRevision(id, history.get(0).revision());
        assertThat(atFirst.nativePayload().has("System.Title"))
                .as("a revision is a state in get's shape, read by the flow's ordinary expressions")
                .isTrue();
        assertThat(atFirst.nativePayload().path("System.ChangedDate").asText())
                .as("that revision's own change date, unresolved, as an ordinary native field (D85)")
                .isNotBlank();
        assertThatCode(() -> connector.getAtRevision(id, "999999"))
                .as("a revision TFS does not hold must raise, never substitute a surviving one")
                .isInstanceOf(ConnectorException.class);
    }

    @Test
    @DisplayName("TFS-19.3: the collection refuses an api-version above its own ceiling, and names one")
    void refusesAnApiVersionAboveItsCeiling() {
        String collection = System.getenv(MsTfsSettings.COLLECTION_URL_VARIABLE);
        String token = System.getenv(MsTfsSettings.PAT_VARIABLE);
        assumeTrue(collection != null && !collection.isBlank() && token != null && !token.isBlank(),
                "no live TFS collection in the environment");

        // Sent outside the connector on purpose: the connector pins its own
        // api-version (TFS-18.3), and what is being checked here is the
        // collection's answer to a version above its ceiling — the measured
        // reason the library's typed builders, which pin a far higher one, are
        // inoperable against this server (D-T21).
        HttpResponse<String> answer = send(collection.replaceAll("/$", "")
                + "/_apis/wit/fields?api-version=7.2-preview.2", token);

        assertThat(answer.statusCode())
                .as("a refusal, not a silent downgrade to something the server does support")
                .isEqualTo(400);
        assertThat(answer.body())
                .as("the error type, which is structure; which ceiling it names is a value and this"
                        + " deliberately does not assert on it (D-T16)")
                .contains("VssVersionOutOfRangeException");
        assertThat(answer.body())
                .as("and it does name one, so the module's pinned version can be checked against it")
                .containsPattern("\\d+\\.\\d+");
    }

    @Test
    @DisplayName("TFS-20.1: a selection naming one team project returns no other project's work items")
    void aSelectionReturnsOnlyItsOwnTeamProject() {
        String teamProject = System.getenv(TEAM_PROJECT_VARIABLE);
        assumeTrue(teamProject != null && !teamProject.isBlank(), "set " + TEAM_PROJECT_VARIABLE);
        String other = System.getenv(OTHER_TEAM_PROJECT_VARIABLE);
        assumeTrue(other != null && !other.isBlank(),
                "set " + OTHER_TEAM_PROJECT_VARIABLE + " to a second team project of this collection");

        Page<ExternalEntity> page = connector().listChanged(scope(), Instant.EPOCH, Optional.empty());
        assumeTrue(!page.items().isEmpty(), "the named team project holds no work items to read");

        // The one place this suite compares a field against a string, and the
        // string is the test's own input rather than anything the collection's
        // process template decides — which is what TFS-20 is about: the request
        // path does not narrow the query, so if the predicate were dropped this
        // page would carry the other project's work items and nothing would
        // raise.
        assertThat(page.items()).allSatisfy(entity -> assertThat(
                entity.nativePayload().path("System.TeamProject").asText())
                .isEqualTo(teamProject));
        assertThat(page.items()).noneSatisfy(entity -> assertThat(
                entity.nativePayload().path("System.TeamProject").asText()).isEqualTo(other));
    }

    @Test
    @DisplayName("TFS-21.1: a work item the collection will not read one at a time raises, and does not read as absent")
    void aWorkItemThatRefusesASingleReadIsAFailure() {
        String orphaned = System.getenv(ORPHANED_WORK_ITEM_VARIABLE);
        assumeTrue(orphaned != null && !orphaned.isBlank(),
                "set " + ORPHANED_WORK_ITEM_VARIABLE + " to a work item whose team project was deleted;"
                        + " a clean collection has none, so this scenario cannot be manufactured");

        // The other half — that this work item does come back in a listing and
        // in a batch read — is what the recorded set shows; a flow's selection
        // names a live team project, so no scope this connector accepts can
        // enumerate it here.
        assertThatCode(() -> connector().get(orphaned))
                .as("reading it as absent would report the deletion of a record that is still there,"
                        + " and this platform carries a deletion to the other side of the flow")
                .isInstanceOf(ConnectorException.class);
    }

    private static HttpResponse<String> send(String url, String token) {
        // Basic with an empty user name is the one scheme a PAT is accepted
        // under here: the collection offers Bearer, Basic and NTLM, Bearer does
        // not take a PAT, and NTLM is beyond both the library and the JDK client.
        String basic = Base64.getEncoder()
                .encodeToString((":" + token).getBytes(StandardCharsets.UTF_8));
        try {
            return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build()
                    .send(HttpRequest.newBuilder(URI.create(url))
                            .header("Authorization", "Basic " + basic)
                            .header("Accept", "application/json")
                            .timeout(Duration.ofSeconds(30))
                            .GET().build(),
                            HttpResponse.BodyHandlers.ofString());
        } catch (java.io.IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("could not reach the collection at " + url, e);
        }
    }

    @Test
    @DisplayName("an unusable scope is refused by the collection's own answer, not widened")
    void refusesAScopeItCannotApply() {
        MsTfsConnector connector = connector();
        ScopeDescriptor unknownProject = ScopeDescriptor.of(
                JSON.createObjectNode().put("teamProject", "no-such-team-project-" + System.nanoTime()));

        // Some collections answer an unknown project with an empty result,
        // others with TF200016 or a 404. Both are acceptable; reading a
        // *different* project's work items is not — and an assertion that
        // allowed only the first would fail this gate on a correct connector
        // against the more common of the two.
        try {
            Page<ExternalEntity> page =
                    connector.listChanged(unknownProject, Instant.EPOCH, Optional.empty());
            assertThat(page.items())
                    .as("a project this collection does not have selects no work item at all")
                    .isEmpty();
        } catch (ConnectorException refused) {
            assertThat(refused).as("the collection's own refusal is the other acceptable answer")
                    .isNotNull();
        }
    }
}
