package org.tasksyncronizer.core.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Objects;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The compliance suite every connector runs against its own implementation
 * before it is accepted into the platform (task 9.1).
 *
 * <p>It exists because the connector contract is mostly <em>prohibitions</em> —
 * no full-entity overwrite (D99), no enum or user resolution (D104), no reading
 * the current link set to compute a delta (D117), no credential reaching the
 * core (D90/D91) — and a prohibition that only lives in prose is one every new
 * connector re-litigates. Extending this class turns "did we follow the
 * contract" from a review conversation into a build failure.
 *
 * <p><b>Usage</b>, from a {@code connectors:<system>} module that declares
 * {@code testImplementation testFixtures(project(':core'))}:
 *
 * <pre>{@code
 * class JiraConnectorContractTest extends ConnectorContractTestSuite {
 *
 *     @Override
 *     protected ConnectorUnderTest connectorUnderTest() {
 *         return new ConnectorUnderTest(new JiraConnector(...), scope, seededEntityId);
 *     }
 *
 *     @Override
 *     protected List<WriteRequest> writeRequestsIssued() {
 *         return wireMock.getAllServeEvents().stream()...;
 *     }
 * }
 * }</pre>
 *
 * <p>A connector declaring {@code supportsRevisions} additionally runs the
 * revision block (D83), which requires its seeded entity to carry <b>at least
 * two</b> revisions — a single-revision entity cannot show whether history is
 * ordered or whether an anchor narrows anything.
 *
 * <p>What it deliberately does <em>not</em> check: anything about the external
 * system's semantics. Whether a Jira transition is legal, whether a CRM
 * requires an owner — those are that connector's own tests. This suite only
 * checks the contract's own promises, which are identical for every connector
 * by construction.
 */
public abstract class ConnectorContractTestSuite {

    protected static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * The value the scalar-patch check writes. Distinctive so it can be looked
     * for in a request body without knowing what the connector calls the field.
     */
    private static final String PATCHED_MARKER = "patched by the contract suite";

    /**
     * The stem of the selection labels the two D-S3 (`flow-selection`) checks use. Deliberately
     * not a word any external system could have as a type: what is being
     * checked is that the label's meaning to the system is irrelevant.
     */
    private static final String SELECTION_LABEL = "selection-not-a-native-type-";

    /**
     * The stem of the text the comment checks write. Distinctive so a request
     * carrying it can be told from every other request the connector made —
     * which is what "the write went out once" is counted over, since a
     * connector may legitimately look an address up first.
     */
    private static final String COMMENT_MARKER = "contract-suite-comment-";

    /**
     * The connector to check, together with the fixtures it needs to be driven:
     * a scope it accepts and an entity it already has.
     *
     * @param connector      the implementation under test
     * @param scope          a scope this connector considers valid
     * @param existingId     the id of an entity that exists before the test runs
     * @param scalarField    a writable scalar field: the canonical name a flow
     *                       would give it, and the native name(s) the external
     *                       system knows it by. The two must differ — a suite
     *                       that could not tell them apart would pass a
     *                       connector still addressing fields by canonical name
     *                       (CONN-10.3)
     * @param manyLinkField  the same for a {@code cardinality: many} link field
     *                       the connector can write, or {@code null} if it maps
     *                       none
     */
    // Public, not protected: a connectors:* module lives in its own package, and
    // Java's protected access does not let a subclass there construct a
    // protected nested type of a superclass in another package. As protected,
    // the usage this class documents could only ever compile from inside
    // org.tasksyncronizer.core.connector — which is every package except the
    // ones the suite exists for.
    public record ConnectorUnderTest(
            Connector connector,
            ScopeDescriptor scope,
            String existingId,
            MappedTestField scalarField,
            MappedTestField manyLinkField) {

        public ConnectorUnderTest {
            requireDistinct(scalarField);
            requireDistinct(manyLinkField);
        }

        private static void requireDistinct(MappedTestField field) {
            if (field != null && field.nativeFields().contains(field.canonField())) {
                throw new IllegalArgumentException(
                        "The suite needs a native name different from the canonical one, or a connector"
                                + " that still writes by canonField would pass every check: "
                                + field.canonField());
            }
        }
    }

    /**
     * One field of the connector's external system as a flow would map it: the
     * canonical name the flow gives it, and the native name(s) the system knows
     * it by.
     *
     * <p>Plural because one canonical field may legitimately be addressed to
     * different native fields on different records (MAP-19, CONN-10.4) — a
     * fixture that names two lets the suite check that the connector honours
     * both instead of settling on the first.
     *
     * @param canonField   the canonical name; never an address (CONN-10.3)
     * @param nativeFields the native names, most-used first; at least one
     */
    // Public for the same reason ConnectorUnderTest is.
    public record MappedTestField(String canonField, List<String> nativeFields) {

        public MappedTestField {
            Objects.requireNonNull(canonField, "canonField");
            nativeFields = List.copyOf(Objects.requireNonNull(nativeFields, "nativeFields"));
            if (nativeFields.isEmpty()) {
                throw new IllegalArgumentException("a mapped field is addressed to at least one native field");
            }
        }

        public static MappedTestField of(String canonField, String... nativeFields) {
            return new MappedTestField(canonField, List.of(nativeFields));
        }

        /** The native name a single-address check uses. */
        public String nativeField() {
            return nativeFields.get(0);
        }
    }

    /**
     * One write the connector issued to its external system, reduced to what
     * the contract has an opinion about.
     *
     * @param method HTTP method, uppercase
     * @param path   request path
     * @param body   request body as JSON, or an empty node
     */
    // Public for the same reason ConnectorUnderTest is.
    public record WriteRequest(String method, String path, JsonNode body) {
    }

    /**
     * The connector and its fixtures, freshly prepared. Called once per test,
     * and it is also the point at which the implementation should reset
     * whatever it records requests into — {@link #writeRequestsIssued()} means
     * "since this call".
     */
    protected abstract ConnectorUnderTest connectorUnderTest();

    /**
     * Values this connector's external system requires on <em>every</em>
     * creation, supplied the way a flow's mapping supplies them: as resolved
     * values carrying their own native field names.
     *
     * <p>Empty by default. The suite creates with the single field it was
     * handed and states outright that it checks nothing about an external
     * system's semantics — but a system that will not create a record without,
     * say, a type and a container leaves such a connector two bad choices:
     * substitute a default (which CONN-10 and {@code flow-selection} exist to
     * forbid) or fail a suite it conforms to. Declaring them here keeps every
     * check exactly as strict: the selection label must still appear nowhere,
     * the native names must still be the ones the draft carried, and the
     * canonical names must still appear nowhere.
     *
     * <p>Their canonical names must differ from the scalar field's, since a
     * draft admits one change per canonical field.
     */
    protected List<CanonFieldChange.ResolvedValue> valuesEveryCreationRequires() {
        return List.of();
    }

    /**
     * A link target that already exists on the seeded entity, for the D117
     * check to remove — or {@code null} when the connector's API removes a link
     * by naming it and needs no such fixture.
     *
     * <p>It exists for the other kind of API: one that removes a link by its
     * <em>position</em> in a list rather than by its target, so the connector
     * has to locate the link before it can remove it. Handed a target that is
     * not there, such a connector can only report that there is nothing to
     * remove — which is correct behaviour and unobservable, so the check would
     * fail a conforming connector. Naming a real one makes the same check
     * stricter rather than weaker: the removal has to actually happen.
     */
    protected String existingLinkTargetToRemove() {
        return null;
    }

    /**
     * Field names this connector's external system carries as ordinary business
     * fields even though they trip the D91 credential heuristic — cleared by
     * name, by a human, exactly as {@link SecretFieldGuard} intends ("A genuine
     * business field that still trips it is allow-listed by name").
     *
     * <p>Empty by default, so nothing changes for a connector that needs none.
     * It exists because a real catalogue eventually carries one: a work item
     * field called {@code UserSecretStorage} or {@code CertificateStartDate} is
     * a business field whose name contains a marker word, and the two ways of
     * making the check pass without this hook are both worse — scrubbing the
     * name out of the payload stops the payload reflecting the record and moves
     * the failure to the first live run, and overriding the check in the
     * connector module removes it for that connector entirely.
     *
     * <p>It served two D91 checks until the catalogue one went with
     * {@code discoverSchema} (CONN-3, removed). It is still needed for the one
     * that remains: the heuristic reads names, and a name that was innocent in
     * a catalogue is the same name in a record's payload.
     */
    protected Set<String> fieldNamesClearedOfLookingLikeCredentials() {
        return Set.of();
    }

    /**
     * The same connector, pointed at a fixture whose every answer is the refusal
     * its external system gives a request it did not accept as authenticated —
     * or {@link Optional#empty()} when this connector declares no such refusal
     * (CONN-21).
     *
     * <p><b>Empty by default, and a connector that declares nothing is neither
     * passed nor failed on this.</b> That is weaker than the suite's other
     * checks and the weakness is named rather than implied (CONN-21.3). The
     * two stronger forms are both closed: the suite cannot make an arbitrary
     * external system refuse a credential — the connector's own module builds
     * the subject and points it at its own fixture — and a fixture-declaration
     * point would not meet CONN-20's third condition, because without one the
     * suite would not reject a conforming connector, it would simply have no
     * check at all.
     *
     * <p>It lives here rather than in {@link ConnectorCapabilities} on purpose:
     * capabilities are read by the core at runtime, this is a purely
     * check-time need, and a flag nothing reads at runtime goes stale before
     * its first reader.
     *
     * <p>What the checks below are for: a connector translates its system's
     * refusals into D8 outcomes, and one of those outcomes says "there is no
     * data" — {@code get} empty, {@code listChanged} a page with nothing on it.
     * A refusal read that way is the quietest wrong answer the contract admits.
     * It raises nothing, spends no retry, and reaches the platform as a
     * coherent statement that either the records are gone — which the
     * capability that detects deletions is obliged to carry to the other side
     * of the flow — or that there is nothing to synchronize, which stops a flow
     * that goes on believing itself healthy.
     */
    protected Optional<RefusedConnector> connectorRefusingAnUnauthenticatedRequest() {
        return Optional.empty();
    }

    /**
     * A connector aimed at an external system that refuses it, for
     * {@link #connectorRefusingAnUnauthenticatedRequest()}.
     *
     * @param connector  the same implementation, configured against the
     *                   refusing fixture
     * @param scope      a scope this connector considers valid — the suite
     *                   checks that it is, against the connector under test, so
     *                   that a rejected scope cannot pass for a refusal
     * @param existingId the id of an entity that <b>exists</b> in the system —
     *                   so that a {@code get} answering empty is unambiguously
     *                   the misreading and not the truth
     */
    // Public for the same reason ConnectorUnderTest is.
    public record RefusedConnector(Connector connector, ScopeDescriptor scope, String existingId) {
    }

    /**
     * The same connector, pointed at a fixture that takes {@code addComment}
     * and never answers — or {@link Optional#empty()} when this connector's
     * module stages no such fixture (CONN-25.4).
     *
     * <p><b>Empty by default, and a connector that declares nothing is neither
     * passed nor failed on this</b>, exactly as CONN-21's refusing subject is
     * — and for the same reason rather than by analogy. The suite cannot make
     * an arbitrary external system time out: the connector's own module builds
     * the subject and points it at its own fixture. It is <em>not</em> a
     * fixture-declaration point in CONN-20's sense either, because without it
     * the suite would not reject a conforming connector — it would have no
     * check at all.
     *
     * <p>What the check below is for: {@code addComment} is the one write on
     * this surface whose repetition the receiving system cannot tell from a
     * second request. Neither system here gives a comment an identity of its
     * own, so a retry inside the call after a response that never came is a
     * second comment — written <em>before</em> the reservation that exists to
     * settle the first has had a chance to look (CMT-9), and indistinguishable
     * afterwards from one a person wrote.
     */
    protected Optional<Connector> connectorWhoseCommentWriteNeverAnswers() {
        return Optional.empty();
    }

    /**
     * The same connector, pointed at a fixture whose answer to a creation is the
     * refusal its external system gives a creation it did not accept — a
     * missing required value, a value breaking one of its rules (CONN-26).
     *
     * <p><b>Abstract, and that is the difference from the two subjects above.</b>
     * Those are optional because without them the suite would have no check at
     * all rather than reject a conforming connector. Here every system this
     * platform connects refuses an invalid creation, so a connector that could
     * stay silent about it would be excused not for conforming but for not
     * looking — which CONN-20's third condition refuses, and why this is a
     * check and not a declaration point.
     *
     * <p>What it is for: an unnamed failure out of {@code create} is read by
     * the core as "a counterpart may exist" (IL-8.2), and a refusal read that
     * way leaves a pair reserved for ever over a record nobody created — with
     * an incident sending an operator to look for it. Only the connector saw
     * the answer, so only it can say nothing was written.
     */
    protected abstract Connector connectorRefusingCreation();

    /**
     * Every request the connector issued to its external system since
     * {@link #connectorUnderTest()} was last called — from a WireMock journal,
     * a recording HTTP client, or whatever the implementation uses. Reads
     * included, and that is load-bearing twice over: one check is that a
     * patching connector performs none, and another is that {@code checkAccess}
     * performs one (CONN-22.1).
     *
     * <p>A connector that cannot report this cannot be checked for the D99
     * prohibition, which is the one requirement in this capability that is
     * invisible from the connector's return values.
     */
    protected abstract List<WriteRequest> writeRequestsIssued();

    // ------------------------------------------------------------------ D8

    @Test
    @DisplayName("D8: declares its capabilities")
    void declaresCapabilities() {
        ConnectorCapabilities capabilities = connectorUnderTest().connector().capabilities();

        assertThat(capabilities).isNotNull();
        assertThat(capabilities.partialUpdate()).isNotNull();
    }

    @Test
    @DisplayName("CONN-22.1: checkAccess asks the external system, and does not answer from process state")
    void checkAccessReachesTheExternalSystem() {
        ConnectorUnderTest subject = connectorUnderTest();

        assertThatCode(() -> subject.connector().checkAccess())
                .as("the fixture accepts this connector's credentials, so the check has to pass")
                .doesNotThrowAnyException();

        assertThat(writeRequestsIssued())
                .as("a checkAccess that answers out of the connector's own state proves nothing: it"
                        + " succeeds against a system that is down, and an activation then reports a"
                        + " flow ready whose every tick will fail")
                .isNotEmpty();
    }

    @Test
    @DisplayName("D8/D119: listChanged pages terminate")
    void listChangedTerminates() {
        ConnectorUnderTest subject = connectorUnderTest();

        List<ExternalEntity> collected = new ArrayList<>();
        Optional<PageCursor> cursor = Optional.empty();
        int guard = 0;
        do {
            Page<ExternalEntity> page = subject.connector().listChanged(subject.scope(), Instant.EPOCH, cursor);
            collected.addAll(page.items());
            cursor = page.nextCursor();
            if (++guard > 1000) {
                throw new AssertionError("listChanged did not terminate within 1000 pages");
            }
        } while (cursor.isPresent());

        assertThat(collected).extracting(ExternalEntity::id).contains(subject.existingId());
    }

    @Test
    @DisplayName("D8: listChanged reports the external system's own updatedAt")
    void listChangedCarriesUpdatedAt() {
        ConnectorUnderTest subject = connectorUnderTest();

        Page<ExternalEntity> page = subject.connector().listChanged(subject.scope(), Instant.EPOCH, Optional.empty());

        assertThat(page.items()).allSatisfy(entity ->
                assertThat(entity.updatedAt()).as("the watermark is driven off this").isNotNull());
    }

    @Test
    @DisplayName("D8: get returns empty for an unknown id rather than failing")
    void getOfUnknownIdIsEmpty() {
        assertThat(connectorUnderTest().connector().get("no-such-entity-" + System.nanoTime())).isEmpty();
    }

    @Test
    @DisplayName("D98: an unusable scope is rejected by the connector, not silently widened")
    void rejectsAnUnusableScope() {
        ScopeDescriptor nonsense = ScopeDescriptor.of(MAPPER.createObjectNode().put("nothing-it-knows", true));

        assertThatCode(() -> connectorUnderTest().connector()
                .listChanged(nonsense, Instant.EPOCH, Optional.empty()))
                .as("listing everything when the scope makes no sense would sync entities the flow never selected")
                .isInstanceOf(ConnectorException.class);
    }

    // --------------------------------------------------- the selection label

    /**
     * The label a connector is handed for a selection belongs to the flow,
     * not to the external system (D-S3, {@code flow-selection}). The failure it
     * guards against has no symptom: a stray type written onto a created entity
     * is accepted by the API, and every later comparison sees a value the flow
     * never mapped.
     *
     * <p>A connector MAY use the label to distinguish one selection from another
     * — as a key into its own configuration, or in a message. What it may not do
     * is require it to resolve against a native type, or send it onward as one.
     *
     * <p>One check where there were two: the label used to reach a connector on
     * {@code discoverSchema} as well, and that method is gone from the surface
     * (CONN-3, removed). {@link EntityDraft#selection()} is the one hop left.
     */
    @Test
    @DisplayName("D-S3 (flow-selection): the selection label never reaches the external system as a native type")
    void doesNotSendTheSelectionLabelToItsExternalSystem() {
        ConnectorUnderTest subject = connectorUnderTest();
        String label = SELECTION_LABEL + System.nanoTime();

        subject.connector().create(new EntityDraft(label, draftValues(subject, PATCHED_MARKER)));

        List<WriteRequest> writes = writeRequestsIssued();
        assertThat(writes).as("a creation has to reach the external system somehow").isNotEmpty();
        assertThat(writes).allSatisfy(write -> {
            assertThat(write.body().toString())
                    .as("where a system requires a type on creation, that value is a mapped field like "
                            + "any other; substituting the flow's own label files every synchronized "
                            + "record under one type, succeeds, and reports nothing")
                    .doesNotContain(label);
            assertThat(write.path())
                    .as("a label routed into the request path is the same mistake one step earlier: "
                            + "the flow can no longer name a selection its system has no word for")
                    .doesNotContain(label);
        });
    }

    /**
     * Deleting an already-deleted entity succeeds quietly, since a retried tick
     * will do exactly that (D4).
     *
     * <p>Branches on the declaration rather than demanding one behavior, for the
     * same reason the D99 check branches on {@code supportsPartialUpdate}: an
     * external system with no deletion endpoint at all cannot be idempotent
     * about deleting, and a blanket rule here would leave such a connector two
     * choices, both wrong — reporting a deletion that did not happen, or failing
     * a suite it conforms to. What is checked instead is that the shortfall was
     * <em>declared</em> and that the connector acts on its own declaration
     * (F9, §12).
     */
    @Test
    @DisplayName("D4/F9: delete is idempotent, or the connector declares the system serves no deletion")
    void deleteIsIdempotentUnlessDeletionIsDeclaredUnavailable() {
        Connector connector = connectorUnderTest().connector();

        if (!connector.capabilities().supportsDeletion()) {
            assertThatThrownBy(() -> connector.delete("no-such-entity-" + System.nanoTime()))
                    .as("a quiet success would tell the platform an entity is gone that is still there, "
                            + "which the next reconciliation reads as a deletion on the other side")
                    .isInstanceOf(ConnectorException.class);
            assertThat(ConnectorLimitations.describe("connector under test", connector.capabilities()))
                    .as("§12 requires the shortfall to be documented, and the text is derived from the "
                            + "declaration so it cannot go stale")
                    .isPresent();
            return;
        }
        assertThatCode(() -> connector.delete("no-such-entity-" + System.nanoTime()))
                .doesNotThrowAnyException();
    }

    // ----------------------------------------------------------------- D99

    @Nested
    @DisplayName("D99: update writes a patch, never the whole entity")
    class UpdateIsPatchBased {

        @Test
        @DisplayName("a one-field patch puts only that field on the wire")
        void aOneFieldPatchSendsOnlyThatField() {
            ConnectorUnderTest subject = connectorUnderTest();
            EntityPatch patch = new EntityPatch(List.of(scalarValue(subject, PATCHED_MARKER)));

            subject.connector().update(subject.existingId(), patch);

            List<WriteRequest> writes = writeRequestsIssued();
            assertThat(writes).as("an update has to reach the external system somehow").isNotEmpty();
            if (subject.connector().capabilities().supportsPartialUpdate()) {
                // Only for a connector that claims it can patch. D108 makes a
                // whole-resource PUT the sanctioned — and only — write path for
                // one that cannot, so a blanket ban here would fail a correct
                // connector for doing exactly what it declared.
                assertThat(writes).allSatisfy(write -> assertThat(write.method())
                        .as("a connector that can patch has no reason to PUT a whole resource, "
                                + "which discards every external field outside this flow's mapping")
                        .isNotEqualTo("PUT"));
            }
            // On the value here; the field name has its own check (CONN-10.3),
            // which is where the native name the change carried is looked for.
            assertThat(writes).anySatisfy(write ->
                    assertThat(write.body().toString()).contains(PATCHED_MARKER));
        }

        @Test
        @DisplayName("no read of the entity precedes the write when partial update is supported")
        void doesNotReadBeforeWritingWhenItClaimsItNeedNot() {
            ConnectorUnderTest subject = connectorUnderTest();
            if (!subject.connector().capabilities().supportsPartialUpdate()) {
                return; // D108 explicitly allows read-modify-write here
            }
            EntityPatch patch = new EntityPatch(List.of(scalarValue(subject, "no read first")));

            subject.connector().update(subject.existingId(), patch);

            assertThat(writeRequestsIssued())
                    .as("supportsPartialUpdate: true is a promise that update needs no current state")
                    .noneSatisfy(write -> assertThat(write.method()).isEqualTo("GET"));
        }
    }

    // --------------------------------------------------------------- CONN-10

    @Nested
    @DisplayName("CONN-10: a change is addressed by the native field name it carries")
    class AddressedByNativeName {

        @Test
        @DisplayName("CONN-10.3: the write names the native field, not the canonical one")
        void writesUnderTheNativeNameTheChangeCarried() {
            ConnectorUnderTest subject = connectorUnderTest();

            subject.connector().update(subject.existingId(),
                    new EntityPatch(List.of(scalarValue(subject, PATCHED_MARKER))));

            List<WriteRequest> writes = writeRequestsIssued();
            assertThat(writes).as("an update has to reach the external system somehow").isNotEmpty();
            assertThat(writes)
                    .as("the address comes from the flow's configuration, the one place it is written "
                            + "by hand and can be corrected; one a connector works out for itself is "
                            + "written nowhere and correctable by nobody")
                    .anySatisfy(write -> assertThat(names(write.body()))
                            .contains(subject.scalarField().nativeField()));
            assertThat(writes)
                    .as("a connector taking the canonical name for an address writes a key the system "
                            + "does not have, succeeds, and rewrites the same entity every cycle")
                    .allSatisfy(write -> assertThat(names(write.body()))
                            .doesNotContain(subject.scalarField().canonField()));
        }

        @Test
        @DisplayName("CONN-10.4: one canonical field arriving under two native names is written under both")
        void doesNotSettleOnTheFirstNativeNameItSaw() {
            ConnectorUnderTest first = connectorUnderTest();
            List<String> addresses = first.scalarField().nativeFields();
            if (addresses.size() < 2) {
                return; // this system offers one writable field to address it to
            }
            String canonField = first.scalarField().canonField();

            first.connector().update(first.existingId(), new EntityPatch(List.of(
                    new CanonFieldChange.ResolvedValue(canonField, addresses.get(0), FieldKind.SCALAR,
                            new TextNode("first record")))));
            assertThat(writeRequestsIssued())
                    .anySatisfy(write -> assertThat(names(write.body())).contains(addresses.get(0)));

            // A fresh subject, which is also what resets the journal: the second
            // record's change is the whole of what the next assertion looks at.
            ConnectorUnderTest second = connectorUnderTest();
            second.connector().update(second.existingId(), new EntityPatch(List.of(
                    new CanonFieldChange.ResolvedValue(canonField, addresses.get(1), FieldKind.SCALAR,
                            new TextNode("second record")))));

            assertThat(writeRequestsIssued())
                    .as("a flow may address one canonical concept to different fields for different "
                            + "categories of record (MAP-19), so 'the native name of this canonical "
                            + "field' is not a fact a connector may remember")
                    .anySatisfy(write -> assertThat(names(write.body())).contains(addresses.get(1)));
        }

        @Test
        @DisplayName("CONN-10.5: creation is addressed the same way an update is")
        void createsUnderTheNativeNamesTheDraftCarried() {
            ConnectorUnderTest subject = connectorUnderTest();

            subject.connector().create(new EntityDraft("issue", draftValues(subject, "created")));

            List<WriteRequest> writes = writeRequestsIssued();
            assertThat(writes).as("a creation has to reach the external system somehow").isNotEmpty();
            assertThat(writes)
                    .anySatisfy(write -> assertThat(names(write.body()))
                            .contains(subject.scalarField().nativeField()));
            assertThat(writes)
                    .as("there is no second addressing scheme for the creation path")
                    .allSatisfy(write -> assertThat(names(write.body()))
                            .doesNotContain(subject.scalarField().canonField()));
        }
    }

    /**
     * A one-field change of the subject's scalar field, addressed the way the
     * core addresses one: canonical name to tell fields apart, native name to
     * write under (D104).
     */
    private List<CanonFieldChange.ResolvedValue> draftValues(ConnectorUnderTest subject, String value) {
        List<CanonFieldChange.ResolvedValue> values = new ArrayList<>();
        values.add(scalarValue(subject, value));
        values.addAll(valuesEveryCreationRequires());
        return values;
    }

    private static CanonFieldChange.ResolvedValue scalarValue(ConnectorUnderTest subject, String value) {
        return new CanonFieldChange.ResolvedValue(
                subject.scalarField().canonField(),
                subject.scalarField().nativeField(),
                FieldKind.SCALAR,
                new TextNode(value));
    }

    /**
     * Every name a request body addresses a field by, at any depth.
     *
     * <p>Two forms, because two exist. An API that nests the fields it is given
     * under an envelope addresses them by <b>object key</b>, and a
     * top-level-only look would find nothing to assert on. An API taking an RFC
     * 6902 patch document addresses them by <b>path</b> — {@code {"op": "add",
     * "path": "/fields/System.Title", "value": …}} — where the only keys are
     * {@code op}, {@code path} and {@code value}, and the field name is inside a
     * string. Collecting keys alone would find no field name in such a document
     * at all, so every connector whose API is JSON Patch would fail CONN-10.3
     * while doing exactly what it is asked.
     *
     * <p>Matched narrowly: only a textual value that begins with {@code /} is
     * read as a pointer, and only its segments are taken. An ordinary value
     * never becomes a "name" this way, which keeps the negative assertions —
     * "the canonical name appears nowhere" — as strict as they were.
     */
    private static List<String> names(JsonNode body) {
        List<String> names = new ArrayList<>();
        collectNames(body, names);
        return names;
    }

    private static void collectNames(JsonNode node, List<String> into) {
        node.properties().forEach(property -> {
            into.add(property.getKey());
            collectNames(property.getValue(), into);
        });
        if (node.isArray()) {
            node.forEach(element -> collectNames(element, into));
        }
        if (node.isTextual() && node.asText().startsWith("/")) {
            for (String segment : node.asText().split("/")) {
                if (!segment.isBlank()) {
                    into.add(segment);
                }
            }
        }
    }

    // ---------------------------------------------------------------- D117

    @Test
    @DisplayName("D117: a many-link patch is applied from added/removed alone")
    void manyLinkPatchNeedsNoReadOfCurrentLinks() {
        ConnectorUnderTest subject = connectorUnderTest();
        if (subject.manyLinkField() == null) {
            return; // this connector maps no many-cardinality link
        }
        String removed = existingLinkTargetToRemove() == null ? "LINK-REMOVED" : existingLinkTargetToRemove();
        EntityPatch patch = new EntityPatch(List.of(new CanonFieldChange.LinkSetChange(
                subject.manyLinkField().canonField(),
                subject.manyLinkField().nativeField(),
                List.of(new TextNode("LINK-ADDED")),
                List.of(new TextNode(removed)))));

        subject.connector().update(subject.existingId(), patch);

        List<WriteRequest> writes = writeRequestsIssued();
        assertThat(writes).as("the added element must reach the external system")
                .anySatisfy(write -> assertThat(write.body().toString()).contains("LINK-ADDED"));

        // How a removal is expressed depends on what the API accepts, and the
        // two ways are exact opposites — so the assertion has to branch the same
        // way the write path does, or one of the two correct implementations
        // fails the suite.
        if (subject.connector().capabilities().supportsPartialUpdate()) {
            assertThat(writes).as("a partial write names what to remove; there is nothing else in the "
                            + "request that could say it")
                    .anySatisfy(write -> assertThat(namesRemoved(write, removed))
                            .as("neither the body nor the path of %s %s names it", write.method(), write.path())
                            .isTrue());
        } else {
            assertThat(writes).as("a whole-resource write says 'removed' by sending a link set without "
                            + "the element; echoing it back would re-add what the patch just dropped")
                    .allSatisfy(write -> assertThat(write.body().toString()).doesNotContain(removed));
        }
    }

    /**
     * Whether one request names the target being removed — in its body, or as a
     * segment of its path.
     *
     * <p>Two forms, because two exist. An API that removes a link by naming it
     * in a partial write says so in the <b>body</b>. An API that removes one
     * with a call of its own — {@code DELETE …/{identifier}} — leaves the body
     * empty and says it in the <b>path</b>, and a look confined to the body
     * would fail such a connector for nothing but the shape its system offers.
     * It is the same widening CONN-20.5 already made for a native field name
     * addressed by an RFC 6902 pointer.
     *
     * <p>Matched narrowly, so the check is not softened by the widening, and in
     * <b>two</b> ways rather than one. A path <em>segment</em> must equal the
     * target outright, where the body is searched as text — a segment that
     * merely contained it would let a longer identifier stand in for a shorter
     * one. And the path is read only on a request that <em>could</em> be such a
     * call: one that <b>changes something</b> and carries <b>no body</b>.
     * Without that, the segments of every request are searched, an ordinary
     * {@code GET /entities/{id}} or an additions-only write among them — so a
     * connector whose {@link #existingLinkTargetToRemove()} equals its
     * {@code existingId()}, or any identifier that lands in an entity path,
     * passes the check having issued no removal at all. That is precisely the
     * hole the whole-segment comparison exists to close, met from the other
     * side.
     *
     * <p>A segment that is not valid percent-encoding is read as itself rather
     * than thrown on: a path segment is an unconstrained string, and
     * {@link URLDecoder} refuses a lone {@code %}. Ending the suite in a
     * decoding error would replace a readable statement about the contract with
     * a stack trace about a fixture.
     */
    static boolean namesRemoved(WriteRequest write, String removed) {
        if (write.body().toString().contains(removed)) {
            return true;
        }
        if (!couldBeARemovalOfItsOwn(write)) {
            return false;
        }
        for (String segment : write.path().split("/")) {
            if (decoded(segment).equals(removed)) {
                return true;
            }
        }
        return false;
    }

    /** A request that changes something and says what in its path alone. */
    private static boolean couldBeARemovalOfItsOwn(WriteRequest write) {
        String method = write.method() == null ? "" : write.method().toUpperCase(Locale.ROOT);
        return !method.equals("GET") && !method.equals("HEAD") && write.body().isEmpty();
    }

    private static String decoded(String segment) {
        try {
            return URLDecoder.decode(segment, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException notPercentEncoded) {
            return segment;
        }
    }

    // ----------------------------------------------------------- attachments

    @Test
    @DisplayName("CONN-24.1: what an upload returns addresses the download, and the bytes come back")
    void attachmentRoundTripsByTheIdTheUploadReturned() {
        ConnectorUnderTest subject = connectorUnderTest();
        byte[] bytes = "contract-suite attachment payload".getBytes(StandardCharsets.UTF_8);

        AttachmentRef uploaded;
        try {
            uploaded = subject.connector().uploadAttachment(
                    subject.existingId(),
                    // A source opened per attempt, which is what the record
                    // asks for: a connector that kept the first stream would
                    // send a truncated body on a retry (AttachmentUpload).
                    new AttachmentUpload("contract-suite.txt", "text/plain", bytes.length,
                            () -> new ByteArrayInputStream(bytes)));
        } catch (RuntimeException refused) {
            // A system with no attachment channel at all (CONN-24.3). Not a
            // declaration point and not a way out: the suite reaches this by
            // watching what the connector did, and what it then requires is
            // strictly more — a refusal from the *other* method too, since a
            // connector that uploads and cannot download would strand every
            // transfer halfway with the platform believing it carried.
            assertThatThrownBy(() -> subject.connector().downloadAttachment("any-attachment-id"))
                    .as("a system whose upload refuses refuses the download as well; one that"
                            + " answered emptily here would have the platform record content it"
                            + " never carried")
                    .isInstanceOf(RuntimeException.class);
            return;
        }

        assertThat(uploaded.id())
                .as("the id is what the core stores and what it downloads by; nothing else of the"
                        + " upload's answer addresses the content")
                .isNotBlank();
        try (AttachmentContent content = subject.connector().downloadAttachment(uploaded.id())) {
            assertThat(content.stream().readAllBytes())
                    .as("a download that needed the record as well would be a surface this contract"
                            + " does not have (CONN-24.4): whatever else the system wants, the"
                            + " connector fetches itself")
                    .isEqualTo(bytes);
        } catch (Exception e) {
            throw new AssertionError("downloading the attachment just uploaded failed", e);
        }
    }

    @Test
    @DisplayName("CONN-24.3: content that is not there is refused, never answered emptily")
    void attachmentContentThatIsNotThereIsRefused() {
        ConnectorUnderTest subject = connectorUnderTest();

        assertThatThrownBy(() -> {
            try (AttachmentContent content =
                         subject.connector().downloadAttachment("no-such-attachment-id")) {
                content.stream().readAllBytes();
            }
        })
                .as("an empty answer reads at the core as content that was carried, and the transfer"
                        + " records a reference for bytes that never moved")
                .isInstanceOf(RuntimeException.class);
    }

    // ----------------------------------------------------------- D90 / D91

    @Test
    @DisplayName("D90/N10: nothing the connector returns carries a credential")
    void nothingReturnedCarriesACredential() {
        ConnectorUnderTest subject = connectorUnderTest();

        Optional<ExternalEntity> entity = subject.connector().get(subject.existingId());

        assertThat(entity).isPresent();
        assertThat(SecretFieldGuard.suspectFieldNames(
                fieldNamesOf(entity.get().nativePayload()),
                fieldNamesClearedOfLookingLikeCredentials())).isEmpty();
    }

    private static List<String> fieldNamesOf(JsonNode payload) {
        List<String> names = new ArrayList<>();
        payload.fieldNames().forEachRemaining(names::add);
        return names;
    }

    // --------------------------------------------------------------- CONN-21

    @Nested
    @DisplayName("CONN-21: a refusal to an unauthenticated request is never read as absent data")
    class AuthenticationRefusalIsNotAbsence {

        @BeforeEach
        void onlyForConnectorsThatDeclareIt() {
            assumeTrue(connectorRefusingAnUnauthenticatedRequest().isPresent(),
                    "connector declares no refusal of an unauthenticated request, so this check is not"
                            + " run for it — and it is not counted as passed either (CONN-21.3)");
        }

        @Test
        @DisplayName("CONN-21.1: reading one record does not come back empty")
        void getDoesNotReportTheRecordAbsent() {
            RefusedConnector refused = connectorRefusingAnUnauthenticatedRequest().orElseThrow();

            assertThatThrownBy(() -> refused.connector().get(refused.existingId()))
                    .as("the record exists; answering empty tells the platform it was deleted, and a"
                            + " credential that stopped being accepted then looks like a mass deletion")
                    .isInstanceOf(ConnectorException.class)
                    .satisfies(AuthenticationRefusalIsNotAbsence::isNonTransientAndNamesItself);
        }

        @Test
        @DisplayName("CONN-21.2: enumerating changes does not come back as a page with nothing on it")
        void listChangedDoesNotReportNothingToDo() {
            RefusedConnector refused = connectorRefusingAnUnauthenticatedRequest().orElseThrow();
            theDeclaredScopeIsOneThisConnectorAccepts(refused);

            assertThatThrownBy(() -> refused.connector()
                    .listChanged(refused.scope(), Instant.EPOCH, Optional.empty()))
                    .as("an empty page reads as \"nothing changed\", so the flow stops while reporting"
                            + " itself healthy — quieter than the get case, and checked for that reason")
                    .isInstanceOf(ConnectorException.class)
                    .satisfies(AuthenticationRefusalIsNotAbsence::isNonTransientAndNamesItself);
        }

        @Test
        @DisplayName("CONN-23.2: a refusal by credentials is not classified as an absent target")
        void aCredentialRefusalIsNotAnAbsentTarget() {
            RefusedConnector refused = connectorRefusingAnUnauthenticatedRequest().orElseThrow();
            ConnectorUnderTest subject = connectorUnderTest();

            assertThatThrownBy(() -> refused.connector().update(refused.existingId(),
                    new EntityPatch(List.of(scalarValue(subject, PATCHED_MARKER)))))
                    .as("the record exists and the credential was refused; read as \"there is no such"
                            + " record\", the refusal puts the pair on an addressed reconciliation that"
                            + " confirms nothing and, behind a credential that stopped being accepted,"
                            + " says it about every record in turn (DEL-8, CONN-21)")
                    .isInstanceOf(ConnectorException.class)
                    .isNotInstanceOf(TargetMissingException.class)
                    .satisfies(AuthenticationRefusalIsNotAbsence::isNonTransientAndNamesItself);
        }

        @Test
        @DisplayName("CONN-21.5: a refused credential is not an absence of comments")
        void listCommentsDoesNotReportTheRecordHasNone() {
            RefusedConnector refused = connectorRefusingAnUnauthenticatedRequest().orElseThrow();

            assertThatThrownBy(() -> refused.connector().listComments(refused.existingId()))
                    .as("an empty list reads at the core as «this record has no comments», so a"
                            + " credential that stopped being accepted looks like a flow whose"
                            + " comments have all arrived — and the reservation check of CMT-9 would"
                            + " read its own copy as missing and write it again")
                    .isInstanceOf(ConnectorException.class)
                    .isNotInstanceOf(TargetMissingException.class)
                    .satisfies(AuthenticationRefusalIsNotAbsence::isNonTransientAndNamesItself);
        }

        @Test
        @DisplayName("CONN-22.2: checkAccess does not confirm access the credential does not have")
        void checkAccessDoesNotConfirmAccessItDoesNotHave() {
            RefusedConnector refused = connectorRefusingAnUnauthenticatedRequest().orElseThrow();

            assertThatThrownBy(() -> refused.connector().checkAccess())
                    .as("this is the worst form of the misreading the block is about: not a missed"
                            + " refusal but a confirmed access that does not exist — an activation"
                            + " would then report the flow ready and every tick of it would fail")
                    .isInstanceOf(ConnectorException.class)
                    .satisfies(AuthenticationRefusalIsNotAbsence::isNonTransientAndNamesItself);
        }

        /**
         * The premise the check above rests on, asserted rather than assumed:
         * the declared scope is one this connector accepts.
         *
         * <p>Without it, a connector whose scope validation raises before a
         * request is ever sent passes CONN-21.2 without its external system
         * having refused anything — the check would then be reading its own
         * fixture rather than the classification it is about. The ordinary
         * connector under test is the one asked, because it is the same
         * implementation pointed at a system that answers.
         */
        private void theDeclaredScopeIsOneThisConnectorAccepts(RefusedConnector refused) {
            assertThatCode(() -> connectorUnderTest().connector()
                    .listChanged(refused.scope(), Instant.EPOCH, Optional.empty()))
                    .as("the scope declared with the refusing connector must be valid on its own, or the"
                            + " refusal below could be this connector turning the scope down before it"
                            + " ever reached the system")
                    .doesNotThrowAnyException();
        }

        /**
         * What CONN-21 asks of the failure itself: that a retry is not offered
         * as the answer, and that the failure says what happened.
         *
         * <p><b>Both halves are load-bearing and neither follows from raising.</b>
         * {@code TransientConnectorException} <em>is</em> a
         * {@code ConnectorException}, so a connector that classified its
         * system's refusal as transient — and a {@code 401} does look
         * retryable — would satisfy "it raised" while retrying a credential
         * that stopped being accepted through every tier of D35, reporting
         * nothing. And a failure that raises without naming what it was reaches
         * an operator as one more unrecognized refusal, which is the report
         * CONN-21 exists to produce.
         *
         * <p>The self-naming half is a word list because there is no other
         * mechanical way to hold a message to it. It is deliberately generous —
         * what it rejects is a message that says only that a request failed.
         */
        private static void isNonTransientAndNamesItself(Throwable raised) {
            assertThat(raised)
                    .as("a retry does not mend a credential: the place this has to be seen is an"
                            + " operator's report, not an attempt counter")
                    .isNotInstanceOf(TransientConnectorException.class);
            assertThat(raised.getMessage())
                    .as("the failure has to name the refusal it is: \"%s\" leaves an operator with a"
                            + " failed request and no reason to suspect the credential", raised.getMessage())
                    .containsPattern("(?i)unauthenticated|unauthorized|authentication|credential|401");
        }
    }

    // --------------------------------------------------------------- CONN-23

    /**
     * The named refusal that says the target of a write is not there (CONN-23,
     * DEL-8).
     *
     * <p><b>A check and not a fixture-declaration point.</b> CONN-20's third
     * condition is that a stand-down would otherwise fail a <em>conforming</em>
     * connector, and both systems this repository connects answer a write to an
     * identifier they do not have — so the exemption would be saving an
     * inattentive connector rather than a conforming one. The one half that does
     * ride a declaration point is {@code CONN-23.2}, and it rides the
     * <em>existing</em> one ({@link #connectorRefusingAnUnauthenticatedRequest})
     * rather than a second place a connector could stay silent about the same
     * thing.
     */
    @Nested
    @DisplayName("CONN-23: a write with no target says so by name")
    class AbsentWriteTargetIsNamed {

        @Test
        @DisplayName("CONN-23.1: update to an id the system does not know raises the named refusal")
        void updateToAnUnknownIdIsNamed() {
            ConnectorUnderTest subject = connectorUnderTest();

            assertThatThrownBy(() -> subject.connector().update(
                    "no-such-entity-" + System.nanoTime(),
                    new EntityPatch(List.of(scalarValue(subject, PATCHED_MARKER)))))
                    .as("the core turns this into one addressed read of the pair, in the same tick"
                            + " (DEL-8); as a transient failure it would be retried through every"
                            + " tier of D35 against a record that is not coming back, and as an"
                            + " unclassified one it would park the pair under a cause about"
                            + " something else")
                    .isInstanceOf(TargetMissingException.class)
                    .isNotInstanceOf(TransientConnectorException.class);
        }

        @Test
        @DisplayName("CONN-23.3: a deleted id and one that never existed raise the same refusal")
        void aDeletedIdIsNotToldApartFromOneThatNeverExisted() {
            ConnectorUnderTest subject = connectorUnderTest();
            if (!subject.connector().capabilities().supportsDeletion()) {
                return; // nothing here can make a record of this system go away
            }
            subject.connector().delete(subject.existingId());

            assertThatThrownBy(() -> subject.connector().update(subject.existingId(),
                    new EntityPatch(List.of(scalarValue(subject, PATCHED_MARKER)))))
                    .as("the refusal means \"there is no target\", never \"the target was deleted\":"
                            + " both systems here answer the two alike, and the verdict about a"
                            + " deletion is the core's after it has reconciled the pair")
                    .isInstanceOf(TargetMissingException.class);
        }

        @Test
        @DisplayName("CONN-23.4: delete of an id the system does not know does not raise it")
        void deleteOfAnUnknownIdIsNotAnAbsentTarget() {
            Connector connector = connectorUnderTest().connector();

            Throwable raised = catchThrowable(
                    () -> connector.delete("no-such-entity-" + System.nanoTime()));

            // "The record is not there" is what delete set out to achieve, not
            // what stopped it, and idempotence (D4, F9) is released only by a
            // declared supportsDeletion: false. Under either declaration the
            // named refusal is the wrong answer: raised here it would put a pair
            // on an addressed reconciliation at the very moment the platform had
            // just carried its deletion through.
            if (connector.capabilities().supportsDeletion()) {
                assertThat(raised)
                        .as("a deletion this system serves reaches its goal on an id it does not"
                                + " have, and says nothing about it (D4)")
                        .isNull();
                return;
            }
            assertThat(raised).isNotInstanceOf(TargetMissingException.class);
        }
    }

    // -------------------------------------------------------------- CONN-25

    /**
     * Comments (CONN-25): a presence answer that costs nothing, a written
     * comment that comes back under the same identifier, and a write that is
     * never repeated on its own initiative.
     *
     * <p>The record to comment on is the suite's own — created here, commented
     * on, then read — so no fixture-declaration point is added for it
     * (CONN-20). A connector whose system carries no comments is recognized by
     * what it does rather than by a flag: the refusal from one method is
     * required of the other too, since a connector that wrote and could not
     * read would have the platform record a copy it can never find again.
     */
    @Nested
    @DisplayName("CONN-25: the three comment methods, and what each may not answer")
    class Comments {

        @Test
        @DisplayName("CONN-25.1: commentPresence makes no external call")
        void presenceIsAnsweredWithoutAskingTheSystem() {
            ConnectorUnderTest subject = connectorUnderTest();
            ExternalEntity read = subject.connector().get(subject.existingId()).orElseThrow();
            int askedBefore = writeRequestsIssued().size();

            CommentPresence presence = subject.connector().commentPresence(read);

            assertThat(presence).isNotNull();
            assertThat(writeRequestsIssued())
                    .as("the poll tick asks this of every record it delivered, so a request here is a"
                            + " request per record per cycle spent finding out whether a request is"
                            + " worth making")
                    .hasSize(askedBefore);
        }

        @Test
        @DisplayName("CONN-25.3: a comment that was written is listed under the id the write returned")
        void aWrittenCommentComesBackUnderTheSameIdentifier() {
            ConnectorUnderTest subject = connectorUnderTest();
            String id = subject.connector().create(
                    new EntityDraft("issue", draftValues(subject, "a record to comment on")));

            ExternalComment written;
            try {
                written = subject.connector().addComment(id, new CommentDraft(
                        "contract-suite comment", subject.connector().capabilities().commentTextFormat()));
            } catch (RuntimeException refused) {
                // A system with no comment channel (CMT-6). Not a way out: what
                // is then required is strictly more — the read has to refuse as
                // well, since a connector that writes and answers an empty list
                // would have the platform record a copy it can never recognize
                // again, and carry a second one on the next tick, for ever.
                assertThatThrownBy(() -> subject.connector().listComments(id))
                        .as("a system whose write refuses refuses the read as well; one that answered"
                                + " emptily here would have the platform re-carry every comment on"
                                + " every tick")
                        .isInstanceOf(RuntimeException.class);
                return;
            }

            assertThat(written.id())
                    .as("the identifier is the platform's whole notion of this comment's identity"
                            + " (CMT-2): a content hash is not one, because two people legitimately"
                            + " write the same thing")
                    .isNotBlank();
            assertThat(subject.connector().listComments(id))
                    .extracting(ExternalComment::id)
                    .as("a write whose answer names an identifier the read never shows leaves the"
                            + " carrier naming a comment nothing can find, and the reservation check"
                            + " of CMT-9 would raise on every pass")
                    .contains(written.id());
        }

        @Test
        @DisplayName("CONN-25: a record that does have comments is never reported as having none")
        void presenceIsNotNoneForARecordThatHasOne() {
            ConnectorUnderTest subject = connectorUnderTest();
            String id = subject.connector().create(
                    new EntityDraft("issue", draftValues(subject, "a record to comment on")));
            try {
                subject.connector().addComment(id, new CommentDraft(
                        "contract-suite comment", subject.connector().capabilities().commentTextFormat()));
            } catch (RuntimeException refused) {
                return; // this system carries no comments; the check above covers that
            }

            ExternalEntity read = subject.connector().get(id).orElseThrow();

            assertThat(subject.connector().commentPresence(read))
                    .as("NONE is the one answer that stops the comment job looking, so it is the one"
                            + " a connector may not reach for when its answer does not say; UNKNOWN is"
                            + " what an answer that carries no count means (CONN-25.2)")
                    .isNotEqualTo(CommentPresence.NONE);
        }

        @Test
        @DisplayName("CONN-25: the comment's text leaves this process exactly once")
        void theCommentTextGoesOutOnce() {
            ConnectorUnderTest subject = connectorUnderTest();
            String id = subject.connector().create(
                    new EntityDraft("issue", draftValues(subject, "a record to comment on")));
            String text = COMMENT_MARKER + System.nanoTime();
            ConnectorUnderTest fresh = connectorUnderTest();
            try {
                fresh.connector().addComment(id, new CommentDraft(
                        text, fresh.connector().capabilities().commentTextFormat()));
            } catch (RuntimeException refused) {
                return; // this system carries no comments
            }

            assertThat(requestsCarrying(text))
                    .as("a connector may legitimately look an address up first — TFS needs the work"
                            + " item's team project for the path — so what is counted is the write"
                            + " itself, which is the only request that can become a second comment")
                    .hasSize(1);
        }
    }

    /**
     * The write that was made and never answered (CONN-25.4) — checked only where
     * a connector's own module stages the fixture, and not counted as passed
     * where it does not.
     */
    @Nested
    @DisplayName("CONN-25: a comment write is not repeated on the connector's own initiative")
    class CommentWriteIsNotRepeated {

        @BeforeEach
        void onlyForConnectorsThatStageIt() {
            assumeTrue(connectorWhoseCommentWriteNeverAnswers().isPresent(),
                    "connector stages no fixture whose comment write never answers, so this check is"
                            + " not run for it — and it is not counted as passed either");
        }

        @Test
        @DisplayName("CONN-25.4: a response that never comes leaves exactly one comment request behind")
        void aTimedOutWriteIsNotSentAgain() {
            Connector silent = connectorWhoseCommentWriteNeverAnswers().orElseThrow();
            ConnectorUnderTest subject = connectorUnderTest();
            String text = COMMENT_MARKER + System.nanoTime();

            assertThatThrownBy(() -> silent.addComment(subject.existingId(),
                    new CommentDraft(text, silent.capabilities().commentTextFormat())))
                    .as("the failure travels; what may not travel with it is a second comment")
                    .isInstanceOf(RuntimeException.class);

            assertThat(requestsCarrying(text))
                    .as("the second attempt is the second comment, written before the reservation"
                            + " that exists to settle the first has looked — and nothing afterwards"
                            + " can tell the platform's own copy from a person's (CMT-9)")
                    .hasSize(1);
        }
    }

    /**
     * A creation the system did not take is named as such (CONN-26.1) — the one
     * failure of {@code create} after which the core may issue it again.
     */
    @Test
    @DisplayName("CONN-26.1: a creation the external system did not accept is the named refusal")
    void aRefusedCreationIsNamed() {
        ConnectorUnderTest subject = connectorUnderTest();
        Connector refusing = connectorRefusingCreation();

        assertThatThrownBy(() -> refusing.create(new EntityDraft("issue", draftValues(subject, "refused"))))
                .as("left unnamed, the refusal reads to the core as a counterpart that may exist"
                        + " (IL-8.2): the pair stays reserved for ever and the incident sends an"
                        + " operator to look for a record nobody created")
                .isInstanceOf(CreateRefusedException.class);
    }

    // ----------------------------------------------------------------- D83

    @Nested
    @DisplayName("D83: revision history, for a connector that declares it")
    class RevisionHistory {

        @BeforeEach
        void onlyForConnectorsThatDeclareIt() {
            assumeTrue(connectorUnderTest().connector().capabilities().supportsRevisions(),
                    "connector declares no revision support, so the methods are not its to implement");
        }

        @Test
        @DisplayName("history is returned oldest first")
        void historyIsChronological() {
            ConnectorUnderTest subject = connectorUnderTest();

            List<RevisionRef> history = subject.connector().listRevisions(subject.existingId(), Optional.empty());

            assertThat(history)
                    .as("the fixture entity must carry a history for this block to mean anything")
                    .hasSizeGreaterThanOrEqualTo(2);
            assertThat(history)
                    .as("replay applies them in the order they arrive, so the order is the contract")
                    .isSortedAccordingTo(Comparator.comparing(RevisionRef::changedAt));
        }

        @Test
        @DisplayName("revision identifiers are stable across calls")
        void identifiersAreStable() {
            ConnectorUnderTest subject = connectorUnderTest();

            List<RevisionRef> first = subject.connector().listRevisions(subject.existingId(), Optional.empty());
            List<RevisionRef> again = subject.connector().listRevisions(subject.existingId(), Optional.empty());

            assertThat(again).extracting(RevisionRef::revision)
                    .as("a resumed replay looks up the persisted last_applied_revision in this list")
                    .isEqualTo(first.stream().map(RevisionRef::revision).toList());
        }

        @Test
        @DisplayName("sinceRevision narrows the range, or returns full history — both conform")
        void sinceRevisionNarrowsOrReturnsEverything() {
            ConnectorUnderTest subject = connectorUnderTest();
            List<RevisionRef> full = subject.connector().listRevisions(subject.existingId(), Optional.empty());

            List<RevisionRef> answer = subject.connector()
                    .listRevisions(subject.existingId(), Optional.of(full.get(0).revision()));

            assertThat(answer)
                    .as("server-side filtering is optional; answering something else is not")
                    .isIn(full, full.subList(1, full.size()));
        }

        @Test
        @DisplayName("an anchor the system does not hold fails the call")
        void unknownAnchorFails() {
            ConnectorUnderTest subject = connectorUnderTest();

            assertThatThrownBy(() -> subject.connector()
                    .listRevisions(subject.existingId(), Optional.of("no-such-revision-" + System.nanoTime())))
                    .as("full history would read as 'this connector does not filter' and replay the whole "
                            + "history again; an empty list would read as 'nothing new since'")
                    .isInstanceOf(ConnectorException.class);
        }

        @Test
        @DisplayName("a revision is fetched as full native state, in get's shape")
        void revisionIsFullNativeState() {
            ConnectorUnderTest subject = connectorUnderTest();
            List<RevisionRef> history = subject.connector().listRevisions(subject.existingId(), Optional.empty());
            RevisionRef latest = history.get(history.size() - 1);

            ExternalEntity atLatest = subject.connector().getAtRevision(subject.existingId(), latest.revision());
            ExternalEntity current = subject.connector().get(subject.existingId()).orElseThrow();

            assertThat(atLatest.id()).isEqualTo(subject.existingId());
            assertThat(fieldNamesOf(atLatest))
                    .as("a revision is a state, not a diff: the mapping layer reads it with the flow's "
                            + "ordinary read expressions")
                    .containsAll(fieldNamesOf(current));
        }

        @Test
        @DisplayName("a revision the system no longer holds fails rather than substituting state")
        void unknownRevisionFails() {
            ConnectorUnderTest subject = connectorUnderTest();

            assertThatThrownBy(() -> subject.connector()
                    .getAtRevision(subject.existingId(), "no-such-revision-" + System.nanoTime()))
                    .as("the nearest surviving revision, or current state, would be applied as if it were "
                            + "the one asked for")
                    .isInstanceOf(ConnectorException.class);
        }

        private List<String> fieldNamesOf(ExternalEntity entity) {
            List<String> names = new ArrayList<>();
            entity.nativePayload().fieldNames().forEachRemaining(names::add);
            return names;
        }
    }

    /** Every request whose body carried this text — the write, and nothing else. */
    private List<WriteRequest> requestsCarrying(String text) {
        return writeRequestsIssued().stream()
                .filter(request -> request.body().toString().contains(text))
                .toList();
    }

    /** Convenience for building a link array in a subclass's fixtures. */
    protected static ArrayNode arrayOf(String... values) {
        ArrayNode node = MAPPER.createArrayNode();
        for (String value : values) {
            node.add(value);
        }
        return node;
    }
}
