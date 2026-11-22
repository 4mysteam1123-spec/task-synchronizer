package org.tasksyncronizer.core.conflictresolution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.flowconfig.SectionLevel;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.EnumDictionaryFields;
import org.tasksyncronizer.core.mapping.MappingSections;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tasks 1.1–1.5: the one thing this capability declares in a flow's document —
 * which of the two sides breaks a tie — and the two refusals the save path owes
 * it (CR-10, CR-15).
 *
 * <p><b>Optional, and its absence is a declaration.</b> Made required, the
 * section would declare all four stored documents invalid at once, and the
 * platform has no migration of stored documents at all (FC-3.4 refuses old
 * spellings by name and rewrites nothing). A flow without it behaves exactly as
 * it did before this capability existed (APL-5, CR-10.3).
 */
class MasterSectionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final UUID PAIRED = UUID.randomUUID();
    private static final UUID UNPAIRED = UUID.randomUUID();

    /**
     * What the flow's <em>stored</em> document declares and whether it has any
     * pair — the two things the saving document cannot carry (CR-10.1).
     */
    private final DeclaredMasterFacts facts = (context, flowId) -> {
        // The caller's own unit of work is handed down and never taken from a
        // pool: the save path validates inside its transaction (D11). A stub
        // ignoring it would let that stop being true without a failure.
        assertThat(context).as("a rule about a change reads on the caller's context").isNotNull();
        return flowId.equals(PAIRED)
                ? new DeclaredMasterFacts.Facts(Optional.of(SideLabel.A), true)
                : new DeclaredMasterFacts.Facts(Optional.of(SideLabel.A), false);
    };

    private final FlowConfigValidator validator = validatorOver(facts);

    /**
     * The {@code mappings} section is registered beside this one because CR-15
     * is a rule about where a winner's value could go, and that is written
     * there: a registry holding only {@code master} would refuse every document
     * this rule is about for declaring a section nothing owns.
     */
    private static FlowConfigValidator validatorOver(DeclaredMasterFacts facts) {
        return new FlowConfigValidator(
                SectionSchemaRegistry.of(
                        MasterSections.master(facts),
                        MappingSections.mappings(EnumDictionaryFields.none())),
                DeployedConnectors.unknown());
    }

    /** Only the violations this capability's section raised. */
    private static List<ConfigViolation> ofMaster(List<ConfigViolation> violations) {
        return violations.stream()
                .filter(violation -> MasterSections.MASTER_KEY.equals(violation.source()))
                .toList();
    }

    @Test
    @DisplayName("CR-10: the declaration is a flow-level section under this capability's own key")
    void theSectionIsRegisteredPerFlowUnderItsOwnReservedKey() {
        SectionDescriptor section = MasterSections.master(DeclaredMasterFacts.none());

        assertThat(section.key()).isEqualTo(MasterSections.MASTER_KEY);
        assertThat(section.level())
                .as("master is a property of the flow: a flow whose selections disagreed about"
                        + " which side wins a tie is one to split rather than one to configure")
                .isEqualTo(SectionLevel.FLOW);
    }

    @Test
    @DisplayName("CR-10.3: a document declaring no master is accepted and declares no master")
    void aDocumentWithoutTheSectionIsAccepted() {
        JsonNode document = document("");

        assertThat(validator.validate(document)).isEmpty();
        assertThat(MasterSettings.of(FlowConfigEnvelope.of(document))).isEmpty();
    }

    @Test
    @DisplayName("CR-10: a declared side is accepted and read back")
    void aDeclaredSideIsReadBack() {
        JsonNode document = document("\"master\": {\"side\": \"A\"},");

        assertThat(validator.validate(context(), UNPAIRED, document)).isEmpty();
        assertThat(MasterSettings.of(FlowConfigEnvelope.of(document))).contains(SideLabel.A);
    }

    @Test
    @DisplayName("CR-10: the section names one side, so one carrying none is refused")
    void aSectionNamingNoSideIsRefused() {
        // Presence and meaning are made to coincide, as they are for the
        // transfer of deletions: a section that says nothing would have to be
        // read as one of the two readings, and "no master" already has a
        // spelling — no section at all.
        assertThat(validator.validate(context(), UNPAIRED, document("\"master\": {},"))).isNotEmpty();
    }

    @Test
    @DisplayName("CR-10: a side that is not one of the flow's two is refused by name")
    void aSideOutsideTheFlowIsRefused() {
        assertThat(validator.validate(context(), UNPAIRED, document("\"master\": {\"side\": \"C\"},")))
                .isNotEmpty();
    }

    @Test
    @DisplayName("OCC-2: a threshold per field over a window is accepted and read back")
    void theAlertIsAcceptedAndReadBack() {
        JsonNode document = document(
                "\"master\": {\"side\": \"A\", \"alert\": {\"eventsPerField\": 5, \"window\": \"P7D\"}},");

        assertThat(validator.validate(context(), UNPAIRED, document)).isEmpty();
        assertThat(MasterSettings.alertOf(document))
                .contains(new MasterAlert(5, java.time.Duration.ofDays(7)));
    }

    @Test
    @DisplayName("OCC-2.2: no alert key is no threshold, with no default")
    void noAlertIsNoThreshold() {
        assertThat(MasterSettings.alertOf(document("\"master\": {\"side\": \"A\"},"))).isEmpty();
        assertThat(MasterSettings.alertOf(document(""))).isEmpty();
    }

    @Test
    @DisplayName("OCC-2: a threshold without its window is refused — a lifetime count is exceeded for ever")
    void anAlertWithoutAWindowIsRefused() {
        assertThat(validator.validate(context(), UNPAIRED, document(
                "\"master\": {\"side\": \"A\", \"alert\": {\"eventsPerField\": 5}},")))
                .isNotEmpty();
    }

    @Test
    @DisplayName("OCC-2: a threshold below one is refused")
    void aThresholdBelowOneIsRefused() {
        assertThat(validator.validate(context(), UNPAIRED, document(
                "\"master\": {\"side\": \"A\", \"alert\": {\"eventsPerField\": 0, \"window\": \"P7D\"}},")))
                .isNotEmpty();
    }

    @Test
    @DisplayName("OCC-2: a threshold v_flow_health cannot hold as an int is refused, the largest one is not")
    void aThresholdBeyondAnIntIsRefused() {
        assertThat(validator.validate(context(), UNPAIRED, document(
                "\"master\": {\"side\": \"A\", \"alert\": {\"eventsPerField\": 2147483648, \"window\": \"P7D\"}},")))
                .isNotEmpty();
        assertThat(validator.validate(context(), UNPAIRED, document(
                "\"master\": {\"side\": \"A\", \"alert\": {\"eventsPerField\": 2147483647, \"window\": \"P7D\"}},")))
                .isEmpty();
    }

    @Test
    @DisplayName("OCC-2: a window component of more than six digits is refused — the view could not subtract it")
    void aWindowTooLongToSubtractIsRefused() {
        for (String window : List.of("P1000000D", "PT1000000H", "PT1000000M", "PT1000000S")) {
            JsonNode document = document(
                    "\"master\": {\"side\": \"A\", \"alert\": {\"eventsPerField\": 5, \"window\": \""
                            + window + "\"}},");
            assertThat(validator.validate(context(), UNPAIRED, document)).as("window %s", window).isNotEmpty();
            assertThat(MasterSettings.alertOf(document)).as("window %s", window).isEmpty();
        }
        assertThat(validator.validate(context(), UNPAIRED, document(
                "\"master\": {\"side\": \"A\", \"alert\": {\"eventsPerField\": 5,"
                        + " \"window\": \"P999999DT999999H999999M999999S\"}},")))
                .isEmpty();
    }

    @Test
    @DisplayName("OCC-2: a window that is not a positive ISO-8601 duration of days and time is refused")
    void aWindowThatIsNotADurationIsRefused() {
        for (String window : List.of("7 days", "P", "PT", "P0D", "P1M", "P1Y")) {
            assertThat(validator.validate(context(), UNPAIRED, document(
                    "\"master\": {\"side\": \"A\", \"alert\": {\"eventsPerField\": 5, \"window\": \""
                            + window + "\"}},")))
                    .as("window %s", window)
                    .isNotEmpty();
        }
    }

    @Test
    @DisplayName("OCC-2.3: an alert outside the master section is refused by name as unknown")
    void anAlertOutsideMasterIsRefused() {
        List<ConfigViolation> violations = validator.validate(context(), UNPAIRED, document(
                "\"alert\": {\"eventsPerField\": 5, \"window\": \"P7D\"},"));

        assertThat(violations.toString()).contains("alert");
    }

    @Test
    @DisplayName("CR-14: a threshold under any other key is refused by name")
    void theThresholdKeyIsRefusedByName() {
        List<ConfigViolation> violations = validator.validate(context(), UNPAIRED,
                document("\"master\": {\"side\": \"A\", \"resolutionThreshold\": 10},"));

        assertThat(violations).isNotEmpty();
        assertThat(violations.toString())
                .as("the threshold has one spelling, alert, read by v_flow_health and by the"
                        + " tick's WARN (OCC-2); a second key beside it would be read by nobody")
                .contains("resolutionThreshold");
    }

    @Test
    @DisplayName("CR-10.2: the declared side may change while the flow has no pair")
    void theDeclaredSideMayChangeBeforeTheFirstPair() {
        assertThat(validator.validate(context(), UNPAIRED, document("\"master\": {\"side\": \"B\"},")))
                .as("there is nothing to rebase, so this is an ordinary edit of the document")
                .isEmpty();
    }

    @Test
    @DisplayName("CR-10.1: the declared side may not change once the flow has a pair")
    void theDeclaredSideMayNotChangeOnceAPairExists() {
        List<ConfigViolation> violations =
                ofMaster(validator.validate(context(), PAIRED, document("\"master\": {\"side\": \"B\"},")));

        assertThat(violations).isNotEmpty();
        assertThat(violations.toString())
                .as("the violation names the section and both sides, because an operator"
                        + " reading it has to see what it was and what it would become")
                .contains(MasterSections.MASTER_KEY).contains("A").contains("B");
    }

    @Test
    @DisplayName("CR-10.1: it is a rule about a change — re-saving the same side is accepted")
    void resavingTheSameSideIsAccepted() {
        assertThat(validator.validate(context(), PAIRED, document("\"master\": {\"side\": \"A\"},")))
                .as("the stored and the saved document agree, so nothing changes and nothing"
                        + " would be rebased; this is also why startup validation passes")
                .isEmpty();
    }

    @Test
    @DisplayName("CR-10: declaring master for the first time is accepted however many pairs there are")
    void declaringMasterForTheFirstTimeIsAccepted() {
        FlowConfigValidator validator = validatorOver(
                (context, flowId) -> new DeclaredMasterFacts.Facts(Optional.empty(), true));

        assertThat(validator.validate(context(), PAIRED, document("\"master\": {\"side\": \"A\"},")))
                .as("every flow this capability was built for already has pairs — refusing the"
                        + " first declaration would leave it with no customer at all")
                .isEmpty();
    }

    @Test
    @DisplayName("CR-10.1: dropping the section on a paired flow is the same change by two saves")
    void droppingTheSectionOnAPairedFlowIsRefused() {
        assertThat(validator.validate(context(), PAIRED, document("")))
                .as("accepted, A -> none -> B would walk round the rule in two saves, and the"
                        + " second save would look like a first declaration")
                .isNotEmpty();
    }

    @Test
    @DisplayName("CR-15.1: master on a side the flow does not poll is refused")
    void masterOnAnUnpolledSideIsRefused() {
        // An unpolled side keeps its read and the opposite side's write as
        // dormant configuration (SEL-4), so nothing of `mappings` objects here
        // and the only rule this document breaks is this one.
        List<ConfigViolation> violations = ofMaster(validator.validate(context(), UNPAIRED, read("""
                {"sides": {"A": {"connector": "own-system", "own": true, "polled": false},
                           "B": {"connector": "jira"}},
                 "master": {"side": "A"},
                 "selections": {"task": {"mappings": {
                    "A": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "name", "expression": "name"}]},
                          "write": {"title": [{"nativeField": "name", "expression": "$"}]}},
                    "B": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "summary", "expression": "summary"}]},
                          "write": {"title": [{"nativeField": "summary", "expression": "$"}]}}}}}}""")));

        assertThat(violations).isNotEmpty();
        assertThat(violations.toString())
                .as("the violation names the section, the selection and both sides: it declares"
                        + " a winner whose value has nowhere to be written, and the divergence"
                        + " stays exactly where it was without master")
                .contains(MasterSections.MASTER_KEY).contains("task").contains("A").contains("B");
    }

    @Test
    @DisplayName("CR-15.2: master on a side whose counterpart declares no write is refused")
    void masterWhoseCounterpartWritesNothingIsRefused() {
        // MAP-22 refuses the same document on its own ground — a polled side
        // with nowhere to carry — and that overlap is the point: this rule is
        // the same argument met from the master's side, so the assertion is
        // about this section's own violation rather than about the count.
        List<ConfigViolation> violations = ofMaster(validator.validate(context(), UNPAIRED, read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "master": {"side": "B"},
                 "selections": {"task": {"mappings": {
                    "A": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "name", "expression": "name"}]}},
                    "B": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "summary", "expression": "summary"}]},
                          "write": {"title": [{"nativeField": "summary", "expression": "$"}]}}}}}}""")));

        assertThat(violations).isNotEmpty();
        assertThat(violations.toString()).contains(MasterSections.MASTER_KEY).contains("task");
    }

    @Test
    @DisplayName("CR-15.3: a mapping expression that does not compile is reported once, by mappings, and not under /master")
    void anUncompilableMappingIsNotAViolationOfMaster() {
        // #89: CR-15 reads the mapping to ask whether a direction is open, and
        // building it compiles every expression. A typo there is `mappings`'
        // own violation, located at the expression; repeated under /master it
        // sends the analyst to a section the typo has nothing to do with.
        List<ConfigViolation> violations = validator.validate(context(), UNPAIRED, read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "master": {"side": "B"},
                 "selections": {"task": {"mappings": {
                    "A": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "name", "expression": "name"}]},
                          "write": {"title": [{"nativeField": "name", "expression": "$"}]}},
                    "B": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "summary", "expression": "$mapEnum("}]},
                          "write": {"title": [{"nativeField": "summary", "expression": "$"}]}}}}}}"""));

        assertThat(violations)
                .as("the typo is reported where it is")
                .anySatisfy(violation -> assertThat(violation.path())
                        .isEqualTo("/selections/task/mappings/B/read/title/0/expression"));
        assertThat(ofMaster(violations))
                .as("a check that cannot be applied because another section is broken stays silent"
                        + " rather than complaining about its own section")
                .isEmpty();
    }

    @Test
    @DisplayName("CR-15.3: a broken mapping in one selection does not hide the refusal in another")
    void anUncompilableSelectionDoesNotSilenceTheRuleForTheOthers() {
        List<ConfigViolation> violations = ofMaster(validator.validate(context(), UNPAIRED, read("""
                {"sides": {"A": {"connector": "own-system", "own": true, "polled": false},
                           "B": {"connector": "jira"}},
                 "master": {"side": "A"},
                 "selections": {
                  "broken": {"mappings": {
                    "A": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "name", "expression": "$mapEnum("}]}},
                    "B": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "summary", "expression": "summary"}]},
                          "write": {"title": [{"nativeField": "summary", "expression": "$"}]}}}},
                  "task": {"mappings": {
                    "A": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "name", "expression": "name"}]},
                          "write": {"title": [{"nativeField": "name", "expression": "$"}]}},
                    "B": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "summary", "expression": "summary"}]},
                          "write": {"title": [{"nativeField": "summary", "expression": "$"}]}}}}}}""")));

        assertThat(violations).hasSize(1);
        assertThat(violations.toString()).contains("'task'").doesNotContain("'broken'");
    }

    @Test
    @DisplayName("CR-15: a document declaring no master is never refused for either reason")
    void aDocumentWithoutMasterIsNotSubjectToEitherRefusal() {
        FlowConfigValidator validator = validatorOver(
                (context, flowId) -> new DeclaredMasterFacts.Facts(Optional.empty(), true));

        assertThat(validator.validate(context(), PAIRED, read("""
                {"sides": {"A": {"connector": "own-system", "own": true, "polled": false},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {}}}""")))
                .as("a flow that never declared a master has no rule of this capability's to"
                        + " break — CR-15 is about a declaration, and there is none")
                .isEmpty();
    }

    private static JsonNode document(String masterSection) {
        return read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 %s
                 "selections": {"task": {"mappings": {
                    "A": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "name", "expression": "name"}]},
                          "write": {"title": [{"nativeField": "name", "expression": "$"}]}},
                    "B": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "summary", "expression": "summary"}]},
                          "write": {"title": [{"nativeField": "summary", "expression": "$"}]}}}}}}"""
                .formatted(masterSection));
    }

    /**
     * The unit of work a rule about a change reads on. This test drives the
     * validator alone and touches no database, so the context is a bare jOOQ
     * one the stub above only checks the presence of — what matters here is
     * that a caller naming a flow also names where to read it, which is the
     * shape the save path's transaction arrives in (see {@code ValidatedFlow}).
     */
    private static DSLContext context() {
        return DSL.using(SQLDialect.POSTGRES);
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
