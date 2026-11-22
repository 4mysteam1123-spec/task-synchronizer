package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.tasksyncronizer.core.mapping.MappingTestSides.NO_REGISTRIES;
import static org.tasksyncronizer.core.mapping.MappingTestSides.json;
import static org.tasksyncronizer.core.mapping.MappingTestSides.reading;
import static org.tasksyncronizer.core.mapping.MappingTestSides.side;
import static org.tasksyncronizer.core.mapping.MappingTestSides.writing;

/**
 * One canonical field living in different native fields for different
 * categories of record (MAP-19) — the case a single {@code nativeField} per
 * field cannot state, and which a connector would otherwise have to branch on
 * in code (F3, F5).
 *
 * <p>The fixture is the due date of a work item, which is what forced this:
 * {@code Microsoft.VSTS.Scheduling.FinishDate} on one type, {@code TargetDate}
 * on another, {@code DueDate} on the rest.
 */
class ConditionalMappingTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final SideMapping TFS = side("""
            {
              "canonFields": {"due_date": {"kind": "scalar"}, "type": {"kind": "scalar"}},
              "read": {
                "due_date": [
                  {"when": "`System.WorkItemType` = 'Bug'",
                   "nativeField": "Microsoft.VSTS.Scheduling.FinishDate"},
                  {"when": "`System.WorkItemType` = 'Epic'", "nativeField": "TargetDate"},
                  {"nativeField": "DueDate"}
                ],
                "type": "System.WorkItemType"
              },
              "write": {
                "due_date": [
                  {"when": "type = 'Bug'", "nativeField": "Microsoft.VSTS.Scheduling.FinishDate"},
                  {"when": "type = 'Epic'", "nativeField": "TargetDate"},
                  {"nativeField": "DueDate"}
                ]
              }
            }
            """);

    @Test
    void theFirstMatchingEntryDecidesWhereTheValueIsReadFrom() {
        JsonNode bug = json("""
                {"System.WorkItemType": "Bug",
                 "Microsoft.VSTS.Scheduling.FinishDate": "2026-09-01",
                 "DueDate": "1999-01-01"}
                """);

        MappedField field = reading(TFS, "due_date", bug, NO_REGISTRIES);

        assertThat(field.nativeField())
                .as("MAP-19.1: the entry's native field is what decides where the value comes from")
                .isEqualTo("Microsoft.VSTS.Scheduling.FinishDate");
        assertThat(FieldEvaluation.read(field, bug, NO_REGISTRIES))
                .isInstanceOfSatisfying(MappingOutcome.Resolved.class,
                        resolved -> assertThat(resolved.value().asText()).isEqualTo("2026-09-01"));
    }

    @Test
    void aRecordMatchingNoConditionFallsToTheUnconditionalEntry() {
        JsonNode task = json("""
                {"System.WorkItemType": "Task", "DueDate": "2026-10-15"}
                """);

        MappedField field = reading(TFS, "due_date", task, NO_REGISTRIES);

        assertThat(field.nativeField()).isEqualTo("DueDate");
        assertThat(FieldEvaluation.read(field, task, NO_REGISTRIES))
                .isInstanceOfSatisfying(MappingOutcome.Resolved.class,
                        resolved -> assertThat(resolved.value().asText()).isEqualTo("2026-10-15"));
    }

    @Test
    void theTwoDirectionsBranchOnTheirOwnRepresentation() {
        JsonNode nativeEpic = json("""
                {"System.WorkItemType": "Epic", "TargetDate": "2026-12-31"}
                """);
        JsonNode canonEpic = json("""
                {"type": "Epic", "due_date": "2026-12-31"}
                """);

        assertThat(reading(TFS, "due_date", nativeEpic, NO_REGISTRIES).nativeField())
                .isEqualTo("TargetDate");
        assertThat(writing(TFS, "due_date", canonEpic, NO_REGISTRIES).nativeField())
                .as("MAP-19.2: the write condition reads the canonical record, because the native"
                        + " one does not exist yet and fetching it is what D99 forbids")
                .isEqualTo("TargetDate");
        assertThat(writing(TFS, "due_date", nativeEpic, NO_REGISTRIES).nativeField())
                .as("and the native record is not what a write condition is evaluated over: handed"
                        + " one, it finds no 'type' and falls through to the default")
                .isEqualTo("DueDate");
    }

    @Test
    void applicabilityOnReadDoesNotImplyApplicabilityOnWrite() {
        SideMapping readOnlyForBugs = side("""
                {"canonFields": {"resolution": {"kind": "scalar"}},
                 "read": {"resolution": [{"when": "`System.WorkItemType` = 'Bug'",
                                          "nativeField": "Microsoft.VSTS.Common.Resolution"}]},
                 "write": {"resolution": [{"when": "type = 'Task'",
                                           "nativeField": "Microsoft.VSTS.Common.Resolution"}]}}
                """);
        JsonNode bug = json("""
                {"System.WorkItemType": "Bug", "Microsoft.VSTS.Common.Resolution": "Fixed"}
                """);
        JsonNode canonBug = json("""
                {"type": "Bug", "resolution": "Fixed"}
                """);

        assertThat(reading(readOnlyForBugs, "resolution", bug, NO_REGISTRIES)).isNotNull();
        assertThat(writing(readOnlyForBugs, "resolution", canonBug, NO_REGISTRIES))
                .as("the two sections are independent; a field readable for this record need not be"
                        + " writable for it")
                .isNull();
    }

    @Test
    void aFieldNoEntryAppliedToIsAbsentRatherThanEmptyOrCleared() {
        SideMapping onlyForBugs = side("""
                {"canonFields": {"resolution": {"kind": "scalar"}},
                 "read": {"resolution": [{"when": "`System.WorkItemType` = 'Bug'",
                                          "nativeField": "Microsoft.VSTS.Common.Resolution"}]}}
                """);
        JsonNode task = json("""
                {"System.WorkItemType": "Task", "Microsoft.VSTS.Common.Resolution": "Fixed"}
                """);

        assertThat(reading(onlyForBugs, "resolution", task, NO_REGISTRIES))
                .as("MAP-19.3: the same outcome as an expression that produced nothing (D10) — the"
                        + " field stays out of the canon rather than entering it empty, and nothing"
                        + " about it is sent to either system")
                .isNull();
        assertThat(onlyForBugs.fieldsToRead(task, NO_REGISTRIES)).isEmpty();
    }

    @Test
    void aConditionThatCannotBeEvaluatedLeavesTheFieldAbsentRatherThanFailingTheCycle() {
        SideMapping mapping = side("""
                {"canonFields": {"points": {"kind": "scalar"}},
                 "read": {"points": [{"when": "$number(size) > 3", "nativeField": "StoryPoints"}]}}
                """);
        JsonNode notANumber = json("""
                {"size": "large", "StoryPoints": 8}
                """);

        assertThat(reading(mapping, "points", notANumber, NO_REGISTRIES))
                .as("a condition can hold on one record and fail on the next; taking the flow's whole"
                        + " cycle down over one record's data would be the widest possible response"
                        + " to the least information, and MAP-19.3 already defines a harmless one")
                .isNull();
    }

    @Test
    void theUnconditionalEntryIsUsedWhenTheDiscriminatingFieldIsMissingAltogether() {
        JsonNode noType = json("""
                {"DueDate": "2026-11-11"}
                """);

        assertThat(reading(TFS, "due_date", noType, NO_REGISTRIES).nativeField())
                .isEqualTo("DueDate");
    }
}
