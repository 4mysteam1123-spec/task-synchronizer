package org.tasksyncronizer.core.flowconfig;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.guardrail.ProductionSources;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FC-10.4: ключ {@code polled} из документа читает конверт, и больше никто.
 *
 * <p>Читателей у правила «направление S→R открыто» не меньше восьми, и девятый,
 * прочитав признак сам — или не прочитав его вовсе и собрав «пишет ли поток на
 * сторону» на месте вызова, — выглядел бы обычной строкой. Ущерб не проявился бы
 * ни в одном другом тесте: сторона, которую документ объявил неопрашиваемой,
 * продолжала бы читаться или отдавать изменения по одному пути из восьми.
 *
 * <p>Единственное названное исключение — SQL представления здоровья потока:
 * {@code v_flow_health} исключает строку вотермарки неопрашиваемой стороны из
 * самой ранней отметки (CD-20.3), читая признак из {@code flow.config} тем же
 * приёмом, каким уже читает порог инцидентов и имена коннекторов.
 */
class PollingFlagIsReadByTheEnvelopeOnlyTest {

    /** Ключ документа строковым литералом — в Java или во вложенном в неё SQL. */
    private static final Pattern THE_KEY = Pattern.compile("[\"']polled[\"']");

    private static final String THE_ONE_READER = "FlowConfigEnvelope.java";

    @Test
    @DisplayName("FC-10.4: признак polled из документа читает только конверт")
    void nothingButTheEnvelopeReadsTheKey() {
        List<Path> readers = ProductionSources.matching(ProductionSources.all(), THE_KEY);

        assertThat(readers)
                .as("признак, прочитанный в обход конверта, неотличим от прочитанного через"
                        + " него — пока девятый читатель не забудет о нём")
                .singleElement()
                .satisfies(path -> assertThat(path.getFileName().toString()).isEqualTo(THE_ONE_READER));
    }

    @Test
    @DisplayName("FC-10.4: из миграций признак читает только представление здоровья потока")
    void theOnlyMigrationReadingTheKeyIsTheOneBuildingTheHealthView() {
        Path migrations = ProductionSources.repositoryRoot()
                .resolve("core/src/main/resources/db/migration");

        List<Path> readers;
        try (Stream<Path> files = Files.list(migrations)) {
            readers = files.filter(file -> THE_KEY.matcher(read(file)).find()).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        assertThat(readers)
                .as("каждая миграция, читающая признак, пересобирает v_flow_health — и только её")
                .allSatisfy(file -> assertThat(read(file)).contains("v_flow_health"));
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
