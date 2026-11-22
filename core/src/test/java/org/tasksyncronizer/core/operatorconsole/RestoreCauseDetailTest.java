package org.tasksyncronizer.core.operatorconsole;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The details of the two causes {@code entity-restore} raises, and the one thing
 * both must not carry: the record's number (OPS-28, DEL-7).
 *
 * <p>A detail is hashed whole into the fingerprint the threshold groups by
 * (OPS-4), and the threshold counts distinct pairs <em>within</em> a
 * fingerprint (OPS-11). A number in the detail gives every pair a cause of its
 * own, and a hundred restores — or a hundred contested deletions — never reach
 * a threshold at all.
 */
class RestoreCauseDetailTest {

    @Test
    @DisplayName("OPS-28.2: ENTITY_RESTORED refuses a record's identifier in its detail")
    void anEntityRestoredDetailCarriesNoIdentifier() {
        assertThatThrownBy(() -> IncidentDetail.of(IncidentClassifier.ENTITY_RESTORED,
                Map.of("identifier", "4711", "errorType", "MasterRestore")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("OPS-28: ENTITY_RESTORED names the side and the reason")
    void anEntityRestoredDetailNamesTheSideAndTheReason() {
        IncidentDetail detail = IncidentDetail.of(IncidentClassifier.ENTITY_RESTORED,
                Map.of("side", "A", "errorType", "MasterRestore"));

        assertThat(detail.fields()).containsEntry("side", "A").containsEntry("errorType", "MasterRestore");
    }

    @Test
    @DisplayName("OPS-28.1: a hundred restores of one side for one reason are one cause")
    void restoresOfOneSideForOneReasonShareAFingerprint() {
        IncidentDetail first = IncidentDetail.of(IncidentClassifier.ENTITY_RESTORED,
                Map.of("side", "A", "errorType", "MasterRestore"));
        IncidentDetail hundredth = IncidentDetail.of(IncidentClassifier.ENTITY_RESTORED,
                Map.of("side", "A", "errorType", "MasterRestore"));

        assertThat(hundredth.fingerprint()).isEqualTo(first.fingerprint());
    }

    @Test
    @DisplayName("DEL-7: DELETE_CONTESTED refuses a record's identifier in its detail")
    void aContestedDeletionCarriesNoIdentifier() {
        assertThatThrownBy(() -> IncidentDetail.of(IncidentClassifier.DELETE_CONTESTED,
                Map.of("identifier", "4711", "errorType", "SurvivorMoved")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("DEL-7: two reasons of a contested deletion are two causes")
    void twoReasonsAreTwoCauses() {
        assertThat(IncidentDetail.of(IncidentClassifier.DELETE_CONTESTED,
                        Map.of("errorType", "SurvivorMoved")).fingerprint())
                .isNotEqualTo(IncidentDetail.of(IncidentClassifier.DELETE_CONTESTED,
                        Map.of("errorType", "RestoreNotEnabled")).fingerprint());
    }
}
