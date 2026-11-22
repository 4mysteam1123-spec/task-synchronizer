package org.tasksyncronizer.core.initialload;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.CanonFieldChange;
import org.tasksyncronizer.core.connector.EntityDraft;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.dryrun.DryRunOutcome;
import org.tasksyncronizer.core.dryrun.DryRunReport;
import org.tasksyncronizer.core.dryrun.DryRunRequest;
import org.tasksyncronizer.core.dryrun.DryRunDictionaries;
import org.tasksyncronizer.core.dryrun.DryRunUsers;
import org.tasksyncronizer.core.dryrun.FieldStatus;
import org.tasksyncronizer.core.dryrun.MappingDryRun;
import org.tasksyncronizer.core.dryrun.RecordUnderTest;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * One record, carried through the transfer path and through a dry run over the
 * same document, has to come out the same (DRY-14.1).
 *
 * <p>This does not replace the extraction it guards — both paths already call
 * {@link org.tasksyncronizer.core.mapping.MappingComputer}, which is what makes
 * them one answer (D135). What it watches is the seam the extraction cannot
 * close: the order fields end up in, and the fields each path leaves out of a
 * creation for reasons of its own — a link (D29), a cross-flow lookup (D118), a
 * field with no write channel (MAP-18.2).
 *
 * <p>Deliberately compared on the <em>creation draft</em>. That is the shape
 * whose contents differ from an update patch, and the one an operator reads to
 * find out whether a record would be created at all.
 */
class DryRunMatchesTheTransferTest extends AbstractInitialLoadPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";

    /**
     * Side B (jira) is read and side A (the own system) is written — the same
     * shape the rest of this package's fixtures use, and with a field the
     * receiving side does not write at all, so "what a creation leaves out" is
     * actually exercised.
     */
    private static final String DOCUMENT = """
            {"sides": {"A": {"connector": "own-system", "own": true},
                       "B": {"connector": "jira"}},
             "selections": {"task": {"mappings": {
                "A": {"enumMap": {"phases": {"todo": "OPEN", "doing": "IN_PROGRESS"}},
                      "canonFields": {
                        "title": {"kind": "scalar"},
                        "status": {"kind": "enum", "enumTable": "phases"},
                        "reportedBy": {"kind": "scalar"},
                        "parent": {"kind": "link", "cardinality": "one"}
                      },
                      "read": {},
                      "write": {
                        "title": [{"nativeField": "name", "expression": "$"}],
                        "status": [{"nativeField": "phase", "expression": "$mapEnum($, 'phases', true)"}],
                        "parent": [{"nativeField": "parentId", "expression": "$"}]
                      }},
                "B": {"enumMap": {"states": {"open": "OPEN", "in-progress": "IN_PROGRESS"}},
                      "canonFields": {
                        "title": {"kind": "scalar"},
                        "status": {"kind": "enum", "enumTable": "states"},
                        "reportedBy": {"kind": "scalar"},
                        "parent": {"kind": "link", "cardinality": "one"}
                      },
                      "read": {
                        "title": [{"nativeField": "summary", "expression": "summary"}],
                        "status": [{"nativeField": "state", "expression": "$mapEnum(state, 'states')"}],
                        "reportedBy": [{"nativeField": "reporter", "expression": "reporter"}],
                        "parent": [{"nativeField": "epic", "expression": "epic"}]
                      },
                      "write": {}}}}}}""";

    private static final String RECORD = """
            {"summary": "an issue", "state": "open", "reporter": "kim", "epic": "EXT-9"}""";

    private final FlowConfigRepository configs = new FlowConfigRepository();

    @Test
    void theCreationDraftOfTheTransferIsTheCreationDraftOfTheDryRun() {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, json(DOCUMENT), 0);
        Recording target = new Recording();

        new LoadCounterpartCreator(
                configs,
                Connectors.of(Map.of("own-system", target, "jira", target)),
                UserIdentityResolvers.empty(),
                // No pair dictionary in this fixture, which is the specified
                // state and not a stand-in: both paths then resolve through what
                // the document declares inline, and the point of the test is
                // that they resolve through the same thing (MAP-3, DRY-14).
                EnumDictionaries.empty(),
                CrossFlowValueSource.noSubscriptions(),
                new RevisionReplayProgressRepository(),
                (ctx, incident) -> { })
                .create(new LoadedRecord(flowId, TASK, SideLabel.B, entity()),
                        UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        DryRunReport report = dryRunOf(flowId, target);

        assertThat(written(report))
                .as("the same fields in the same order, with the same native addresses and values")
                .isEqualTo(written(target.draft()));
    }

    @Test
    void aLinkIsLeftOutOfBothAndTheDryRunSaysWhy() {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, json(DOCUMENT), 0);
        Recording target = new Recording();

        new LoadCounterpartCreator(
                configs,
                Connectors.of(Map.of("own-system", target, "jira", target)),
                UserIdentityResolvers.empty(),
                // No pair dictionary in this fixture, which is the specified
                // state and not a stand-in: both paths then resolve through what
                // the document declares inline, and the point of the test is
                // that they resolve through the same thing (MAP-3, DRY-14).
                EnumDictionaries.empty(),
                CrossFlowValueSource.noSubscriptions(),
                new RevisionReplayProgressRepository(),
                (ctx, incident) -> { })
                .create(new LoadedRecord(flowId, TASK, SideLabel.B, entity()),
                        UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(target.draft().values()).extracting(CanonFieldChange.ResolvedValue::canonField)
                .doesNotContain("parent");
        assertThat(dryRunOf(flowId, target).create())
                .filteredOn(field -> field.canonField().equals("parent"))
                .singleElement()
                .satisfies(field -> assertThat(field.status())
                        .as("the transfer is silent about it; a run that were silent too would read"
                                + " as a link mapping that does not work")
                        .isEqualTo(FieldStatus.LINK_ATTACHED_BY_ITS_OWN_PHASE));
    }

    private DryRunReport dryRunOf(UUID flowId, Recording source) {
        DryRunOutcome outcome = new MappingDryRun(
                Connectors.of(Map.of("own-system", source, "jira", source)),
                DryRunUsers.empty(),
                DryRunDictionaries.none(),
                (flow, side, links) -> List.of(),
                CrossFlowValueSource.noSubscriptions())
                .run(new DryRunRequest(flowId, json(DOCUMENT), TASK, SideLabel.B,
                        RecordUnderTest.byId("EXT-1")));

        assertThat(outcome).isInstanceOf(DryRunOutcome.Computed.class);
        return ((DryRunOutcome.Computed) outcome).report();
    }

    /** The written fields of a dry run's creation draft, in the order it produced them. */
    private static List<String> written(DryRunReport report) {
        return report.create().stream()
                .filter(field -> field.status() == FieldStatus.VALUE)
                .map(field -> field.canonField() + " -> " + field.nativeFields() + " = " + field.value())
                .toList();
    }

    /** The same, out of the draft the transfer actually handed the receiving system. */
    private static List<String> written(EntityDraft draft) {
        return draft.values().stream()
                .map(value -> value.canonField() + " -> " + List.of(value.nativeField())
                        + " = " + value.nativeValue())
                .toList();
    }

    private static ExternalEntity entity() {
        return new ExternalEntity("EXT-1", Instant.parse("2026-01-01T00:00:00Z"), false, json(RECORD));
    }

    private static JsonNode json(String text) {
        try {
            return MAPPER.readTree(text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Serves the record to the dry run and records what the transfer asked it to
     * create — one object, because both paths must see the same system.
     */
    private static final class Recording extends FakeConnectorBase {

        private final List<EntityDraft> drafts = new ArrayList<>();

        EntityDraft draft() {
            assertThat(drafts).hasSize(1);
            return drafts.get(0);
        }

        @Override
        public String create(EntityDraft draft) {
            drafts.add(draft);
            return "own-" + drafts.size();
        }

        @Override
        public Optional<ExternalEntity> get(String id) {
            return Optional.of(entity());
        }
    }
}
