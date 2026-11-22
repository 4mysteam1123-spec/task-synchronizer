package org.tasksyncronizer.core.operatorconsole;

import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tasks 1.7–1.9: the row an operator reads, and the rule that keeps there being
 * one of it per cause rather than one per firing (OPS-4).
 *
 * <p>The volume argument is the whole point. The retry tier (D35) replays the
 * same batch and the tick repeats on a schedule, so a row per firing grows as
 * records × ticks × retries and "ten thousand open incidents" comes to mean one
 * typo. What has to survive that collapse is the two facts an operator asks for
 * — how big it is, and whether the fix took — which is why the count and the
 * last-seen time are columns rather than something derivable from row count.
 */
class SyncIncidentRepositoryTest extends AbstractOperatorConsolePostgresTest {

    private static final Instant NOON = Instant.parse("2026-09-05T12:00:00Z");

    private final SyncIncidentRepository incidents = new SyncIncidentRepository();

    @Test
    void theSameCauseOnTheSamePairIsOneRowWhoseCountGrows() {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "OWN-1");
        RaisedIncident raised = onPair(flowId, pairId, "OWN-1", "title");

        incidents.raise(dsl(), raised, NOON);
        incidents.raise(dsl(), raised, NOON.plusSeconds(60));
        incidents.raise(dsl(), raised, NOON.plusSeconds(120));

        List<SyncIncident> open = incidents.open(dsl(), flowId);
        assertThat(open).singleElement().satisfies(incident -> {
            assertThat(incident.occurrences()).isEqualTo(3);
            assertThat(incident.firstSeenAt()).isEqualTo(NOON);
            assertThat(incident.lastSeenAt()).isEqualTo(NOON.plusSeconds(120));
        });
    }

    @Test
    void theSameCauseOnAnotherPairIsASecondRow() {
        UUID flowId = newFlow();
        UUID first = newPair(flowId, "OWN-1");
        UUID second = newPair(flowId, "OWN-2");

        incidents.raise(dsl(), onPair(flowId, first, "OWN-1", "title"), NOON);
        incidents.raise(dsl(), onPair(flowId, second, "OWN-2", "title"), NOON);

        assertThat(incidents.open(dsl(), flowId)).hasSize(2);
    }

    /**
     * The threshold counts distinct pairs against one cause (OPS-11), so two
     * raisers that assembled the same cause differently would double it —
     * silently, since neither row is wrong on its face. Ordinary serialization
     * does not fix key order; RFC 8785 does, and the fingerprint is what the
     * unique index actually carries.
     */
    @Test
    void oneCauseAssembledInTwoKeyOrdersIsOneRow() {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "OWN-1");

        Map<String, String> oneOrder = new LinkedHashMap<>();
        oneOrder.put("nativeField", "title");
        oneOrder.put("statusCode", "400");
        Map<String, String> theOther = new LinkedHashMap<>();
        theOther.put("statusCode", "400");
        theOther.put("nativeField", "title");

        incidents.raise(dsl(), onPair(flowId, pairId,  "OWN-1",
                IncidentDetail.of(IncidentClassifier.FIELD_MISSING, oneOrder)), NOON);
        incidents.raise(dsl(), onPair(flowId, pairId, "OWN-1",
                IncidentDetail.of(IncidentClassifier.FIELD_MISSING, theOther)), NOON);

        assertThat(incidents.open(dsl(), flowId)).singleElement()
                .satisfies(incident -> assertThat(incident.occurrences()).isEqualTo(2));
    }

    /**
     * D91 names {@code sync_incident} among the places a secret must not reach,
     * and the tempting thing to store — the external system's response body —
     * is exactly where an echoed authorization header or a URL carrying a token
     * arrives. The closed key set is what refuses it, by name, at the point the
     * detail is assembled rather than at the point somebody reads the table.
     */
    @Test
    void aCauseDetailRefusesAFieldThatIsNotDeclaredForItsClassifier() {
        assertThatThrownBy(() -> IncidentDetail.of(
                IncidentClassifier.FIELD_MISSING, Map.of("responseBody", "{\"error\":\"...\"}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("responseBody");
    }

    /** A refusal, classified: the code and the field, and nothing of the body. */
    @Test
    void aRefusalIsStoredAsClassifiedFieldsOnly() {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "OWN-1");

        incidents.raise(dsl(), onPair(flowId, pairId, "OWN-1", IncidentDetail.of(
                IncidentClassifier.FIELD_MISSING,
                Map.of("statusCode", "400", "nativeField", "titel"))), NOON);

        assertThat(incidents.open(dsl(), flowId)).singleElement().satisfies(incident -> {
            assertThat(incident.detail().fields())
                    .containsOnlyKeys("statusCode", "nativeField");
            assertThat(incident.detail().fields().values().toString()).doesNotContain("error");
        });
    }

    /**
     * An incident with no pair is the whole point of the level being derived
     * rather than declared (OPS-3): a credential refusal read no record, and
     * attributing it to an arbitrary pair to fill the column would put an
     * operator in front of the wrong record.
     */
    @Test
    void anIncidentWithNoPairIsAFlowLevelOne() {
        UUID flowId = newFlow();

        incidents.raise(dsl(), RaisedIncident.onFlow(flowId, IncidentDetail.of(
                IncidentClassifier.PERMISSION_DENIED, Map.of("statusCode", "403"))), NOON);

        assertThat(incidents.open(dsl(), flowId)).singleElement().satisfies(incident -> {
            assertThat(incident.pairId()).isNull();
            assertThat(incident.level()).isEqualTo(IncidentLevel.FLOW);
        });
    }

    /** Two flow-level incidents of one cause collapse the same way a pair's do. */
    @Test
    void theSameFlowLevelCauseIsOneRow() {
        UUID flowId = newFlow();
        RaisedIncident raised = RaisedIncident.onFlow(flowId, IncidentDetail.of(
                IncidentClassifier.RATE_LIMITED, Map.of("statusCode", "429")));

        incidents.raise(dsl(), raised, NOON);
        incidents.raise(dsl(), raised, NOON.plusSeconds(30));

        assertThat(incidents.open(dsl(), flowId)).singleElement()
                .satisfies(incident -> assertThat(incident.occurrences()).isEqualTo(2));
    }

    /**
     * Closing is not forgetting. The closed row stays for the operator who asks
     * what happened, and the next firing of the same cause opens a fresh row —
     * which is also how the accumulated count the threshold reads resets itself
     * without anything having to zero it.
     */
    @Test
    void aCauseThatFiresAgainAfterClosingOpensAFreshRow() {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "OWN-1");
        RaisedIncident raised = onPair(flowId, pairId, "OWN-1", "title");

        incidents.raise(dsl(), raised, NOON);
        incidents.closeFor(dsl(), flowId, List.of(pairId), NOON.plusSeconds(11), NOON.plusSeconds(10));
        incidents.raise(dsl(), raised, NOON.plusSeconds(20));

        assertThat(incidents.open(dsl(), flowId)).singleElement().satisfies(incident -> {
            assertThat(incident.occurrences()).isEqualTo(1);
            assertThat(incident.firstSeenAt()).isEqualTo(NOON.plusSeconds(20));
        });
    }

    /**
     * OPS-23: строка инцидента несёт отпечаток причины, и он тот самый, по
     * которому группирует {@code v_incidents_by_cause}.
     *
     * <p>{@code detail.fingerprint} <em>пересчитан</em> из сохранённой детали, а
     * представление группирует по <em>сохранённой</em> колонке. Равны они, пока
     * функция отпечатка не менялась; смена её — смена ключа идемпотентности
     * (OPS-4), и если её когда-нибудь внесут без пересчёта колонки, упасть она
     * должна здесь, а не тихо обнулить переход из сводки к строкам причины
     * (design Р3).
     */
    @Test
    void theFingerprintAReadRowCarriesIsTheStoredOneAndNamesTheCause() {
        UUID flowId = newFlow();
        UUID first = newPair(flowId, "OWN-1");
        UUID second = newPair(flowId, "OWN-2");

        incidents.raise(dsl(), onPair(flowId, first, "OWN-1", "title"), NOON);
        incidents.raise(dsl(), onPair(flowId, second, "OWN-2", "title"), NOON);
        incidents.raise(dsl(), onPair(flowId, second, "OWN-2", "status"), NOON);

        List<SyncIncident> open = incidents.open(dsl(), flowId);
        assertThat(open).hasSize(3).allSatisfy(incident -> assertThat(incident.detail().fingerprint())
                .as("the fingerprint read back is the column the view groups by")
                .isEqualTo(dsl().fetchValue(
                        "select cause_fingerprint from sync_incident where id = ?", incident.id())));
        assertThat(open)
                .filteredOn(incident -> incident.detail().fields().get("nativeField").equals("title"))
                .extracting(incident -> incident.detail().fingerprint())
                .as("one cause on two pairs carries one fingerprint")
                .hasSize(2)
                .containsOnly(open.stream()
                        .filter(incident -> incident.pairId().equals(first))
                        .findFirst().orElseThrow().detail().fingerprint());
        assertThat(open.stream().map(incident -> incident.detail().fingerprint()).distinct())
                .as("two causes carry two fingerprints")
                .hasSize(2);
    }

    private static RaisedIncident onPair(UUID flowId, UUID pairId, String externalId, String field) {
        return onPair(flowId, pairId, externalId,
                IncidentDetail.of(IncidentClassifier.FIELD_MISSING, Map.of("nativeField", field)));
    }

    private static RaisedIncident onPair(
            UUID flowId, UUID pairId, String externalId, IncidentDetail detail) {
        return RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.A, externalId, null, detail);
    }
}
