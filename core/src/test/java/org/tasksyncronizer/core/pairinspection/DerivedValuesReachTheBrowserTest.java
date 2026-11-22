package org.tasksyncronizer.core.pairinspection;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.guardrail.ProductionSources;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * У record'а, уходящего в браузер, производное значение либо помечено
 * {@code @JsonProperty}, либо его нет вовсе.
 *
 * <p><b>Почему это правило, а не разовая правка.</b> Jackson выкладывает
 * компоненты record'а, а выведенные методы — нет, и веб-слой видимости не
 * настраивает. Метод, посчитанный верно и не помеченный, приезжает на экран
 * {@code undefined} — то есть оболочка ветвится по нему в последнюю ветку и
 * печатает противоположное тому, что посчитано. Отказ полностью тихий: сборка
 * зелёная, служба отвечает 200, метод покрыт тестом, который зовёт его в
 * процессе, — шов сериализации не переходит никто.
 *
 * <p>Дефект пойман этим изменением дважды: у {@code PairSearchResult.total()}
 * до слияния, у {@code SkipReevaluation} — на ревью. Третьего раза не будет
 * ценой одной пометки: правило проверяется по дереву, потому что нарушение —
 * это <em>отсутствие</em> строки, а отсутствия не видно ни в одном тесте
 * поведения.
 */
class DerivedValuesReachTheBrowserTest {

    /** Производный доступ: публичный метод record'а без аргументов. */
    private static final Pattern DERIVED =
            Pattern.compile("^ {4}public\\s+(?!record\\b)[\\w.<>,\\[\\]]+(?:\\s*<[^>]*>)?\\s+(\\w+)\\(\\)\\s*\\{",
                    Pattern.MULTILINE);

    @Test
    @DisplayName("Производное у record'а исследования помечено для сериализации")
    void everyDerivedValueOfAnInspectionRecordIsMarked() {
        List<String> unmarked = new ArrayList<>();
        List<String> found = new ArrayList<>();

        for (Path source : inspectionRecords()) {
            String text = read(source);
            Matcher accessors = DERIVED.matcher(text);
            while (accessors.find()) {
                String name = source.getFileName() + "#" + accessors.group(1);
                found.add(name);
                if (!markedAbove(text, accessors.start())) {
                    unmarked.add(name);
                }
            }
        }

        assertThat(found)
                .as("образец обязан кусаться: пустой список сделал бы правило зелёным навсегда")
                .isNotEmpty();
        assertThat(unmarked)
                .as("непомеченное производное приезжает в браузер как undefined, и оболочка"
                        + " печатает обратное посчитанному — молча")
                .isEmpty();
    }

    /**
     * Пометка стоит непосредственно над объявлением — то есть внутри его же
     * блока javadoc и аннотаций, а не где-то в файле: иначе одна пометка у
     * одного метода делала бы правило зелёным для всех остальных.
     */
    private static boolean markedAbove(String text, int declarationStart) {
        int blockStart = text.lastIndexOf("\n\n", declarationStart);
        return text.substring(blockStart < 0 ? 0 : blockStart, declarationStart)
                .contains("@JsonProperty");
    }

    private static List<Path> inspectionRecords() {
        Path directory = ProductionSources.repositoryRoot()
                .resolve("core/src/main/java/org/tasksyncronizer/core/pairinspection");
        try (var files = Files.list(directory)) {
            return files.filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> read(path).contains("public record "))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
