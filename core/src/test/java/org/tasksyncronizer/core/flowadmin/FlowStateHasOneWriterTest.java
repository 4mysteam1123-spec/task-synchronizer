package org.tasksyncronizer.core.flowadmin;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.guardrail.ProductionSources;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FAPI-4: «состояние НЕ ДОЛЖНО записываться никаким путём, кроме этой
 * единственной точки входа».
 *
 * <p>Проверяется поиском по дереву исходников, а не только оговоркой в
 * javadoc, потому что нарушить это правило можно одной строкой, которая
 * выглядит безобидно в любом месте: {@code update flow set state = 'ACTIVE'}
 * рядом с постановкой заданий в расписание читается как деталь сборки. Ущерб —
 * состояние, достигнутое не переходом, — не проявился бы ни в одном другом
 * тесте: колонка приняла бы значение, охрана {@link FlowStateTransitions}
 * осталась бы не вызванной, и закрытое множество перестало бы что-либо
 * значить.
 */
class FlowStateHasOneWriterTest {

    /** Запись через сгенерированное поле jOOQ. */
    private static final Pattern JOOQ_WRITE = Pattern.compile("\\.set\\s*\\(\\s*FLOW\\.STATE\\b");

    /** Она же сырым SQL, в любом регистре и через любые пробелы. */
    private static final Pattern SQL_WRITE =
            Pattern.compile("update\\s+flow\\b[^;\"]*\\bset\\s+state\\b", Pattern.CASE_INSENSITIVE);

    private static final String THE_ONE_WRITER = "FlowStateRepository.java";

    @Test
    @DisplayName("FAPI-4: flow.state пишет ровно один класс во всём дереве")
    void nothingButTheEntryPointWritesTheStateColumn() {
        List<Path> writers =
                ProductionSources.matching(ProductionSources.all(), JOOQ_WRITE, SQL_WRITE);

        assertThat(writers)
                .as("состояние, записанное в обход перехода, ничем не отличается от состояния,"
                        + " достигнутого переходом, — и именно поэтому обход не проявился бы"
                        + " больше нигде")
                .singleElement()
                .satisfies(path -> assertThat(path.getFileName().toString()).isEqualTo(THE_ONE_WRITER));
    }
}
