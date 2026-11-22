package org.tasksyncronizer.core.guardrail;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Главные исходники всех модулей репозитория — обход для правил, которые
 * проверяются поиском по дереву, а не над работающей системой.
 *
 * <p>Таких правил уже больше одного ({@code flow.state} пишет ровно один
 * класс; правила доступа объявляет ровно один модуль), и у каждого одна и та
 * же предпосылка: нарушение выглядит безобидной строкой в любом месте дерева и
 * не проявляется ни в одном другом тесте. Обход живёт здесь, а не по копии в
 * каждом таком тесте, потому что копия, разошедшаяся с оригиналом (пропущенный
 * модуль, другой фильтр каталогов), тихо перестаёт покрывать часть дерева — а
 * охранник, покрывающий не всё, по-прежнему зелёный.
 *
 * <p>Фикстура, а не тестовый класс: правила живут в тех модулях, которым
 * принадлежат ({@code core}, {@code app}), и каждому нужен один и тот же обход.
 */
public final class ProductionSources {

    private ProductionSources() {
    }

    /**
     * Каждый {@code .java} из главного набора исходников любого модуля —
     * ядро, поверхность, проводка и коннекторы.
     *
     * <p>Тесты намеренно не сканируются: тест вправе написать то, что правило
     * запрещает, — привести колонку в невозможное состояние, объявить свою
     * цепочку фильтров, — ровно чтобы проверить, что это не проходит.
     */
    public static Stream<Path> all() {
        try (Stream<Path> tree = Files.walk(repositoryRoot())) {
            return tree.filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> normalized(path).contains("/src/main/java/"))
                    .toList()
                    .stream();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** То же, но без исходников одного модуля — того, которому правило разрешено нарушать. */
    public static Stream<Path> outsideModule(String moduleDirectory) {
        String owned = "/" + moduleDirectory + "/src/main/java/";
        return all().filter(path -> !normalized(path).contains(owned));
    }

    /** Файлы, в тексте которых встретился хотя бы один из образцов. */
    public static List<Path> matching(Stream<Path> sources, Pattern... patterns) {
        return sources.filter(path -> {
            String text = read(path);
            return Stream.of(patterns).anyMatch(pattern -> pattern.matcher(text).find());
        }).toList();
    }

    /**
     * Каталог, в котором лежит {@code settings.gradle}. Рабочий каталог теста —
     * каталог модуля, а правила распространяются на все модули сразу, поэтому
     * корень ищется подъёмом, а не задаётся относительным путём, который
     * сломается при первом переносе теста в другой модуль.
     */
    public static Path repositoryRoot() {
        Path candidate = Path.of("").toAbsolutePath();
        while (candidate != null && !Files.exists(candidate.resolve("settings.gradle"))) {
            candidate = candidate.getParent();
        }
        if (candidate == null) {
            throw new IllegalStateException("repository root (the directory carrying settings.gradle)"
                    + " was not found above " + Path.of("").toAbsolutePath());
        }
        return candidate;
    }

    private static String normalized(Path path) {
        return path.toString().replace('\\', '/');
    }

    private static String read(Path source) {
        try {
            return Files.readString(source);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
