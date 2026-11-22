package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * MAP-21 и MAP-22: документ, который просит платформу читать сторону, с
 * результатами которой она заведомо ничего не сделает, отвергается при
 * сохранении — по имени, а не молчаливым выключением опроса.
 *
 * <p>Обе проверки читают свою секцию и конверт (прецедент MAP-3.9) и ни одной
 * чужой зарегистрированной секции. Сторона {@code A} во всех документах —
 * своя система, {@code B} — внешняя: FC-11 не даёт объявить неопрашиваемой
 * внешнюю, поэтому признак здесь ставится только на {@code A}.
 */
class PolledSideMappingTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final FlowConfigValidator validator = new FlowConfigValidator(
            SectionSchemaRegistry.of(
                    MappingSections.mappings(EnumDictionaryFields.none()), MappingSections.SKIP_RULES),
            DeployedConnectors.named(Set.of("own-system", "jira")));

    private static final String READS_TITLE =
            "\"read\": {\"title\": [{\"nativeField\": \"title\", \"expression\": \"title\"}]}";
    private static final String WRITES_TITLE =
            "\"write\": {\"title\": [{\"nativeField\": \"title\", \"expression\": \"$\"}]}";
    private static final String TITLE = "\"canonFields\": {\"title\": {\"kind\": \"scalar\"}}";

    @Test
    @DisplayName("MAP-21.1: опрашиваемая сторона без секции чтения отвергается, с именем стороны и выборки")
    void aPolledSideWithoutAReadSectionIsRejected() {
        List<ConfigViolation> violations = validator.validate(flow("",
                TITLE + ", " + WRITES_TITLE,
                TITLE + ", " + READS_TITLE + ", " + WRITES_TITLE));

        assertThat(violations).singleElement().satisfies(violation -> {
            assertThat(violation.path()).isEqualTo("/selections/task/mappings/A");
            assertThat(violation.message()).contains("A").contains("task");
        });
    }

    @Test
    @DisplayName("MAP-21.2: неопрашиваемая сторона без секции чтения принимается")
    void anUnpolledSideWithoutAReadSectionIsAccepted() {
        assertThat(validator.validate(flow(", \"polled\": false",
                TITLE + ", " + WRITES_TITLE,
                TITLE + ", " + READS_TITLE)))
                .isEmpty();
    }

    @Test
    @DisplayName("MAP-21.3: неопрашиваемая сторона с секцией чтения принимается")
    void anUnpolledSideMayKeepItsReadSection() {
        assertThat(validator.validate(flow(", \"polled\": false",
                TITLE + ", " + READS_TITLE + ", " + WRITES_TITLE,
                TITLE + ", " + READS_TITLE)))
                .as("у принимающей стороны секция read значима — ею вычитывается применённое"
                        + " обратно (APL-6)")
                .isEmpty();
    }

    @Test
    @DisplayName("MAP-21.4: пустая секция чтения равна отсутствующей")
    void anEmptyReadSectionIsRejectedLikeAMissingOne() {
        List<ConfigViolation> violations = validator.validate(flow("",
                TITLE + ", \"read\": {}, " + WRITES_TITLE,
                TITLE + ", " + READS_TITLE + ", " + WRITES_TITLE));

        assertThat(violations)
                .extracting(ConfigViolation::path)
                .containsExactly("/selections/task/mappings/A");
    }

    @Test
    @DisplayName("MAP-21.1: сторона, которой в секции маппинга нет вовсе, тоже опрашиваемая без чтения")
    void aPolledSideTheMappingSectionDoesNotMentionIsRejected() {
        List<ConfigViolation> violations = validator.validate(document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true, "polled": false},
                            "B": {"connector": "jira"}},
                  "selections": {"task": {"mappings": {"A": {%s, %s}}}}
                }
                """.formatted(TITLE, WRITES_TITLE)));

        assertThat(violations)
                .extracting(ConfigViolation::path)
                .containsExactly("/selections/task/mappings/B");
    }

    @Test
    @DisplayName("MAP-22.1: опрашиваемая сторона против приёмника без записи отвергается, называя обе стороны")
    void aPolledSideWhoseCounterpartWritesNothingIsRejected() {
        List<ConfigViolation> violations = validator.validate(flow("",
                TITLE + ", " + READS_TITLE + ", " + WRITES_TITLE,
                TITLE + ", " + READS_TITLE));

        assertThat(violations).singleElement().satisfies(violation -> {
            assertThat(violation.path()).isEqualTo("/selections/task/mappings/A");
            assertThat(violation.message())
                    .as("нарушение называет обе стороны: опрашиваемую и ту, куда из неё нечего везти")
                    .contains("A").contains("B");
        });
    }

    @Test
    @DisplayName("MAP-21.1, FC-11: внешней стороне без чтения не советуют polled: false")
    void theExternalSideWithoutAReadIsNotAdvisedToStopBeingPolled() {
        List<ConfigViolation> violations = validator.validate(flow(", \"polled\": false",
                TITLE + ", " + READS_TITLE + ", " + WRITES_TITLE,
                TITLE + ", " + WRITES_TITLE));

        assertThat(violations).singleElement().satisfies(violation -> {
            assertThat(violation.path()).isEqualTo("/selections/task/mappings/B");
            assertThat(violation.message())
                    .as("внешнюю сторону объявить неопрашиваемой нельзя, и совет, ведущий к отказу"
                            + " по FC-11, никуда не ведёт")
                    .doesNotContain("or declare the side polled: false")
                    .contains("FC-11");
        });
    }

    @Test
    @DisplayName("MAP-22.1, FC-11: внешней стороне, из которой некуда везти, советуют write, а не polled: false")
    void theExternalSideWithNowhereToCarryToIsAdvisedAWriteRatherThanTheFlag() {
        List<ConfigViolation> violations = validator.validate(flow("",
                TITLE + ", " + READS_TITLE,
                TITLE + ", " + READS_TITLE + ", " + WRITES_TITLE));

        assertThat(violations).singleElement().satisfies(violation -> {
            assertThat(violation.path()).isEqualTo("/selections/task/mappings/B");
            assertThat(violation.message())
                    .as("единственное допустимое исправление — запись на своей стороне, и сообщение"
                            + " не должно от него отговаривать")
                    .doesNotContain("rather than adding a write")
                    .contains("FC-11")
                    .contains("side A's 'write'");
        });
    }

    @Test
    @DisplayName("MAP-22.1: своей стороне, из которой некуда везти, совет polled: false остаётся")
    void theOwnSideWithNowhereToCarryToIsStillAdvisedTheFlag() {
        List<ConfigViolation> violations = validator.validate(flow("",
                TITLE + ", " + READS_TITLE + ", " + WRITES_TITLE,
                TITLE + ", " + READS_TITLE));

        assertThat(violations).singleElement()
                .satisfies(violation -> assertThat(violation.message())
                        .contains("Declare side A polled: false"));
    }

    @Test
    @DisplayName("MAP-22.2: тот же документ с признаком polled: false на источнике принимается")
    void theSameDocumentIsAcceptedOnceTheSourceIsDeclaredUnpolled() {
        assertThat(validator.validate(flow(", \"polled\": false",
                TITLE + ", " + READS_TITLE + ", " + WRITES_TITLE,
                TITLE + ", " + READS_TITLE)))
                .isEmpty();
    }

    @Test
    @DisplayName("MAP-22.3: пустая секция записи равна отсутствующей")
    void anEmptyWriteSectionIsRejectedLikeAMissingOne() {
        List<ConfigViolation> violations = validator.validate(flow("",
                TITLE + ", " + READS_TITLE + ", " + WRITES_TITLE,
                TITLE + ", " + READS_TITLE + ", \"write\": {}"));

        assertThat(violations)
                .extracting(ConfigViolation::path)
                .containsExactly("/selections/task/mappings/A");
    }

    @Test
    @DisplayName("MAP-22.4: приёмник, у которого все записи условные, проверку проходит")
    void aReceiverWhoseEveryWriteIsConditionalPasses() {
        String conditional = "\"write\": {\"title\": [{\"nativeField\": \"title\", \"expression\": \"$\","
                + " \"when\": \"false\"}]}";

        assertThat(validator.validate(flow("",
                TITLE + ", " + READS_TITLE + ", " + WRITES_TITLE,
                TITLE + ", " + READS_TITLE + ", " + conditional)))
                .as("условие зависит от данных записи, а документ отвечает за форму: проверка не"
                        + " вычисляет, сработает ли хоть одно")
                .isEmpty();
    }

    @Test
    @DisplayName("MAP-22.5: спящая секция записи у противоположной стороны принимается")
    void aDormantWriteSectionOppositeAnUnpolledSideIsAccepted() {
        assertThat(validator.validate(flow(", \"polled\": false",
                TITLE + ", " + READS_TITLE + ", " + WRITES_TITLE,
                TITLE + ", " + READS_TITLE + ", " + WRITES_TITLE)))
                .as("удаления секции не требуется: по закрытому направлению не едет ничего, а возврат"
                        + " признака делает её действующей без правки документа")
                .isEmpty();
    }

    /**
     * A flow whose own side {@code A} carries {@code flag} after its connector,
     * and whose two {@code mappings} sides are {@code a} and {@code b}.
     */
    private static JsonNode flow(String flag, String a, String b) {
        return document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true%s}, "B": {"connector": "jira"}},
                  "selections": {"task": {"mappings": {"A": {%s}, "B": {%s}}}}
                }
                """.formatted(flag, a, b));
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(json, e);
        }
    }
}
