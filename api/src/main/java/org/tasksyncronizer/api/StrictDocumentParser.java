package org.tasksyncronizer.api;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;

import java.io.EOFException;
import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Разбор тела запроса с конфигурационным документом, отклоняющий объект, в
 * котором один и тот же ключ объявлен дважды, назвав этот ключ (FAPI-14).
 *
 * <p>Собственный {@link JsonMapper}, а не настройка общего конвертера
 * поверхности: включение строгого режима во всём разборе тел запросов
 * изменило бы поведение каждого пути, а это правило — только про документ
 * потока (FAPI-14 говорит именно про него, а не про тело {@code PUT
 * .../state}).
 *
 * <p>Обычный {@link JsonMapper#readTree}, столкнувшись с повторным ключом,
 * молча оставляет одно из значений — то, что оператор написал под тем же
 * ключом раньше, исчезает без отказа и без следа. {@link
 * StreamReadFeature#STRICT_DUPLICATE_DETECTION} превращает это в исключение,
 * несущее и ключ, и точное место документа, в котором он повторился.
 *
 * <p><b>Ни повтор, ни имя повторённого ключа не выводятся из формулировки
 * сообщения Jackson.</b> Формулировка в публичный контракт библиотеки не
 * входит, а отказ, переставший узнаваться после её правки, вырождается в
 * {@code 400 MALFORMED_REQUEST} без имени ключа — то есть поверхность
 * перестаёт говорить, что именно не так, ровно там, где это нужнее всего.
 * Поэтому повтор устанавливается сравнением двух разборов (строгого и
 * обычного), а имя ключа берётся из указателя места отказа; регулярное
 * выражение остаётся запасным путём на случай исключения без разборщика.
 */
final class StrictDocumentParser {

    private static final JsonMapper STRICT = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();

    /**
     * Тот же разбор без единственной включённой выше настройки — мера того,
     * что эта настройка добавила.
     */
    private static final JsonMapper LENIENT = JsonMapper.builder().build();

    /**
     * Сообщение Jackson о повторе. Запасной путь к имени ключа: используется
     * только тогда, когда исключение не несёт разборщика и указателя места
     * взять неоткуда.
     */
    private static final Pattern DUPLICATE_FIELD_MESSAGE = Pattern.compile("Duplicate field '(.*)'");

    /** Имя ключа не удалось установить ни указателем, ни сообщением. */
    private static final String UNNAMED_KEY = "(the parser named no key)";

    private StrictDocumentParser() {
    }

    /**
     * @throws DuplicateKeyException если один и тот же ключ объявлен в одном
     *         объекте дважды
     * @throws IOException если тело нельзя разобрать как JSON вовсе — те же
     *         случаи, что и раньше отвечали {@code MALFORMED_REQUEST}
     */
    static JsonNode parse(String rawBody) throws IOException, DuplicateKeyException {
        try {
            JsonNode parsed = STRICT.readTree(rawBody);
            if (parsed == null || parsed.isMissingNode()) {
                // readTree(String) на пустом содержимом отвечает MissingNode, а не
                // бросает — в отличие от readValue, которым читал тело конвертер
                // Spring, пока этот путь не стал читать его сам.
                throw new EOFException("The request body is empty");
            }
            return parsed;
        } catch (JsonProcessingException e) {
            if (readableWithoutStrictness(rawBody)) {
                JsonPointer where = pointerOf(e);
                throw new DuplicateKeyException(keyOf(where, e), where == null ? "/" : where.toString());
            }
            throw e;
        }
    }

    /**
     * Обнаружение повтора, не зависящее от формулировки: обычный разбор
     * отличается от строгого ровно тем, что повтор ключа не замечает, поэтому
     * тело, которое он читает, а строгий отверг, повторяет ключ — и никакой
     * другой причиной этого расхождения быть не может.
     */
    private static boolean readableWithoutStrictness(String rawBody) {
        try {
            LENIENT.readTree(rawBody);
            return true;
        } catch (IOException lenientRefusedItToo) {
            return false;
        }
    }

    /**
     * Имя повторённого ключа — последний сегмент указателя места отказа: в
     * момент, когда Jackson замечает повтор, имя уже стало текущим в контексте
     * разбора, поэтому указатель заканчивается именно им. Сегмент возвращается
     * уже раскодированным ({@code ~1} → {@code /}), то есть таким, каким ключ
     * написан в документе.
     */
    private static String keyOf(JsonPointer where, JsonProcessingException e) {
        if (where != null && where.last() != null) {
            return where.last().getMatchingProperty();
        }
        Matcher matcher = DUPLICATE_FIELD_MESSAGE.matcher(String.valueOf(e.getOriginalMessage()));
        return matcher.find() ? matcher.group(1) : UNNAMED_KEY;
    }

    /**
     * JSON-указатель места повтора — там, где ключ написан второй раз, — или
     * {@code null}, если процессор недоступен (более новая версия Jackson,
     * переставшая его нести).
     */
    private static JsonPointer pointerOf(JsonProcessingException e) {
        if (e.getProcessor() instanceof JsonParser parser) {
            return parser.getParsingContext().pathAsPointer();
        }
        return null;
    }

    /** Документ отклонён: один и тот же ключ дважды в одном объекте (FAPI-14.1). */
    static final class DuplicateKeyException extends Exception {

        private static final long serialVersionUID = 1L;

        private final transient ConfigViolation violation;

        private DuplicateKeyException(String key, String path) {
            super("Duplicate key '" + key + "' at " + path);
            this.violation = ConfigViolation.envelope(path,
                    "Key '" + key + "' is declared twice in the same object. Parsing keeps only one of"
                            + " the two values and drops the other silently, so this document may not"
                            + " mean what its author wrote; rename or remove one of the two occurrences");
        }

        ConfigViolation violation() {
            return violation;
        }
    }
}
