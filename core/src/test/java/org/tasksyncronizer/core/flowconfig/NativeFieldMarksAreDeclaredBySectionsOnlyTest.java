package org.tasksyncronizer.core.flowconfig;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.guardrail.ProductionSources;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FC-9.2: пометки мест, где ожидается нативное имя, объявляет схема самой
 * секции — и никакая другая часть платформы.
 *
 * <p>Форму секции знает её владелец, и место, где эта форма описана, ровно
 * одно. Поверхность пометки лишь публикует, а браузер о них не знает вовсе:
 * он получает уже выведенные образцы указателей. Второе место, объявляющее
 * такую пометку, разошлось бы с первым молча — подсказка предлагала бы каталог
 * там, где нативного имени не ожидается, и не предлагала бы там, где
 * ожидается, а ни один прогон об этом не сказал бы.
 */
class NativeFieldMarksAreDeclaredBySectionsOnlyTest {

    /**
     * Единственный, кто вправе упоминать ключевые слова, не будучи схемой
     * секции: тот, кто их читает.
     */
    private static final String THE_READER = "NativeFieldMarks.java";

    private static final List<String> KEYWORDS =
            List.of(NativeFieldMarks.NATIVE_FIELD, NativeFieldMarks.FLOW_SIDE);

    @Test
    @DisplayName("Ключевые слова пометки не объявляет ни один исходник, кроме их читателя")
    void noProductionSourceDeclaresTheKeywords() {
        List<Path> offenders = ProductionSources.all()
                .filter(path -> !THE_READER.equals(path.getFileName().toString()))
                .filter(path -> mentionsAKeyword(read(path)))
                .toList();

        assertThat(offenders)
                .as("поверхность публикует пометки, но не объявляет их; браузер о них не знает"
                        + " вовсе — он получает уже выведенные образцы указателей")
                .isEmpty();
    }

    @Test
    @DisplayName("Пометки стоят только в схемах секций — не в конверте и не в чужом ресурсе")
    void onlySectionSchemasCarryTheMarks() {
        List<Path> marked = resourcesCarryingAKeyword();

        assertThat(marked)
                .as("иначе этот тест ничего не утверждает: помеченная схема должна быть хотя бы одна")
                .isNotEmpty()
                .allSatisfy(resource -> assertThat(resource.getFileName().toString())
                        .as("конверт описывает то, что ядро интерпретирует само, и мест для"
                                + " нативных имён в нём нет: они принадлежат секции")
                        .isNotEqualTo("envelope-schema.json"));
    }

    private static List<Path> resourcesCarryingAKeyword() {
        Path root = ProductionSources.repositoryRoot();
        try (Stream<Path> tree = Files.walk(root)) {
            return tree.filter(path -> path.toString().endsWith(".json"))
                    .filter(path -> path.toString().replace('\\', '/').contains("/src/main/resources/"))
                    .filter(path -> mentionsAKeyword(read(path)))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static boolean mentionsAKeyword(String text) {
        return KEYWORDS.stream().anyMatch(text::contains);
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
