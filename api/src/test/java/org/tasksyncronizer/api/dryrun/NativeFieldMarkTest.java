package org.tasksyncronizer.api.dryrun;

import org.junit.jupiter.api.Test;
import org.tasksyncronizer.api.fieldcatalog.CatalogField;
import org.tasksyncronizer.api.fieldcatalog.FieldCatalog;
import org.tasksyncronizer.api.fieldcatalog.FieldCatalogOutcome;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Пометка нативного имени по каталогу полей — пометка, а не вердикт (DRY-12,
 * D134).
 *
 * <p>Каталог есть операторский артефакт: перечень, снятый с какой-то установки
 * в какой-то момент. Имя, которого в нём нет, остаётся обычным именем — прогон
 * от этого не становится неуспешным, нарушения документа не возникает, и
 * никакая способность не вправе сделать такое имя нарушением.
 *
 * <p>Четыре состояния, и разводить их обязательно: «такого поля нет» и «я не
 * знаю перечня» ведут аналитика в разные стороны, а слитые вместе дают
 * уверенное «поля нет» на пустом месте.
 */
class NativeFieldMarkTest {

    private static final FieldCatalogOutcome DECLARED = new FieldCatalogOutcome.Read(
            new FieldCatalog("sferaTasks", "PROD, снят вручную", LocalDate.parse("2026-08-01"),
                    List.of(new CatalogField("name", "Название"), new CatalogField("status", null))));

    @Test
    void aNameTheCatalogCarriesIsMarkedAsSuchWithTheCatalogsSignature() {
        NativeFieldMark mark = NativeFieldMark.of("name", DECLARED);

        assertThat(mark.state()).isEqualTo(NativeFieldMark.State.IN_CATALOG);
        assertThat(mark.origin())
                .as("пометка говорит о каталоге, а не о системе: платформа не читает схем внешних"
                        + " систем и утверждений о том, какие поля там есть, делать не может")
                .isEqualTo("PROD, снят вручную");
        assertThat(mark.capturedOn()).isEqualTo("2026-08-01");
    }

    @Test
    void aNameTheCatalogDoesNotCarryIsMarkedAndStillNamesTheCatalogAndItsDate() {
        NativeFieldMark mark = NativeFieldMark.of("Microsoft.VSTS.Scheduling.FinishDate", DECLARED);

        assertThat(mark.state()).isEqualTo(NativeFieldMark.State.NOT_IN_CATALOG);
        assertThat(mark.capturedOn())
                .as("дата снятия — это то, что отличает пометку от утверждения о системе")
                .isEqualTo("2026-08-01");
    }

    @Test
    void anUndeclaredCatalogIsSaidToBeUndeclaredAndNotPassedOffAsAnAbsentField() {
        assertThat(NativeFieldMark.of("name", FieldCatalogOutcome.NotDeclared.INSTANCE).state())
                .isEqualTo(NativeFieldMark.State.CATALOG_NOT_DECLARED);
    }

    @Test
    void anUnreadableCatalogIsAFourthAnswerAndNotAnAbsentField() {
        NativeFieldMark mark = NativeFieldMark.of("name",
                new FieldCatalogOutcome.Unreadable("подписи нет"));

        assertThat(mark.state())
                .as("негодный каталог — факт о каталоге; свёрнутый в «поля нет», он дал бы"
                        + " уверенный ответ там, где перечня попросту не читали")
                .isEqualTo(NativeFieldMark.State.CATALOG_UNREADABLE);
        assertThat(mark.origin()).isNull();
    }
}
