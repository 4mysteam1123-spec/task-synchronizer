package org.tasksyncronizer.api.fieldcatalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.OneWayFlows;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;
import org.tasksyncronizer.core.mapping.EnumDictionaryFields;
import org.tasksyncronizer.core.mapping.MappingSections;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FLD-4: каталог не выносит вердикта ни о каком документе — ни при сохранении,
 * ни при проверке без сохранения (FAPI-13), ни при повторной валидации на
 * старте (FC-6).
 *
 * <p><b>Половину этого правила держит не тест, а граф модулей.</b> Каталог
 * живёт в {@code api}, а {@code api} стоит <em>над</em> ядром и в его classpath
 * не входит: путь валидации не «не обращается» к каталогу — он к нему обратиться
 * не может, потому что типа для этого не существует там, где он выполняется.
 * Направление зависимости закреплено сборкой ({@code checkEngineDependsOnNoSurface}),
 * а не поиском по дереву исходников: охранник-грепалка ловил бы обращение,
 * которое и так не компилируется, и молчал бы о единственном способе его
 * получить — перенести каталог обратно в ядро.
 *
 * <p>Здесь остаётся вторая половина, которую граф модулей не держит: имя, о
 * котором каталог ничего не говорит, обязано приниматься наравне со всеми.
 * Аналитик, у которого имя подчеркнули «потому что его нет в каталоге»,
 * прочитает это как утверждение платформы о целевой системе; такого утверждения
 * платформа сделать не может — схему внешней системы она не читает (D9 и D10
 * сняты), а каталог описывает шаблоны какой-то инсталляции на какой-то момент.
 */
class CatalogRendersNoVerdictTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Имя, которого нет ни в одном каталоге, — и заведомо нет в шаблонах TFS. */
    private static final String ABSENT_EVERYWHERE = "There.Is.No.Such.Field.Anywhere";

    private static final String DOCUMENT = """
            {
              "sides": {"A": {"connector": "sferaTasks", "own": true}, "B": {"connector": "msTfs"}},
              "selections": {"milestone": {"mappings": {
                "B": {
                  "canonFields": {"title": {"kind": "scalar"}},
                  "read": {"title": "%s"},
                  "write": {"title": "%s"}
                }
              }}}
            }
            """.formatted(ABSENT_EVERYWHERE, ABSENT_EVERYWHERE);

    private static final String CATALOG = """
            {
              "connector": "msTfs",
              "origin": "docs/tfs-workitem-field-registry.md",
              "capturedOn": "2026-02-14",
              "fields": [{"nativeField": "System.Title", "title": "Заголовок"}]
            }
            """;

    @Test
    @DisplayName("FLD-4.1: имя вне каталога сохраняется, и каталог не порождает ни одного нарушения")
    void aNativeNameNoCatalogCarriesIsAcceptedLikeAnyOther(@TempDir Path directory) throws IOException {
        Files.writeString(directory.resolve("msTfs.json"), CATALOG);

        // Каталог прочитан и действительно этого имени не несёт: иначе
        // «нарушений нет» не значило бы ничего.
        FieldCatalog read = ((FieldCatalogOutcome.Read)
                FieldCatalogs.readFrom(directory).outcomeFor("msTfs")).catalog();
        assertThat(read.fields()).extracting(CatalogField::nativeField)
                .doesNotContain(ABSENT_EVERYWHERE);

        FlowConfigValidator validator = new FlowConfigValidator(
                SectionSchemaRegistry.of(
                        // The dictionary is another capability's store and this
                        // test is about the field catalog; "nothing recorded" is
                        // the specified answer for a deployment without one, not
                        // a stand-in (MAP-3.9).
                        MappingSections.mappings(EnumDictionaryFields.none()),
                        MappingSections.SKIP_RULES),
                DeployedConnectors.named(Set.of("sferaTasks", "msTfs")));

        assertThat(validator.validate(document()))
                .as("нативное имя — это то, что написал автор конфигурации, и оно уходит во внешнюю"
                        + " систему как написано; проверить его платформе нечем")
                .extracting(ConfigViolation::message)
                .isEmpty();
    }

    private static JsonNode document() {
        try {
            // One side is what this test is about; the fixture opens one
            // direction around it so the direction rules have nothing to say
            // (MAP-21, MAP-22) and the assertion stays about the catalog.
            return OneWayFlows.carryingOneWay(MAPPER.readTree(DOCUMENT));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
