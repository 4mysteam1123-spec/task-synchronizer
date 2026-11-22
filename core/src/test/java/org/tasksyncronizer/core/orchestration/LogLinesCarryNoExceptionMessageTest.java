package org.tasksyncronizer.core.orchestration;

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
 * «Ни тело запроса, ни тело ответа, ни query-строка не пишутся в лог ни на
 * каком уровне» — инвариант из раздела логирования {@code AGENTS.md}, охраняемый
 * обходом дерева, а не одной оговоркой в javadoc.
 *
 * <p><b>Проверяется сообщение исключения, а не слова «body» или «query».</b>
 * Строка лога не содержит тела ответа буквально — она содержит
 * {@code getMessage()} исключения, которое это тело в себя вобрало. Так это и
 * попало в дерево: {@code MsTfsFailures.classify} собирает сообщение как
 * {@code what + " failed: " + summarize(cause)}, где {@code summarize} тянет до
 * 512 символов ответа сервера (в записанном случае — 20 089 байт HTML-страницы
 * входа от шлюза), а {@code SferaTasksConnector.exchange} — как
 * {@code method + " " + path}, где path несёт percent-encoded предикат области
 * целиком. Подставленное в {@code LOG.warn("… {}", e.getMessage())}, и то и
 * другое уезжает в лог на каждом падающем такте.
 *
 * <p>Правило того же класса, что {@code EchoClassificationTest} и
 * {@code FlowStateHasOneWriterTest}: нарушается одной безобидной на вид
 * строкой в любом месте дерева, не проявляется ни в одном другом тесте — лог
 * по-прежнему пишется, ничего не падает, — и обнаруживается только тогда, когда
 * кто-то читает лог и находит там чужой секрет.
 *
 * <p><b>Что правило не запрещает:</b> передать само исключение последним
 * аргументом, чтобы фреймворк напечатал его со стектрейсом. Это отдельное
 * решение о том, сообщается ли отказ вообще; здесь запрещено вклеивать текст
 * внешней системы в <em>форматируемое сообщение</em> — то, что пишется на
 * каждом проходе повторяющегося пути и попадает в строку, которую оператор
 * читает не как отчёт об одном отказе, а как ход работы.
 */
class LogLinesCarryNoExceptionMessageTest {

    /** Начало вызова логгера — поле называют и {@code LOG}, и {@code log}. */
    private static final Pattern LOG_CALL = Pattern.compile(
            "\\b(?:LOG|log|logger|LOGGER)\\s*\\.\\s*(?:trace|debug|info|warn|error)\\s*\\(");

    /** Чтение чужого сообщения — единственное, что запрещено внутри такого вызова. */
    private static final Pattern MESSAGE_READ = Pattern.compile("\\.\\s*get(?:Message|LocalizedMessage)\\s*\\(");

    @Test
    @DisplayName("ни один вызов логгера во всём дереве не подставляет сообщение исключения")
    void noLogCallSplicesAnExceptionMessageIntoItsText() {
        List<String> offenders = new ArrayList<>();
        ProductionSources.all().forEach(source -> offenders.addAll(offendingCallsIn(source)));

        assertThat(offenders)
                .as("сообщение исключения — это то, во что коннектор вобрал ответ внешней системы:"
                        + " путь с query-строкой у sferaTasks, до 512 символов тела ответа у TFS."
                        + " Печатать нужно тип отказа; сообщение остаётся исключению и инциденту")
                .isEmpty();
    }

    /**
     * Вызовы логгера этого файла, внутри которых читается чужое сообщение.
     *
     * <p>Границы вызова ищутся подсчётом скобок, а не регулярным выражением:
     * аргументы бывают вложены на несколько уровней
     * ({@code failure.getClass().getSimpleName()}), и выражение, считающее один
     * уровень, молча пропускает вызов, который считает два — то есть охранник
     * оказывается зелёным ровно на тех строках, ради которых написан.
     */
    private static List<String> offendingCallsIn(Path source) {
        String text = read(source);
        List<String> offenders = new ArrayList<>();
        Matcher call = LOG_CALL.matcher(text);
        while (call.find()) {
            int end = closingParenthesisOf(text, call.end() - 1);
            if (end < 0) {
                continue;
            }
            String arguments = text.substring(call.end(), end);
            if (MESSAGE_READ.matcher(arguments).find()) {
                offenders.add(ProductionSources.repositoryRoot().relativize(source)
                        + ":" + lineOf(text, call.start()));
            }
        }
        return offenders;
    }

    /**
     * Индекс скобки, закрывающей открытую на {@code openedAt}, или {@code -1},
     * если файл на ней кончился.
     *
     * <p>Строковые литералы и символьные пропускаются: {@code LOG.info("(")}
     * иначе сдвинул бы счёт и сделал границу вызова произвольной.
     */
    private static int closingParenthesisOf(String text, int openedAt) {
        int depth = 0;
        for (int at = openedAt; at < text.length(); at++) {
            char symbol = text.charAt(at);
            if (symbol == '"' || symbol == '\'') {
                at = endOfLiteral(text, at);
                if (at < 0) {
                    return -1;
                }
                continue;
            }
            if (symbol == '(') {
                depth++;
            } else if (symbol == ')') {
                depth--;
                if (depth == 0) {
                    return at;
                }
            }
        }
        return -1;
    }

    private static int endOfLiteral(String text, int openedAt) {
        char quote = text.charAt(openedAt);
        for (int at = openedAt + 1; at < text.length(); at++) {
            char symbol = text.charAt(at);
            if (symbol == '\\') {
                at++;
            } else if (symbol == quote) {
                return at;
            }
        }
        return -1;
    }

    private static int lineOf(String text, int index) {
        return (int) text.substring(0, index).chars().filter(symbol -> symbol == '\n').count() + 1;
    }

    private static String read(Path source) {
        try {
            return Files.readString(source);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
