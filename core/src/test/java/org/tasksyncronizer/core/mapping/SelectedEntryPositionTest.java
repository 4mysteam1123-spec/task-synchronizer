package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.tasksyncronizer.core.mapping.MappingTestSides.NO_REGISTRIES;
import static org.tasksyncronizer.core.mapping.MappingTestSides.json;
import static org.tasksyncronizer.core.mapping.MappingTestSides.reading;
import static org.tasksyncronizer.core.mapping.MappingTestSides.side;
import static org.tasksyncronizer.core.mapping.MappingTestSides.writing;

/**
 * Which entry of a field's list was the one that applied, as a position rather
 * than as a value (DRY-4, DRY-14, IL-19).
 *
 * <p>The selection already knows it — {@code SideMapping} walks the entries in
 * order and stops at the first whose condition holds (MAP-19) — and today
 * throws it away, so the only reader that needs it (a dry run pointing an
 * analyst at the line that fired) would have to parse the document a second
 * time and re-derive the choice. The position therefore travels on the answer
 * the selection already gives.
 *
 * <p>Deliberately <em>not</em> on {@link MappingEntry}: a parsed entry is the
 * configuration, shared by every record of every transfer, and the position is
 * a property of one selection for one record.
 */
class SelectedEntryPositionTest {

    private static final SideMapping TFS = side("""
            {
              "canonFields": {"due_date": {"kind": "scalar"}, "type": {"kind": "scalar"}},
              "read": {
                "due_date": [
                  {"when": "`System.WorkItemType` = 'Bug'", "nativeField": "FinishDate"},
                  {"when": "`System.WorkItemType` = 'Epic'", "nativeField": "TargetDate"},
                  {"nativeField": "DueDate"}
                ],
                "type": "System.WorkItemType"
              },
              "write": {
                "due_date": [
                  {"when": "type = 'Bug'", "nativeField": "FinishDate"},
                  {"nativeField": "DueDate"}
                ]
              }
            }
            """);

    @Test
    void theAppliedReadEntryCarriesItsPositionInTheFieldsList() {
        JsonNode epic = json("""
                {"System.WorkItemType": "Epic", "TargetDate": "2026-09-01"}
                """);

        MappedField field = reading(TFS, "due_date", epic, NO_REGISTRIES);

        assertThat(field.entryPosition())
                .as("the second entry applied, and its position is what points at it in the document")
                .isEqualTo(1);
    }

    @Test
    void theUnconditionalFallbackCarriesItsOwnPosition() {
        JsonNode task = json("""
                {"System.WorkItemType": "Task", "DueDate": "2026-10-15"}
                """);

        assertThat(reading(TFS, "due_date", task, NO_REGISTRIES).entryPosition()).isEqualTo(2);
    }

    @Test
    void aWriteEntryCarriesItsPositionInTheWriteSection() {
        JsonNode canon = json("""
                {"type": "Bug", "due_date": "2026-09-01"}
                """);

        assertThat(writing(TFS, "due_date", canon, NO_REGISTRIES).entryPosition()).isZero();
    }

    @Test
    void aFieldReadWithOneStringShortcutIsAtPositionZero() {
        JsonNode task = json("""
                {"System.WorkItemType": "Task"}
                """);

        assertThat(reading(TFS, "type", task, NO_REGISTRIES).entryPosition()).isZero();
    }

    @Test
    void aCrossFlowLookupHasNoEntryAndSoNoPosition() {
        SideMapping side = side("""
                {
                  "canonFields": {
                    "epic_name": {"kind": "crossFlowLookup", "sourceFlow": "other",
                                  "sourceSelection": "epic", "sourcePath": "fields.name",
                                  "joinBy": "epic_id"}
                  },
                  "read": {},
                  "write": {}
                }
                """);

        MappedField lookup = reading(side, "epic_name", json("{\"epic_id\": \"7\"}"), NO_REGISTRIES);

        assertThat(lookup.entryPosition())
                .as("a lookup declares no read entry (D94, MAP-18.3), so there is no position to point at")
                .isEqualTo(MappedField.NO_ENTRY);
    }
}
