package org.tasksyncronizer.app;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The one parser four coverage checks read their tables with, tested on its own.
 *
 * <p>It carries rules of its own — an escaped pipe, a strict row width, a
 * separator row — and each of them was a place where a hand-rolled parser
 * misread a document and reported full coverage over the misreading. A parser
 * whose only test is «the checks that use it are green» is exactly the parser
 * that goes on being green after it stops matching anything.
 */
class MarkdownTableTest {

    private static final String HEADER = "| a | b | c |";

    @Test
    @DisplayName("a table is read row by row, and the separator is not a row")
    void theSeparatorIsNotARow() {
        String document = """
                intro

                | a | b | c |
                | --- | :---: | ---: |
                | 1 | 2 | 3 |
                | 4 |  | 6 |

                after
                """;

        assertThat(MarkdownTable.rowsUnder(document, HEADER))
                .containsExactly(List.of("1", "2", "3"), List.of("4", "", "6"));
    }

    @Test
    @DisplayName("a cell may carry an escaped pipe, and it arrives as one cell")
    void anEscapedPipeStaysInsideItsCell() {
        String document = """
                | a | b | c |
                | --- | --- | --- |
                | 1 | "x" \\| "y" | 3 |
                """;

        assertThat(MarkdownTable.rowsUnder(document, HEADER))
                .containsExactly(List.of("1", "\"x\" | \"y\"", "3"));
    }

    @Test
    @DisplayName("a row that gained or lost a column fails loudly rather than shifting")
    void aRowOfTheWrongWidthFailsRatherThanShifting() {
        String document = """
                | a | b | c |
                | --- | --- | --- |
                | 1 | 2 | 3 | 4 |
                """;

        // The failure this whole class exists for: folded into a comment column
        // instead, the surplus cell would leave the row exactly three cells
        // wide, every column after the stray pipe read off the wrong position,
        // and the check reporting full coverage over misread data.
        assertThatThrownBy(() -> MarkdownTable.rowsUnder(document, HEADER))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("потеряла или добавила колонку");
    }

    @Test
    @DisplayName("a header nobody can find is a loud failure, not an empty table")
    void aMissingHeaderIsNotAnEmptyTable() {
        assertThatThrownBy(() -> MarkdownTable.rowsUnder("| x | y |\n", HEADER))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("заголовок");
    }

    @Test
    @DisplayName("the header may be named by a prefix, and only what is named is pinned")
    void aPrefixNamesAsMuchOfTheHeaderAsTheCallerPins() {
        String document = """
                | a | b | c |
                | --- | --- | --- |
                | 1 | 2 | 3 |
                """;

        assertThat(MarkdownTable.rowsUnder(document, "| a | b |"))
                .as("the width still comes from the header line itself, not from the prefix")
                .containsExactly(List.of("1", "2", "3"));
    }

    @Test
    @DisplayName("the table ends at the first line that is not a row")
    void theTableEndsWhereTheDocumentContinues() {
        String document = """
                | a | b | c |
                | --- | --- | --- |
                | 1 | 2 | 3 |

                | a | b | c |
                | --- | --- | --- |
                | 9 | 9 | 9 |
                """;

        assertThat(MarkdownTable.rowsUnder(document, HEADER))
                .containsExactly(List.of("1", "2", "3"));
    }

    @Test
    @DisplayName("backticks are punctuation, and unquoting drops them everywhere")
    void unquotingDropsBackticksInEveryCell() {
        String document = """
                | a | b | c |
                | --- | --- | --- |
                | `code` | plain | `x`, `y` |
                """;

        assertThat(MarkdownTable.unquotedRowsUnder(document, HEADER))
                .containsExactly(List.of("code", "plain", "x, y"));
    }
}
