package org.tasksyncronizer.api.fieldcatalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * FLD-5: каталог читается через поверхность, и только на чтение.
 *
 * <p>Пути записи нет намеренно: артефакт объявляется развёртыванием, и путь,
 * которым его можно было бы подменить по HTTP, был бы способом подсунуть
 * аналитику чужой перечень имён.
 */
class FieldCatalogControllerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String PATH = "/api/admin/field-catalogs/";

    private static final String SIGNED = """
            {
              "connector": "msTfs",
              "origin": "docs/tfs-workitem-field-registry.md",
              "capturedOn": "2026-02-14",
              "fields": [{"nativeField": "System.Title", "title": "Заголовок"}]
            }
            """;

    @Test
    @DisplayName("FLD-1.3/FLD-3.1: перечень имён отдаётся вместе с подписью каталога")
    void theListComesWithTheCatalogsSignature(@TempDir Path directory) throws Exception {
        write(directory, "msTfs.json", SIGNED);

        JsonNode body = read(directory, "msTfs");

        assertThat(body.path("state").asText()).isEqualTo("READ");
        assertThat(body.path("origin").asText()).isEqualTo("docs/tfs-workitem-field-registry.md");
        assertThat(body.path("capturedOn").asText()).isEqualTo("2026-02-14");
        assertThat(body.at("/fields/0/nativeField").asText()).isEqualTo("System.Title");
        assertThat(body.at("/fields/0/title").asText()).isEqualTo("Заголовок");
    }

    @Test
    @DisplayName("FLD-4.2: признак непроверенности стоит в самом ответе")
    void theAnswerSaysTheListWasNeverCheckedAgainstTheLiveSystem(@TempDir Path directory) throws Exception {
        write(directory, "msTfs.json", SIGNED);

        assertThat(read(directory, "msTfs").path("verifiedAgainstLiveSystem").asBoolean(true))
                .as("платформа не читает схему внешней системы и не может подтвердить ни одного имени")
                .isFalse();
    }

    @Test
    @DisplayName("FLD-1.1/FLD-1.2: у системы без каталога ответ говорит, что каталога нет")
    void aSystemWithNoCatalogIsAnsweredWithNoCatalog(@TempDir Path directory) throws Exception {
        write(directory, "msTfs.json", SIGNED);

        JsonNode body = read(directory, "sferaTasks");

        assertThat(body.path("state").asText()).isEqualTo("NOT_DECLARED");
        assertThat(body.path("fields")).isEmpty();
    }

    @Test
    @DisplayName("FLD-2.2: «не прочитан» отличается от «каталога нет»")
    void anUnreadableCatalogAnswersDifferentlyFromAMissingOne(@TempDir Path directory) throws Exception {
        write(directory, "msTfs.json", "{ это не JSON ");

        JsonNode unreadable = read(directory, "msTfs");
        JsonNode missing = read(directory, "sferaTasks");

        assertThat(unreadable.path("state").asText()).isEqualTo("UNREADABLE");
        assertThat(unreadable.path("detail").asText()).isNotBlank();
        assertThat(unreadable.path("state").asText()).isNotEqualTo(missing.path("state").asText());
    }

    @Test
    @DisplayName("FLD-5.3: путь существует только на чтение")
    void thereIsNoWayToWriteACatalogOverHttp(@TempDir Path directory) throws Exception {
        MockMvc mvc = surfaceOver(directory);

        assertThat(mvc.perform(put(PATH + "msTfs").content(SIGNED)
                .contentType("application/json")).andReturn().getResponse().getStatus())
                .isEqualTo(405);
        assertThat(mvc.perform(post(PATH + "msTfs").content(SIGNED)
                .contentType("application/json")).andReturn().getResponse().getStatus())
                .isEqualTo(405);
        assertThat(mvc.perform(delete(PATH + "msTfs")).andReturn().getResponse().getStatus())
                .isEqualTo(405);
    }

    private static JsonNode read(Path directory, String connector) throws Exception {
        String body = surfaceOver(directory).perform(get(PATH + connector))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(body);
    }

    private static MockMvc surfaceOver(Path directory) {
        return MockMvcBuilders
                .standaloneSetup(new FieldCatalogController(FieldCatalogs.readFrom(directory)))
                .build();
    }

    private static void write(Path directory, String fileName, String content) throws IOException {
        Files.writeString(directory.resolve(fileName), content);
    }
}
