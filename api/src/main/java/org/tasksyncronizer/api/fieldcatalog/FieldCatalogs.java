package org.tasksyncronizer.api.fieldcatalog;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Каталоги полей, прочитанные из каталога развёртывания при старте (FLD-1,
 * Р4).
 *
 * <p>Файл на коннектор, по имени коннектора в этом развёртывании: {@code
 * <место>/msTfs.json}. Ни таблицы, ни миграции, ни пути записи — каталог не
 * конфигурирует ничего, его потеря не наблюдаема ничем, кроме исчезнувших
 * подсказок, и он ставится на узел тем же способом, что и сам артефакт.
 *
 * <p>Запрет «документы потока никогда не читаются с диска» ({@code
 * flow-admin-api}) сюда не переносится и лазейкой не является: тот запрет
 * защищает единственность источника документа, за которым стоит состояние
 * синхронизации. За каталогом не стоит ничего.
 *
 * <p><b>Почему это лежит в поверхности, а не в ядре.</b> Каталог не участвует
 * ни в одном такте синхронизации: он не трогает ни канон, ни пары, ни
 * коннекторы, и читает его только тот путь, который его же и отдаёт. А правило
 * «каталог не выносит вердикта ни о каком документе» (FLD-4) держится здесь не
 * дисциплиной, а тем, что этого типа нет в classpath ядра: путь валидации не
 * «не обращается» к каталогу — обратиться к нему он не может. Направление
 * зависимости закреплено сборкой ({@code checkEngineDependsOnNoSurface}).
 *
 * <p><b>Негодный файл ничего не останавливает.</b> Развёртывание поднимается,
 * потоки работают, сохранение конфигурации идёт как шло; в ответе такой
 * системы стоит «не прочитан» с причиной, и это ровно то, чем он отличается от
 * отсутствующего (FLD-2).
 */
public final class FieldCatalogs {

    private static final Logger LOG = LoggerFactory.getLogger(FieldCatalogs.class);

    private static final String SUFFIX = ".json";

    /**
     * Форма каталога закрыта: незнакомый ключ — не «лишнее поле», а признак
     * того, что это другой артефакт. Именно это не даёт выгрузке записей
     * (FLD-6) прочитаться каталогом наполовину.
     */
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    /** {@code null} — объявленного места каталогов нет; тогда исход у каждой системы один. */
    private final Map<String, FieldCatalogOutcome> byConnector;

    private FieldCatalogs(Map<String, FieldCatalogOutcome> byConnector) {
        this.byConnector = byConnector;
    }

    /**
     * @param directory место каталогов, объявленное развёртыванием, или {@code
     *                  null}, если развёртывание его не объявило — тогда
     *                  каталога нет ни у одной системы, и это нормальное
     *                  состояние (FLD-1)
     */
    public static FieldCatalogs readFrom(Path directory) {
        if (directory == null) {
            return none();
        }
        if (!Files.isDirectory(directory)) {
            // Место объявлено, а его нет: молчать об этом нельзя — оператор
            // сказал, где лежат каталоги, и вправе узнать, что там ничего не
            // лежит. Но и падать не за что (FLD-2).
            LOG.warn("Field catalogs were declared at {}, which is not a readable directory: every"
                    + " system's catalog reads as unreadable, and nothing else changes", directory);
            return new FieldCatalogs(null);
        }
        Map<String, FieldCatalogOutcome> read = new LinkedHashMap<>();
        try (Stream<Path> files = Files.list(directory)) {
            files.filter(file -> fileName(file).endsWith(SUFFIX))
                    .sorted()
                    .forEach(file -> {
                        String name = fileName(file);
                        String connector = name.substring(0, name.length() - SUFFIX.length());
                        read.put(connector, readOne(file, connector));
                    });
        } catch (IOException e) {
            LOG.warn("Field catalogs at {} could not be listed", directory, e);
            return new FieldCatalogs(null);
        }
        return new FieldCatalogs(Map.copyOf(read));
    }

    /** Развёртывание без каталогов — то же, что до этой способности. */
    public static FieldCatalogs none() {
        return new FieldCatalogs(Map.of());
    }

    /**
     * @return что развёртывание может сказать о полях этой системы: каталога
     *         нет, каталог прочитан, каталог не прочитан с причиной
     */
    public FieldCatalogOutcome outcomeFor(String connector) {
        if (byConnector == null) {
            return new FieldCatalogOutcome.Unreadable(
                    "the declared field-catalog directory is not a readable directory");
        }
        return byConnector.getOrDefault(connector, FieldCatalogOutcome.NotDeclared.INSTANCE);
    }

    /**
     * Читает один файл, отвечая исходом, а не исключением: один негодный
     * каталог не отменяет остальные и не роняет старт.
     */
    private static FieldCatalogOutcome readOne(Path file, String connector) {
        JsonNode node;
        try {
            node = MAPPER.readTree(Files.readString(file));
        } catch (IOException e) {
            return unreadable(file, "the file is not readable as JSON: " + e.getMessage());
        }
        for (String signature : List.of("origin", "capturedOn")) {
            if (!node.hasNonNull(signature)) {
                // FLD-3.2: без подписи каталог негоден целиком. Прочитанный
                // наполовину, он подсказывал бы имена, не сказав, откуда они и
                // когда сняты, — то есть был бы неотличим от знания платформы
                // о целевой системе, которого у платформы нет.
                return unreadable(file, "the catalog carries no '" + signature + "': it describes"
                        + " some installation at some moment, and without both its origin and its"
                        + " capture date a hint drawn from it is indistinguishable from platform"
                        + " knowledge about the target system");
            }
        }
        FieldCatalog catalog;
        try {
            catalog = MAPPER.treeToValue(node, FieldCatalog.class);
        } catch (Exception e) {
            return unreadable(file, "the file is not a field catalog: " + e.getMessage());
        }
        if (!connector.equals(catalog.connector())) {
            // Файл, скопированный не туда, — самый вероятный способ получить
            // чужой перечень имён, а ошибка привязки здесь тиха и опасна
            // (UI-12): чужое имя выглядит как подсказка платформы и
            // отвергается внешней системой лишь на первой записи.
            return unreadable(file, "the catalog names connector '" + catalog.connector()
                    + "', but lies under the name of '" + connector + "'");
        }
        return new FieldCatalogOutcome.Read(catalog);
    }

    private static FieldCatalogOutcome unreadable(Path file, String detail) {
        LOG.warn("Field catalog {} was not read: {}. Nothing else changes: a catalog only feeds hints"
                + " in the configuration editor", file, detail);
        return new FieldCatalogOutcome.Unreadable(detail);
    }

    private static String fileName(Path file) {
        return file.getFileName().toString();
    }
}
