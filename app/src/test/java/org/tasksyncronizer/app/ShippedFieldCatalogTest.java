package org.tasksyncronizer.app;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.api.fieldcatalog.CatalogField;
import org.tasksyncronizer.api.fieldcatalog.FieldCatalog;
import org.tasksyncronizer.api.fieldcatalog.FieldCatalogOutcome;
import org.tasksyncronizer.api.fieldcatalog.FieldCatalogs;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Каталог полей `msTfs`, как он <b>поставляется</b> — читаемый из репозитория,
 * а не из копии в тестовых ресурсах (та же причина, что у {@link
 * ShippedFlow}): службой этот файл не подхватывается, оператор носит его руками,
 * и проверен он не будет ничем, если тест не откроет ровно этот путь.
 *
 * <p>Что здесь <b>не</b> проверяется и проверено быть не может: соответствие
 * перечня живой коллекции TFS. Реестр, из которого каталог собран, снят с
 * XML-шаблонов одной инсталляции, а наблюдение изменения `ms-tfs-real-api`
 * говорит, что живая коллекция полей `KL.*` «Вехи» не несёт. Ради этого
 * расхождения подпись каталога и обязательна.
 */
class ShippedFieldCatalogTest {

    private static final Path CATALOGS = ShippedFlow.root().resolve("config/field-catalog");

    @Test
    @DisplayName("Поставляемый каталог читается платформой, а не только скриптом, который его собрал")
    void theShippedCatalogIsReadByThePlatformItself() {
        assertThat(Files.exists(CATALOGS.resolve("msTfs.json")))
                .as("иначе этот тест ничего не утверждает")
                .isTrue();

        FieldCatalogOutcome outcome = FieldCatalogs.readFrom(CATALOGS).outcomeFor("msTfs");

        assertThat(outcome)
                .as("файл, который скрипт собрал, а платформа не читает, — не каталог")
                .isInstanceOf(FieldCatalogOutcome.Read.class);

        FieldCatalog catalog = ((FieldCatalogOutcome.Read) outcome).catalog();
        assertThat(catalog.fields())
                .as("706 полей основного реестра плюс три поля доски из раздела readOnly")
                .hasSize(709)
                .extracting(CatalogField::nativeField)
                .contains("System.Title", "System.BoardColumn", "KL.MilestonesDate");
    }

    @Test
    @DisplayName("FLD-3: подпись называет реестр и дату его снятия, а не «TFS»")
    void theSignatureNamesTheRegistryRatherThanTheSystem() {
        FieldCatalog catalog = ((FieldCatalogOutcome.Read)
                FieldCatalogs.readFrom(CATALOGS).outcomeFor("msTfs")).catalog();

        assertThat(catalog.origin())
                .as("«снято с TFS» подразумевало бы знание о целевой коллекции, которого у"
                        + " платформы нет; названо то, что действительно разобрано")
                .contains("tfs-workitem-field-registry.md");
        assertThat(catalog.capturedOn()).isNotNull();
    }
}
