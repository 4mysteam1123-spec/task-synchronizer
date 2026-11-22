package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.tasksyncronizer.core.conflictconsole.ComparisonRegistries;
import org.tasksyncronizer.core.coverage.CoverageDictionaries;
import org.tasksyncronizer.core.dryrun.DryRunDictionaries;
import org.tasksyncronizer.core.enumdictionary.ConnectorPair;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaryEntry;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaryService;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.io.UncheckedIOException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Справочник, который читает поверхность, не переживает своего вызова
 * (ENM-7, ENM-9, COV-5, DRY-14).
 *
 * <p>Оба реестра — личностей и соответствий — защёлкивают загруженное по
 * объекту {@code DSLContext}, которым их позвали, и держат защёлку слабой
 * ссылкой на него. У задания это контекст такта; у поверхности такта нет, и
 * отданный туда бин живёт столько же, сколько процесс. Тогда справочник,
 * прочитанный один раз, не перечитывается больше никогда — и ломается ровно
 * тот цикл, ради которого вердикт о покрытии отложен на момент чтения отчёта:
 * «поправил словарь — перечитал отчёт» перестаёт работать до перезапуска узла.
 *
 * <p>Дефект не виден ни в одном тесте способности: там контекст создаётся на
 * каждый вызов, и защёлка живёт ровно столько, сколько надо. Он живёт в
 * проводке — и проверяется здесь, на собранном приложении.
 */
@Testcontainers
class SurfaceRegistriesAreNotLatchedToTheProcessTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String OPERATOR_PASSWORD = "test-only-password";

    private static final String DOCUMENT = """
            {"sides": {"A": {"connector": "sferaTasks", "own": true},
                       "B": {"connector": "msTfs"}},
             "selections": {"task": {}}}""";

    @Test
    @DisplayName("COV-5/ENM-7: соответствие, добавленное между двумя чтениями, видно второму")
    void aCorrespondenceAddedBetweenTwoReadsIsSeenBySecond() {
        try (ConfigurableApplicationContext context = start()) {
            FlowConfigEnvelope envelope = FlowConfigEnvelope.of(read(DOCUMENT));
            CoverageDictionaries coverage = context.getBean(CoverageDictionaries.class);
            DryRunDictionaries dryRun = context.getBean(DryRunDictionaries.class);
            ComparisonRegistries comparison = context.getBean(ComparisonRegistries.class);

            assertThat(coverage.forSide(envelope, SideLabel.B).forField("status").toCanon())
                    .as("словарь пуст, и это состояние, с которого начинается цикл правки")
                    .isEmpty();

            ConnectorPair pair = ConnectorPair.of("sferaTasks", "msTfs");
            context.getBean(EnumDictionaryService.class).add(pair, "status",
                    EnumDictionaryEntry.of(pair, "msTfs", "MILESTONES\\2026\\Q3",
                            "SPR-2026-Q3", "SPR-2026-Q3"));

            assertThat(coverage.forSide(envelope, SideLabel.B).forField("status").toCanon())
                    .as("иначе отчёт до перезапуска узла отвечает «соответствия нет» о значении,"
                            + " которое только что добавили — а вердикт для того и отложен на"
                            + " момент чтения, чтобы правка была видна без нового перечисления")
                    .containsEntry("MILESTONES\\2026\\Q3", "SPR-2026-Q3");
            assertThat(dryRun.forSide(envelope, SideLabel.B).forField("status").toCanon())
                    .as("прогон резолвит через справочник по тому же доводу (DRY-14), и"
                            + " залипал он там же")
                    .containsEntry("MILESTONES\\2026\\Q3", "SPR-2026-Q3");
            assertThat(comparison.enums(envelope, SideLabel.B).forField("status").toCanon())
                    .as("и блок сравнения карточки (OCC-5): его вердикт — вердикт такта, а такт"
                            + " читает справочник заново каждый раз")
                    .containsEntry("MILESTONES\\2026\\Q3", "SPR-2026-Q3");
        }
    }

    private static com.fasterxml.jackson.databind.JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static ConfigurableApplicationContext start() {
        return new SpringApplicationBuilder(Application.class)
                .properties(
                        "spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "spring.datasource.username=" + POSTGRES.getUsername(),
                        "spring.datasource.password=" + POSTGRES.getPassword(),
                        "tasksyncronizer.admin-api.enabled=true",
                        "tasksyncronizer.console.enabled=true",
                        "tasksyncronizer.admin-api.username=operator",
                        "tasksyncronizer.admin-api.password-hash={bcrypt}"
                                + new BCryptPasswordEncoder().encode(OPERATOR_PASSWORD),
                        "server.port=0")
                .run();
    }
}
