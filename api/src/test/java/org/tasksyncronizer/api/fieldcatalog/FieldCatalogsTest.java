package org.tasksyncronizer.api.fieldcatalog;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FLD-1…FLD-3, FLD-6: каталог нативных полей — артефакт, объявленный
 * развёртыванием и подписанный тем, кто его снял.
 *
 * <p>Три исхода различимы, и это не педантизм: «в этой системе нет такого
 * поля» и «я не смог прочитать перечень» ведут аналитика в разные стороны, а
 * тихо приравненные друг к другу дают уверенное «поля нет» на пустом месте.
 */
class FieldCatalogsTest {

    private static final String SIGNED = """
            {
              "connector": "msTfs",
              "origin": "docs/tfs-workitem-field-registry.md — XML-шаблоны одной инсталляции",
              "capturedOn": "2026-02-14",
              "fields": [
                {"nativeField": "System.Title", "title": "Заголовок"},
                {"nativeField": "KL.Milestone.Date", "title": "Дата вехи"}
              ]
            }
            """;

    @Test
    @DisplayName("FLD-1.1: место каталогов не объявлено — каталога нет ни у одной системы")
    void withNoDirectoryDeclaredNoSystemHasACatalog() {
        FieldCatalogs catalogs = FieldCatalogs.readFrom(null);

        assertThat(catalogs.outcomeFor("msTfs")).isInstanceOf(FieldCatalogOutcome.NotDeclared.class);
        assertThat(catalogs.outcomeFor("sferaTasks")).isInstanceOf(FieldCatalogOutcome.NotDeclared.class);
    }

    @Test
    @DisplayName("FLD-1.2/FLD-1.3: каталог есть для одной системы из двух")
    void aCatalogIsReadForTheSystemItNamesAndForNoOther(@TempDir Path directory) throws IOException {
        write(directory, "msTfs.json", SIGNED);

        FieldCatalogs catalogs = FieldCatalogs.readFrom(directory);

        assertThat(catalogs.outcomeFor("sferaTasks")).isInstanceOf(FieldCatalogOutcome.NotDeclared.class);
        FieldCatalog read = ((FieldCatalogOutcome.Read) catalogs.outcomeFor("msTfs")).catalog();
        assertThat(read.connector()).isEqualTo("msTfs");
        assertThat(read.capturedOn()).isEqualTo(LocalDate.of(2026, 2, 14));
        assertThat(read.origin()).contains("XML-шаблоны одной инсталляции");
        assertThat(read.fields()).extracting(CatalogField::nativeField)
                .containsExactly("System.Title", "KL.Milestone.Date");
    }

    @Test
    @DisplayName("FLD-2.1/FLD-2.2: неразбираемый каталог отвечает «не прочитан» с причиной, а не пустым перечнем")
    void anUnparseableCatalogIsUnreadableRatherThanEmpty(@TempDir Path directory) throws IOException {
        write(directory, "msTfs.json", "{ это не JSON ");

        FieldCatalogOutcome outcome = FieldCatalogs.readFrom(directory).outcomeFor("msTfs");

        assertThat(outcome).isInstanceOf(FieldCatalogOutcome.Unreadable.class);
        assertThat(((FieldCatalogOutcome.Unreadable) outcome).detail()).isNotBlank();
        assertThat(outcome)
                .as("«не прочитан» и «каталога нет» приводят аналитика к разным действиям")
                .isNotEqualTo(FieldCatalogOutcome.NotDeclared.INSTANCE);
    }

    @Test
    @DisplayName("FLD-3.2: файл без подписи считается непрочитанным, а не прочитанным наполовину")
    void anUnsignedCatalogIsUnreadableRatherThanHalfRead(@TempDir Path directory) throws IOException {
        write(directory, "noOrigin.json", """
                {"connector": "noOrigin", "capturedOn": "2026-02-14", "fields": []}
                """);
        write(directory, "noDate.json", """
                {"connector": "noDate", "origin": "откуда-то", "fields": []}
                """);

        FieldCatalogs catalogs = FieldCatalogs.readFrom(directory);

        assertThat(catalogs.outcomeFor("noOrigin")).isInstanceOf(FieldCatalogOutcome.Unreadable.class);
        assertThat(((FieldCatalogOutcome.Unreadable) catalogs.outcomeFor("noOrigin")).detail())
                .contains("origin");
        assertThat(catalogs.outcomeFor("noDate")).isInstanceOf(FieldCatalogOutcome.Unreadable.class);
        assertThat(((FieldCatalogOutcome.Unreadable) catalogs.outcomeFor("noDate")).detail())
                .contains("capturedOn");
    }

    /**
     * Файл, скопированный не туда, — самый вероятный способ получить чужой
     * перечень имён, а ошибка привязки здесь тиха и опасна (UI-12): чужое имя
     * выглядит как подсказка платформы и отвергается внешней системой лишь на
     * первой записи.
     */
    @Test
    @DisplayName("Каталог, называющий другой коннектор, не читается за тот, чьё имя носит файл")
    void aCatalogNamingAnotherConnectorIsNotReadForThisOne(@TempDir Path directory) throws IOException {
        write(directory, "sferaTasks.json", SIGNED);

        FieldCatalogOutcome outcome = FieldCatalogs.readFrom(directory).outcomeFor("sferaTasks");

        assertThat(outcome).isInstanceOf(FieldCatalogOutcome.Unreadable.class);
        assertThat(((FieldCatalogOutcome.Unreadable) outcome).detail()).contains("msTfs");
    }

    /**
     * FLD-6: каталог несёт имена, а не значения. Форма его закрыта, поэтому
     * выгрузка записей не «читается частично» — она не читается вовсе.
     */
    @Test
    @DisplayName("FLD-6.1: каталог с выгрузкой записей не является каталогом")
    void aCatalogCarryingRecordsIsNotACatalog(@TempDir Path directory) throws IOException {
        write(directory, "msTfs.json", """
                {
                  "connector": "msTfs", "origin": "выгрузка", "capturedOn": "2026-02-14",
                  "fields": [{"nativeField": "System.Title", "title": "Заголовок",
                              "sampleValues": ["Секретная веха"]}]
                }
                """);

        assertThat(FieldCatalogs.readFrom(directory).outcomeFor("msTfs"))
                .isInstanceOf(FieldCatalogOutcome.Unreadable.class);
    }

    @Test
    @DisplayName("FLD-2: объявленное место каталогов, которого нет, — «не прочитан», а не тишина")
    void aDeclaredDirectoryThatIsNotThereIsUnreadable(@TempDir Path directory) {
        FieldCatalogs catalogs = FieldCatalogs.readFrom(directory.resolve("nowhere"));

        assertThat(catalogs.outcomeFor("msTfs")).isInstanceOf(FieldCatalogOutcome.Unreadable.class);
    }

    private static void write(Path directory, String fileName, String content) throws IOException {
        Files.writeString(directory.resolve(fileName), content);
    }
}
