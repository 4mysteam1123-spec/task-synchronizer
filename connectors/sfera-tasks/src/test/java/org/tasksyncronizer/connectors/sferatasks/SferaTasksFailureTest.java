package org.tasksyncronizer.connectors.sferatasks;

import com.fasterxml.jackson.databind.node.TextNode;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.CanonFieldChange;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.EntityPatch;
import org.tasksyncronizer.core.connector.ExternalApiGuard;
import org.tasksyncronizer.core.connector.ExternalApiGuardSettings;
import org.tasksyncronizer.core.connector.FieldKind;
import org.tasksyncronizer.core.connector.FieldRefusedException;
import org.tasksyncronizer.core.connector.RateLimitedException;
import org.tasksyncronizer.core.connector.CredentialRefusedException;
import org.tasksyncronizer.core.connector.PermissionDeniedException;
import org.tasksyncronizer.core.connector.TargetMissingException;
import org.tasksyncronizer.core.connector.TransientConnectorException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Task 3.4: classifying failures honestly, because the two retry tiers key on it
 * (D19, D35).
 *
 * <p>A connector that wraps everything as transient turns a revoked token into
 * an endless stream of pointless calls; one that wraps nothing as transient
 * gives up on a rate limit that would have cleared in a second.
 */
class SferaTasksFailureTest extends SferaTasksTestBase {

    private static final Instant T1 = Instant.parse("2026-08-19T10:00:01Z");

    @Test
    void aRateLimitResponseIsTransientSoTheRetryTiersRescheduleTheWork() {
        stub.answerNextWith(429);

        assertThatThrownBy(() -> connector(10).checkAccess())
                .isInstanceOf(TransientConnectorException.class);
    }

    @Test
    void aServerErrorIsTransient() {
        stub.answerNextWith(503);

        assertThatThrownBy(() -> connector(10).checkAccess())
                .isInstanceOf(TransientConnectorException.class);
    }

    @Test
    void aRequestRejectedOnItsMeritsIsNotRetriedForever() {
        stub.seed("PPTS-1", T1, Map.of("name", "a task"));
        stub.answerNextWith(400);

        assertThatThrownBy(() -> connector(10).update("PPTS-1", new EntityPatch(List.of(
                new CanonFieldChange.ResolvedValue("title", "name", FieldKind.SCALAR, new TextNode("x"))))))
                .as("a 400 fails identically on the next attempt; retrying it burns the rate budget and "
                        + "reports nothing")
                .isInstanceOf(ConnectorException.class)
                .isNotInstanceOf(TransientConnectorException.class);
    }

    /**
     * #90. sferaTasks refuses a field its entity type is not bound to with a
     * {@code 400} that names it (recorded as {@code write/patch-unknown-field-400.json}).
     * Left unclassified, the refusal passes the applying half's boundary
     * (APL-9), raises no incident at all, and fails the whole poll tick — every
     * tick, for every record of the flow. Named, it is filed against the pair
     * and the cycle goes on.
     */
    @Test
    void aScalarWriteToAFieldTheTypeIsNotBoundToIsARefusalOfThatField() {
        stub.seed("PPTS-1", T1, Map.of("name", "a task"));

        assertThatThrownBy(() -> connector(10).update("PPTS-1", new EntityPatch(List.of(
                new CanonFieldChange.ResolvedValue("startDate", "garbageField", FieldKind.SCALAR,
                        new TextNode("2026-09-25"))))))
                .isInstanceOf(FieldRefusedException.class)
                .satisfies(e -> assertThat(((FieldRefusedException) e).nativeField())
                        .as("the field sferaTasks named, which is the one the mapping wrote")
                        .isEqualTo("garbageField"))
                .hasMessageContaining("не привязано");
    }

    /**
     * The other half: a {@code 400} that names no field stays an ordinary
     * refusal. A value refused on its merits is not a missing field, and an
     * incident naming a field sends the analyst to edit a mapping that was right.
     */
    @Test
    void aRefusalThatNamesNoFieldIsNotClassifiedAsOne() {
        stub.seed("PPTS-1", T1, Map.of("name", "a task"));
        stub.answerNextWith(400);

        assertThatThrownBy(() -> connector(10).update("PPTS-1", new EntityPatch(List.of(
                new CanonFieldChange.ResolvedValue("title", "name", FieldKind.SCALAR, new TextNode("x"))))))
                .isInstanceOf(ConnectorException.class)
                .isNotInstanceOf(FieldRefusedException.class);
    }

    @Test
    void aNotFoundOnAWriteIsNotTransientEither() {
        assertThatThrownBy(() -> connector(10).update("PPTS-gone", new EntityPatch(List.of(
                new CanonFieldChange.ResolvedValue("title", "name", FieldKind.SCALAR, new TextNode("x"))))))
                .isInstanceOf(ConnectorException.class)
                .isNotInstanceOf(TransientConnectorException.class);
    }

    /**
     * SFERA-22.5. sferaTasks words a link refusal about the link — «Такая связь
     * уже существует», «Тип связи не существует» — and never about the field it
     * was written to, so the refusal would otherwise reach the core naming no
     * field at all. Swallowed instead, it would report links as carried that
     * were never written, and they would stay unwritten for ever.
     */
    @Test
    void aRefusedLinkWriteTravelsUpAsAFailureNamingTheField() {
        stub.seed("PPTS-1", T1, Map.of("name", "a task"));
        stub.answerAfterWith(1, 400); // the read goes through; the write is refused

        assertThatThrownBy(() -> connector(10).update("PPTS-1", new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange(
                        "child_tasks", "children", List.of(new TextNode("PPTS-9")), List.of())))))
                .isInstanceOf(ConnectorException.class)
                .isNotInstanceOf(TransientConnectorException.class)
                .hasMessageContaining("children");
    }

    /**
     * Task 4.2. The link path changed shape; it did not change how a failure is
     * classified. Naming the field must not turn a blip, a rate limit or a
     * credential refusal into an ordinary permanent failure — each carries a
     * meaning the core acts on (SFERA-11, CONN-21).
     */
    @Test
    void namingTheFieldLeavesEveryClassifiedFailureOnTheLinkPathExactlyAsItWas() {
        record Case(int status, Class<? extends Throwable> expected) { }
        for (Case one : List.of(
                new Case(503, TransientConnectorException.class),
                new Case(429, RateLimitedException.class),
                new Case(401, CredentialRefusedException.class),
                new Case(403, PermissionDeniedException.class))) {

            stub.seed("PPTS-1", T1, Map.of("name", "a task"));
            stub.answerAfterWith(1, one.status());

            assertThatThrownBy(() -> connector(10).update("PPTS-1", new EntityPatch(List.of(
                    new CanonFieldChange.LinkSetChange(
                            "child_tasks", "children", List.of(new TextNode("PPTS-9")), List.of())))))
                    .as("a %d on a link write is classified exactly as it is anywhere else", one.status())
                    .isInstanceOf(one.expected());
        }
    }

    /**
     * CONN-23 on the link path. {@code exchange} names an absent target after
     * the path's <b>last segment</b>, and a link read ends in the field's name
     * — so an unguarded 404 here signals that a record called {@code children}
     * is missing, which no reader of CONN-23 can reconcile: the core turns that
     * signal into one addressed reconciliation of the pair it names.
     */
    @Test
    void aLinkReadOfAMissingEntityNamesTheEntityAndNeverTheField() {
        assertThatThrownBy(() -> connector(10).update("PPTS-gone", new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange(
                        "child_tasks", "children", List.of(new TextNode("PPTS-9")), List.of())))))
                .isInstanceOf(TargetMissingException.class)
                .satisfies(e -> assertThat(((TargetMissingException) e).id())
                        .as("the pair the core would reconcile is the record's, not a record named "
                                + "after the field")
                        .isEqualTo("PPTS-gone"));
    }

    /**
     * The other 404 a link read can get, and the one an unguarded rename walks
     * straight past. The path it addresses carries a <b>name out of the flow's
     * document</b> — the one value on it written by hand — so a 404 there says
     * as much about the name as about the record. Read as «the record is gone»
     * it puts a healthy pair on an addressed reconciliation (CONN-23, DEL-8) on
     * every tick, for ever, and nothing can close it: the record is there, the
     * reconciliation confirms it, and the next tick starts again.
     *
     * <p>Told apart by the one read that settles it without assuming anything
     * about what this system answers for a name it does not have — if the
     * record answers, the record is not missing. What is left names the field,
     * which is what an operator has to correct, and is classified so the core
     * files it against the <b>pair</b> rather than against the flow (OPS-3).
     */
    @Test
    void aRefusedLinkSubresourceOnARecordThatIsThereNamesTheFieldAndNotTheRecord() {
        stub.seed("PPTS-1", T1, Map.of("name", "a task"));
        stub.answerNextWith(404); // the subresource read; the record itself still answers

        assertThatThrownBy(() -> connector(10).update("PPTS-1", new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange(
                        "child_tasks", "children", List.of(new TextNode("PPTS-9")), List.of())))))
                .as("a signal the core acts on is not manufactured out of an ambiguity")
                .isInstanceOf(FieldRefusedException.class)
                .satisfies(e -> assertThat(((FieldRefusedException) e).nativeField())
                        .as("the field is what an operator corrects; the record needs nothing")
                        .isEqualTo("children"));
    }

    /**
     * And the classification survives the boundary that names the field.
     * {@code FieldRefusedException} is a {@code ConnectorException} and not a
     * {@code TransientConnectorException}, so a boundary that wrapped
     * everything but a list of the classified refusals would turn this one into
     * an ordinary permanent failure — filed at the level of the <b>flow</b>
     * with {@code pairId == null} (OPS-3), and at a declared threshold stopping
     * the whole flow over one field of one record (OPS-11.3).
     */
    @Test
    void aClassifiedRefusalIsNotWrappedByTheBoundaryThatNamesTheLinkField() {
        stub.seed("PPTS-1", T1, Map.of("name", "a task"));
        stub.answerNextWith(404);

        assertThatThrownBy(() -> connector(10).update("PPTS-1", new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange(
                        "child_tasks", "children", List.of(new TextNode("PPTS-9")), List.of())))))
                .as("wrapped, it reaches the core as a refusal nobody classified")
                .isNotInstanceOf(TargetMissingException.class)
                .hasFieldOrPropertyWithValue("nativeField", "children");
    }

    /**
     * An unclassified refusal <b>of the read</b> still names the field: the read
     * is part of carrying that field and not a step beside it. Named nowhere,
     * the refusal reaches the core saying only that a request returned 400.
     */
    @Test
    void anUnclassifiedRefusalOfTheLinkReadStillNamesTheField() {
        stub.seed("PPTS-1", T1, Map.of("name", "a task"));
        stub.answerNextWith(400);

        assertThatThrownBy(() -> connector(10).update("PPTS-1", new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange(
                        "child_tasks", "children", List.of(new TextNode("PPTS-9")), List.of())))))
                .isInstanceOf(ConnectorException.class)
                .as("named as the link field it is, and not merely present in a path the message "
                        + "happens to quote")
                .hasMessageContaining("link field 'children'");
    }

    /**
     * The body sferaTasks takes is a list it <b>appends</b>, so a repeat of the
     * request is a second link — for {@code children}, which tolerates a
     * repeat, a duplicate the removal path then takes off one at a time; for
     * {@code relations}, which refuses one, a permanent refusal over a write
     * that in fact went through. The {@code {add, remove}} body this replaced
     * had set semantics and survived a blind repeat; this one does not, so it
     * goes through the call that makes one attempt (CMT-9) and is settled by
     * the read the next tick makes anyway.
     */
    @Test
    void aLinkAppendIsMadeOnceBecauseARepeatOfItIsASecondLink() {
        stub.seed("PPTS-1", T1, Map.of("name", "a task"));
        stub.answerAfterWith(1, 503); // the read goes through; the append's answer is lost

        SferaTasksConnector retrying = new SferaTasksConnector(
                settings(),
                ExternalApiGuard.of("sfera-tasks-test", ExternalApiGuardSettings.builder()
                        .maxAttempts(3)
                        .initialBackoff(Duration.ofMillis(1))
                        .jitterFactor(0)
                        .build()),
                10);

        assertThatThrownBy(() -> retrying.update("PPTS-1", new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange(
                        "child_tasks", "children", List.of(new TextNode("PPTS-9")), List.of())))))
                .as("the failure travels to the retry tiers, which re-read before writing again")
                .isInstanceOf(TransientConnectorException.class);

        assertThat(patchesIssued())
                .as("exactly one append left this process: a second is a second link, and no answer "
                        + "from here can tell the platform whether the first one landed")
                .hasSize(1);
    }

    /**
     * A link that goes between the read and its removal is the postcondition
     * the removal asked for, reached (D4) — the same reading `delete` gives a
     * 404, and the reason a removal never hunts for a link the read did not
     * show.
     */
    @Test
    void aLinkThatVanishesBetweenTheReadAndItsRemovalIsNotAFailure() {
        stub.seed("PPTS-1", T1, Map.of("name", "a task"));
        stub.seedLink("PPTS-1", "children", new TextNode("PPTS-9"));
        stub.answerAfterWith(1, 404); // the read goes through; the removal finds nothing

        assertThatCode(() -> connector(10).update("PPTS-1", new EntityPatch(List.of(
                new CanonFieldChange.LinkSetChange("child_tasks", "children",
                        List.of(), List.of(new TextNode("PPTS-9")))))))
                .doesNotThrowAnyException();
    }

    /**
     * The guard is not decoration: a transient failure inside its retry budget
     * never reaches the caller, which is what keeps a one-second blip from
     * costing a whole scheduled tick (D19, D35).
     */
    @Test
    void theApiCallsGoThroughTheGuardsRetryPolicy() {
        stub.seed("PPTS-1", T1, Map.of("name", "a task"));
        stub.answerNextWith(503);

        SferaTasksConnector retrying = new SferaTasksConnector(
                settings(),
                ExternalApiGuard.of("sfera-tasks-test", ExternalApiGuardSettings.builder()
                        .maxAttempts(3)
                        .initialBackoff(Duration.ofMillis(1))
                        .jitterFactor(0)
                        .build()),
                10);

        assertThatCode(() -> assertThat(retrying.get("PPTS-1")).isPresent())
                .as("the second attempt succeeds, so the scheduled tick is not spent on a blip")
                .doesNotThrowAnyException();
    }

    /** Every PATCH that left this process, oldest first. */
    private java.util.List<String> patchesIssued() {
        return wireMock.getAllServeEvents().stream()
                .map(ServeEvent::getRequest)
                .filter(request -> request.getMethod().getName().equals("PATCH"))
                .map(LoggedRequest::getBodyAsString)
                .toList();
    }
}
