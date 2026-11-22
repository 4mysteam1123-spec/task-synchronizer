package org.tasksyncronizer.core.operatorconsole;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The three closed vocabularies this capability keeps are closed in two places
 * at once — a Java enum and a {@code check} constraint — and neither is derived
 * from the other.
 *
 * <p>A value added to one alone fails nowhere until a row carrying it is
 * inserted: in production that is a report that cannot be filed at the moment
 * something has already gone wrong, or a decision an operator took that is
 * silently never applied. Which is exactly the outcome D70 and {@code
 * ResolutionAction}'s own javadoc name as the thing a centralized vocabulary
 * exists to prevent.
 */
class ClosedVocabulariesMatchTheSchemaTest extends AbstractOperatorConsolePostgresTest {

    private static Set<String> constraintValues(String constraint) {
        String definition = dsl()
                .resultQuery("select pg_get_constraintdef(oid) from pg_constraint where conname = ?",
                        constraint)
                .fetchOne(0, String.class);
        assertThat(definition).as("constraint %s exists", constraint).isNotNull();

        Matcher quoted = Pattern.compile("'([A-Z_]+)'").matcher(definition);
        Set<String> values = new java.util.LinkedHashSet<>();
        while (quoted.find()) {
            values.add(quoted.group(1));
        }
        return values;
    }

    private static Set<String> namesOf(Enum<?>[] values) {
        return Arrays.stream(values).map(Enum::name).collect(Collectors.toCollection(java.util.LinkedHashSet::new));
    }

    @Test
    @DisplayName("OPS-5.3: BOTH_SIDES_DIVERGED is in the vocabulary and in the column that stores it")
    void everyClassifierIsStorable() {
        assertThat(namesOf(IncidentClassifier.values()))
                .contains("BOTH_SIDES_DIVERGED")
                .contains("DELETE_CONTESTED")
                .contains("REREAD_FAILED")
                .isEqualTo(constraintValues("sync_incident_classifier_is_known"));
    }

    @Test
    @DisplayName("OPS-5.4: DELETE_CONTESTED names why, and neither the record nor a canonical field")
    void aContestedDeletionNamesTheReasonRatherThanTheRecordOrAField() {
        // A deletion is not about a field, so the detail carries none — and the
        // code is its own rather than folded onto BOTH_SIDES_DIVERGED, because
        // v_incidents_by_cause groups by cause: "diverged on status" and "one
        // side vanished" are two different pieces of work for an operator and
        // one threshold counting them together (OPS-11). The record is named by
        // the row's external-id columns and not by the detail, which is hashed
        // into the fingerprint: a number there gave every pair a cause of its
        // own, and the threshold was never reached (DEL-7, OPS-4).
        assertThat(IncidentClassifier.DELETE_CONTESTED.admitsField("errorType")).isTrue();
        assertThat(IncidentClassifier.DELETE_CONTESTED.admitsField("identifier")).isFalse();
        assertThat(IncidentClassifier.DELETE_CONTESTED.admitsField("canonField")).isFalse();
    }

    @Test
    @DisplayName("OPS-8.4: REWIND_WATERMARK is a form of decision the table admits")
    void everyResolutionActionIsStorable() {
        assertThat(namesOf(ResolutionAction.values()))
                .contains("REWIND_WATERMARK")
                .contains("TAKE_SIDE", "CARRY_DELETION", "RESTORE_RECORD", "REREAD_PAIR")
                .isEqualTo(constraintValues("resolution_action_is_known"));
    }

    @Test
    @DisplayName("DEC-7: a decision's outcome is a closed vocabulary the table admits")
    void everyDecisionOutcomeIsStorable() {
        assertThat(namesOf(DecisionOutcome.values()))
                .containsExactly("APPLIED", "STALE", "REFUSED")
                .isEqualTo(constraintValues("resolution_outcome_is_known"));
    }

    @Test
    @DisplayName("DEC-4: a restore on an operator's word is a reason the journal of former numbers admits")
    void everyRestoreReasonIsStorable() {
        assertThat(namesOf(org.tasksyncronizer.core.pair.RestoreReason.values()))
                .contains("OPERATOR_RESTORE")
                .isEqualTo(constraintValues("former_external_id_reason_is_known"));
    }

    @Test
    @DisplayName("DEC-8: what an operator's decision destroyed is a kind the journal admits")
    void everyJournalKindIsStorable() {
        assertThat(namesOf(org.tasksyncronizer.core.changeapplication.DiscardedValue.Kind.values()))
                .contains("OPERATOR_CHOICE", "OPERATOR_DELETION")
                .isEqualTo(constraintValues("discarded_value_kind_is_known"));
    }

    @Test
    @DisplayName("APL-7: a rewound watermark is an entry the journal admits")
    void everyJournalActionIsStorable() {
        assertThat(namesOf(JournalAction.values()))
                .contains("WATERMARK_REWOUND")
                .isEqualTo(constraintValues("operator_journal_action_is_known"));
    }

    @Test
    @DisplayName("BOTH_SIDES_DIVERGED names one diverged field, and nothing per-pair")
    void divergenceNamesOneField() {
        assertThat(IncidentClassifier.BOTH_SIDES_DIVERGED.admitsField("canonField")).isTrue();
        assertThat(IncidentClassifier.CONCURRENT_MODIFICATION.admitsField("canonField")).isFalse();
        assertThat(DetailField.byKey("canonFields"))
                .as("a set of fields varies from pair to pair, and a cause detail is hashed into"
                        + " the fingerprint the threshold groups by (OPS-4) — so the key that"
                        + " carried one is gone rather than left for the next raiser to fill")
                .isEmpty();
    }
}
