package org.tasksyncronizer.app;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A pipe table of a repository document, read by its header line.
 *
 * <p>One parser for every such table rather than one per test. Four checks of
 * this package read a table out of a markdown file — the field registry's two,
 * the flow README's replacement list and its readiness table, and the analytical
 * table behind {@code attributes-to-create.md} — and each hand-rolled parser was
 * wrong about a different edge case: trailing empty cells, a {@code |} inside a
 * cell, a reformatted separator row. Three sets of splitting rules for one file
 * format is three sets of silent misreadings.
 *
 * <p><b>A row must have exactly the header's cells, and that is asserted on the
 * raw split.</b> The earlier parser folded surplus cells back into a fixed
 * comment column <em>before</em> counting, which made the count hold by
 * construction: a stray {@code |} in some other column shifted every column
 * after it, two cells that were never split got joined, and the check went on
 * reporting full coverage over misread data. A {@code |} that belongs to a cell
 * is written {@code \\|} — as the analytical table already writes it — and is
 * unescaped here; anything else breaks the parse loudly, which is the whole
 * point of reading a document by machine.
 */
final class MarkdownTable {

    private MarkdownTable() {
    }

    /**
     * Every row of the table whose header line is {@code header}, cell by cell.
     *
     * <p>The header is matched by prefix so a caller may name as much of it as
     * it wants to pin: naming the whole line makes a reformatting of any column
     * break the parse, naming the first columns makes only those load-bearing.
     * The row width, however, comes from the header itself — the caller does not
     * get to declare one that disagrees with the document.
     *
     * @param document the markdown file's whole text
     * @param header   the header line, or a prefix of it
     */
    static List<List<String>> rowsUnder(String document, String header) {
        // Stripped, because a table written inside a list item is indented and
        // is a table all the same — the flow README's composition table is one.
        List<String> lines = document.lines().map(String::strip).toList();
        int start = indexOfHeader(lines, header);
        assertThat(start)
                .as("документ переформатирован: заголовок, против которого написан разбор,"
                        + " не найден. Это намеренно громкий отказ — молчаливый разбор ничего"
                        + " не нашёл бы и отчитался бы о полном покрытии.%nИскали:%n%s", header)
                .isNotNegative();

        int columns = cellsOf(lines.get(start)).size();
        List<List<String>> rows = new ArrayList<>();
        // start + 1 is the separator row; it is checked for shape like any
        // other, so a table whose separator lost a column fails here rather
        // than silently shifting the first data row into place.
        for (String line : lines.subList(start + 1, lines.size())) {
            if (!line.startsWith("| ")) {
                break;
            }
            List<String> cells = cellsOf(line);
            assertThat(cells)
                    .as("строка таблицы потеряла или добавила колонку — заголовок объявляет %s:"
                            + "%n%s", columns, line)
                    .hasSize(columns);
            if (isSeparator(cells)) {
                continue;
            }
            rows.add(cells);
        }
        return rows;
    }

    /** The rows of a table, with every cell stripped of its backticks. */
    static List<List<String>> unquotedRowsUnder(String document, String header) {
        return rowsUnder(document, header).stream()
                .map(row -> row.stream().map(MarkdownTable::unquote).toList())
                .toList();
    }

    static String unquote(String cell) {
        return cell.replace("`", "").strip();
    }

    private static int indexOfHeader(List<String> lines, String header) {
        for (int at = 0; at < lines.size(); at++) {
            if (lines.get(at).startsWith(header)) {
                return at;
            }
        }
        return -1;
    }

    /**
     * One row's cells: split on every {@code |} the row does not escape, with
     * the empty leading and trailing cells the outer pipes produce dropped.
     */
    private static List<String> cellsOf(String line) {
        List<String> cells = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        String row = line.strip();
        for (int at = 0; at < row.length(); at++) {
            char character = row.charAt(at);
            if (character == '\\' && at + 1 < row.length() && row.charAt(at + 1) == '|') {
                cell.append('|');
                at++;
            } else if (character == '|') {
                cells.add(cell.toString().strip());
                cell.setLength(0);
            } else {
                cell.append(character);
            }
        }
        cells.add(cell.toString().strip());
        // A markdown row opens and closes with a pipe, so the split yields an
        // empty cell at each end that is punctuation rather than content.
        return cells.subList(1, cells.size() - 1);
    }

    private static boolean isSeparator(List<String> cells) {
        return cells.stream().allMatch(cell -> cell.matches(":?-{3,}:?"));
    }
}
