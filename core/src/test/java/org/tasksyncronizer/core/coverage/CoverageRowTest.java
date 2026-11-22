package org.tasksyncronizer.core.coverage;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Что накопленная строка делает со значением, которое в хранилище не помещается.
 *
 * <p>Ограничение взято не из требования, а из свойства хранилища: накопление
 * адресуется ключом btree, а у ключа btree есть размер — <b>в байтах</b>.
 * Считанное в символах, оно не защищало ровно от того, ради чего заведено.
 */
class CoverageRowTest {

    @Test
    @DisplayName("обрезка считается в байтах и режет по границе символа")
    void truncationCountsBytesAndCutsOnACharacterBoundary() {
        String cyrillic = "я".repeat(CoverageRow.MAX_VALUE_BYTES);

        CoverageRow row = CoverageRow.encounteredValue(CoverageForm.ENUM_VALUE, SideLabel.B,
                "status", false, "", cyrillic, 1, "EXT-1");

        assertThat(row.nativeValue().getBytes(StandardCharsets.UTF_8).length)
                .as("пятьсот двенадцать кириллических символов — килобайт: в символах предел"
                        + " индекса не сторожит ничего")
                .isLessThanOrEqualTo(CoverageRow.MAX_VALUE_BYTES);
        assertThat(row.nativeValue())
                .as("режется по границе символа, иначе в строке остаётся половина кодовой точки")
                .isEqualTo("я".repeat(CoverageRow.MAX_VALUE_BYTES / 2));
    }

    @Test
    @DisplayName("что помещается, доходит до хранилища как есть")
    void whatFitsArrivesWhole() {
        assertThat(CoverageRow.fits("frozen")).isTrue();
        assertThat(CoverageRow.fits("я".repeat(CoverageRow.MAX_VALUE_BYTES)))
                .as("тот же довод с другой стороны: вопрос задаётся о байтах")
                .isFalse();
    }
}
