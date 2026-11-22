package org.tasksyncronizer.core.changeapplication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.canon.CanonCodec;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.canon.SnapshotLinks;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.SelectionMapping;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The applying half's decision per field, computed with no write (OCC-5, D135):
 * the outcome of the comparison and the verdict of the tick, for every compared
 * field including the ones that did not move.
 */
class TickVerdictTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final UUID PAIR = UUID.randomUUID();

    private static final String DOCUMENT = """
            {"sides": {"A": {"connector": "own-system", "own": true %s},
                       "B": {"connector": "jira"}},
             "selections": {"task": {"mappings": {
                "A": {"canonFields": {"title": {"kind": "scalar"}, "status": {"kind": "scalar"},
                                      "product": {"kind": "scalar"}},
                      "read": {"title": [{"nativeField": "name", "expression": "name"}],
                               "status": [{"nativeField": "phase", "expression": "phase"}],
                               "product": [{"nativeField": "module", "expression": "module"}]},
                      "write": {"title": [{"nativeField": "name", "expression": "$"}],
                                "status": [{"nativeField": "phase", "expression": "$"}],
                                "product": [{"nativeField": "module", "expression": "$"}]}},
                "B": {"canonFields": {"title": {"kind": "scalar"}, "status": {"kind": "scalar"},
                                      "product": {"kind": "scalar"}},
                      "read": {"title": [{"nativeField": "summary", "expression": "summary"}],
                               "status": [{"nativeField": "state", "expression": "state"}],
                               "product": [{"nativeField": "component", "expression": "component"}]},
                      "write": {"title": [{"nativeField": "summary", "expression": "$"}],
                                "status": [{"nativeField": "state", "expression": "$"}],
                                "product": [{"nativeField": "component", "expression": "$"}]}}}
                %s}}}""";

    @Test
    @DisplayName("OCC-5: each compared field gets the comparison's outcome and the tick's verdict")
    void everyFieldHasAnOutcomeAndAVerdict() {
        List<TickVerdict.ComparedField> fields = verdicts(document("", ""), Optional.of(SideLabel.B),
                Map.of("title", "base", "status", "open", "product", "core"),
                Map.of("title", "edited here", "status", "open", "product", "kernel"),
                Map.of("title", "edited there", "status", "closed", "product", "kernel"));

        assertThat(byField(fields, "title").outcome()).isEqualTo(new ThreeWayOutcome.Diverged());
        assertThat(byField(fields, "title").verdict())
                .isEqualTo(new FieldVerdict.ResolvedByMaster(SideLabel.B, SideLabel.A));
        assertThat(byField(fields, "status").verdict())
                .isEqualTo(new FieldVerdict.Carry(SideLabel.B, SideLabel.A));
        assertThat(byField(fields, "product").verdict()).isEqualTo(new FieldVerdict.CatchUp());
    }

    @Test
    @DisplayName("OCC-5.1: without a master a divergence is a residue presented under NoMasterDeclared")
    void withoutAMasterADivergenceIsAResidue() {
        List<TickVerdict.ComparedField> fields = verdicts(document("", ""), Optional.empty(),
                Map.of("title", "base"), Map.of("title", "here"), Map.of("title", "there"));

        assertThat(byField(fields, "title").verdict())
                .isEqualTo(new FieldVerdict.Residual(UnresolvedBecause.NO_MASTER_DECLARED, true));
    }

    @Test
    @DisplayName("OCC-5: an unmoved field is listed with nothing owed, and the hashes are the corners compared")
    void anUnmovedFieldIsListed() {
        List<TickVerdict.ComparedField> fields = verdicts(document("", ""), Optional.empty(),
                Map.of("title", "base"), Map.of("title", "base"), Map.of("title", "base"));

        TickVerdict.ComparedField title = byField(fields, "title");
        assertThat(title.verdict()).isEqualTo(new FieldVerdict.Nothing());
        assertThat(title.snapshot()).isEqualTo(CanonCodec.hashFieldValue(TextNode.valueOf("base")));
        assertThat(title.sideA().hash()).isEqualTo(title.snapshot());
    }

    @Test
    @DisplayName("CR-16.2: master's win expressed as an absence stays a residue")
    void masterWinningByAnAbsenceIsAResidue() {
        List<TickVerdict.ComparedField> fields = verdicts(document("", ""), Optional.of(SideLabel.B),
                Map.of("title", "base", "product", "core"),
                Map.of("title", "base", "product", "drivers"),
                Map.of("title", "base"));

        assertThat(byField(fields, "product").verdict())
                .isEqualTo(new FieldVerdict.Residual(UnresolvedBecause.MASTER_WINS_BY_ABSENCE, true));
    }

    @Test
    @DisplayName("APL-13: a change out of an unpolled side is not carried, and says why")
    void aChangeOutOfAnUnpolledSideIsNotCarried() {
        List<TickVerdict.ComparedField> fields = verdicts(document(", \"polled\": false", ""),
                Optional.empty(),
                Map.of("title", "base"), Map.of("title", "edited here"), Map.of("title", "base"));

        assertThat(byField(fields, "title").verdict()).isEqualTo(new FieldVerdict.NotCarried(
                SideLabel.A, SideLabel.B, FieldVerdict.Closure.DIRECTION_CLOSED));
    }

    @Test
    @DisplayName("CD-7: a change a skip rule suppresses is not carried, and says why")
    void aChangeASkipRuleSuppressesIsNotCarried() {
        List<TickVerdict.ComparedField> fields = verdicts(
                document("", ", \"skipRules\": [{\"condition\": \"true\", \"appliesTo\": \"toOwn\"}]"),
                Optional.empty(),
                Map.of("title", "base"), Map.of("title", "base"), Map.of("title", "edited there"));

        assertThat(byField(fields, "title").verdict()).isEqualTo(new FieldVerdict.NotCarried(
                SideLabel.B, SideLabel.A, FieldVerdict.Closure.SKIP_RULE));
    }

    private static List<TickVerdict.ComparedField> verdicts(
            JsonNode document, Optional<SideLabel> master, Map<String, String> snapshot,
            Map<String, String> a, Map<String, String> b) {

        FlowConfigEnvelope envelope = FlowConfigEnvelope.of(document);
        SelectionMapping mapping = SelectionMapping.of(envelope, "task");
        SideState onA = SideState.of(SideLabel.A, SideState.readableFieldsOf(mapping.side(SideLabel.A)), values(a));
        SideState onB = SideState.of(SideLabel.B, SideState.readableFieldsOf(mapping.side(SideLabel.B)), values(b));
        return TickVerdict.of(snapshotOf(snapshot), onA, onB,
                SideLinks.noneOf(SideLabel.A, java.util.Set.of()),
                SideLinks.noneOf(SideLabel.B, java.util.Set.of()),
                Map.of(), mapping, envelope, master,
                side -> MAPPER.createObjectNode());
    }

    private static TickVerdict.ComparedField byField(List<TickVerdict.ComparedField> fields, String name) {
        return fields.stream().filter(field -> field.canonField().equals(name)).findFirst().orElseThrow();
    }

    private static Map<String, JsonNode> values(Map<String, String> raw) {
        Map<String, JsonNode> values = new LinkedHashMap<>();
        raw.forEach((field, value) -> values.put(field, TextNode.valueOf(value)));
        return values;
    }

    private static EntityPairSnapshot snapshotOf(Map<String, String> raw) {
        Map<String, JsonNode> fields = values(raw);
        Map<String, String> hashes = new LinkedHashMap<>();
        fields.forEach((field, value) -> hashes.put(field, CanonCodec.hashFieldValue(value)));
        return new EntityPairSnapshot(PAIR, fields, hashes, SnapshotLinks.notWritten(), 1);
    }

    private static JsonNode document(String sideAFlags, String selectionSections) {
        try {
            return MAPPER.readTree(DOCUMENT.formatted(sideAFlags, selectionSections));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
