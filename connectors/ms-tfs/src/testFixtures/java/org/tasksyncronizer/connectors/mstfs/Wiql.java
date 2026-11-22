package org.tasksyncronizer.connectors.mstfs;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

/**
 * Enough of WIQL for the fixture to <b>answer</b> the queries this connector
 * issues, rather than replay a page somebody wrote by hand.
 *
 * <p>The difference matters for exactly the properties the read path exists to
 * hold. A canned page can be made to demonstrate "no record is skipped across a
 * page boundary" by construction, which is why it would prove nothing; a
 * fixture that evaluates the predicate the connector actually sent, over a
 * store the test mutated between two page reads, cannot.
 *
 * <p>The grammar is the subset the connector emits and nothing more —
 * {@code AND}/{@code OR}, parentheses, comparison, {@code IN}, {@code UNDER} —
 * so a connector that started emitting something else fails here loudly instead
 * of being quietly tolerated.
 */
public final class Wiql {

    /** Fields whose values come off the record rather than out of its field map. */
    static final String ID = "System.Id";
    static final String CHANGED_DATE = "System.ChangedDate";

    private final List<String> tokens;
    private int position;

    private Wiql(List<String> tokens) {
        this.tokens = tokens;
    }

    /**
     * Compiles one {@code WHERE} predicate into a test over a record's fields.
     *
     * @param lookup a field's value by reference name, or {@code null} when the
     *               record does not carry it
     * @throws IllegalArgumentException on anything outside the supported
     *                                  grammar — the fixture refusing to guess
     *                                  is how a connector emitting an
     *                                  unsupported predicate is noticed
     */
    static Predicate compile(String where) {
        Wiql parser = new Wiql(tokenize(where));
        Predicate predicate = parser.disjunction();
        if (parser.position < parser.tokens.size()) {
            throw new IllegalArgumentException(
                    "unparsed WIQL from token " + parser.position + ": " + parser.tokens.subList(
                            parser.position, parser.tokens.size()));
        }
        return predicate;
    }

    /** A compiled predicate over one record's fields. */
    interface Predicate {
        boolean test(Function<String, JsonNode> lookup);
    }

    // ------------------------------------------------------------- the grammar

    private Predicate disjunction() {
        Predicate left = conjunction();
        while (peekKeyword("OR")) {
            position++;
            Predicate right = conjunction();
            Predicate first = left;
            left = lookup -> first.test(lookup) || right.test(lookup);
        }
        return left;
    }

    private Predicate conjunction() {
        Predicate left = factor();
        while (peekKeyword("AND")) {
            position++;
            Predicate right = factor();
            Predicate first = left;
            left = lookup -> first.test(lookup) && right.test(lookup);
        }
        return left;
    }

    private Predicate factor() {
        if (peek("(")) {
            position++;
            Predicate inner = disjunction();
            expect(")");
            return inner;
        }
        return comparison();
    }

    private Predicate comparison() {
        String field = fieldName(next());
        String operator = next().toUpperCase(Locale.ROOT);

        if (operator.equals("IN")) {
            expect("(");
            List<String> values = new ArrayList<>();
            values.add(literal(next()));
            while (peek(",")) {
                position++;
                values.add(literal(next()));
            }
            expect(")");
            Set<String> allowed = Set.copyOf(values);
            return lookup -> {
                JsonNode value = lookup.apply(field);
                return value != null && allowed.contains(value.asText());
            };
        }
        if (operator.equals("UNDER")) {
            String prefix = literal(next());
            return lookup -> {
                JsonNode value = lookup.apply(field);
                if (value == null) {
                    return false;
                }
                String path = value.asText();
                return path.equals(prefix) || path.startsWith(prefix + "\\");
            };
        }

        String raw = next();
        return lookup -> {
            JsonNode value = lookup.apply(field);
            if (value == null) {
                return false;
            }
            return matches(operator, value, raw);
        };
    }

    // ------------------------------------------------------------- evaluation

    private static boolean matches(String operator, JsonNode value, String raw) {
        int comparison = compare(value, raw);
        return switch (operator) {
            case "=" -> comparison == 0;
            case "<>", "!=" -> comparison != 0;
            case ">" -> comparison > 0;
            case ">=" -> comparison >= 0;
            case "<" -> comparison < 0;
            case "<=" -> comparison <= 0;
            default -> throw new IllegalArgumentException("unsupported WIQL operator: " + operator);
        };
    }

    /**
     * Compares by the shape of the literal, not by the field's declared type —
     * the fixture has no schema at this point, and the connector only ever
     * compares a date to a quoted timestamp and an id to a bare number.
     */
    private static int compare(JsonNode value, String raw) {
        if (!isQuoted(raw)) {
            return Long.compare(value.asLong(), Long.parseLong(raw));
        }
        String text = literal(raw);
        Instant asInstant = instantOrNull(text);
        if (asInstant != null) {
            Instant valueAsInstant = instantOrNull(value.asText());
            if (valueAsInstant != null) {
                return valueAsInstant.compareTo(asInstant);
            }
        }
        return value.asText().compareTo(text);
    }

    static Instant instantOrNull(String text) {
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /**
     * The same comparison a server storing change times at second precision
     * would make — every value truncated before it is compared, so a
     * sub-second-precision anchor selects the whole second it falls in
     * (TFS-4.4).
     */
    static Function<String, JsonNode> atSecondPrecision(Function<String, JsonNode> lookup) {
        return field -> {
            JsonNode value = lookup.apply(field);
            if (value == null || !CHANGED_DATE.equals(field) || !value.isTextual()) {
                return value;
            }
            Instant instant = instantOrNull(value.asText());
            return instant == null
                    ? value
                    : com.fasterxml.jackson.databind.node.TextNode.valueOf(
                            instant.truncatedTo(ChronoUnit.SECONDS).toString());
        };
    }

    // ------------------------------------------------------------- tokenizing

    private static List<String> tokenize(String where) {
        List<String> tokens = new ArrayList<>();
        int index = 0;
        while (index < where.length()) {
            char character = where.charAt(index);
            if (Character.isWhitespace(character)) {
                index++;
            } else if (character == '[') {
                int end = where.indexOf(']', index);
                if (end < 0) {
                    throw new IllegalArgumentException("unterminated field name in WIQL: " + where);
                }
                tokens.add(where.substring(index, end + 1));
                index = end + 1;
            } else if (character == '\'' || character == '"') {
                StringBuilder text = new StringBuilder().append(character);
                index++;
                while (index < where.length()) {
                    char inner = where.charAt(index);
                    if (inner == character) {
                        // A doubled quote is one literal quote, not the end.
                        if (index + 1 < where.length() && where.charAt(index + 1) == character) {
                            text.append(character).append(character);
                            index += 2;
                            continue;
                        }
                        text.append(character);
                        index++;
                        break;
                    }
                    text.append(inner);
                    index++;
                }
                tokens.add(text.toString());
            } else if ("()," .indexOf(character) >= 0) {
                tokens.add(String.valueOf(character));
                index++;
            } else if ("<>=!".indexOf(character) >= 0) {
                int end = index + 1;
                while (end < where.length() && "<>=!".indexOf(where.charAt(end)) >= 0) {
                    end++;
                }
                tokens.add(where.substring(index, end));
                index = end;
            } else {
                int end = index;
                while (end < where.length()
                        && !Character.isWhitespace(where.charAt(end))
                        && "(),<>=!'\"[".indexOf(where.charAt(end)) < 0) {
                    end++;
                }
                tokens.add(where.substring(index, end));
                index = end;
            }
        }
        return tokens;
    }

    private String next() {
        if (position >= tokens.size()) {
            throw new IllegalArgumentException("WIQL ended early: " + tokens);
        }
        return tokens.get(position++);
    }

    private boolean peek(String token) {
        return position < tokens.size() && tokens.get(position).equals(token);
    }

    private boolean peekKeyword(String keyword) {
        return position < tokens.size() && tokens.get(position).equalsIgnoreCase(keyword);
    }

    private void expect(String token) {
        String actual = next();
        if (!actual.equals(token)) {
            throw new IllegalArgumentException("expected '" + token + "' in WIQL, found '" + actual + "'");
        }
    }

    private static String fieldName(String token) {
        if (!token.startsWith("[") || !token.endsWith("]")) {
            throw new IllegalArgumentException("expected a [Field.Name] in WIQL, found: " + token);
        }
        return token.substring(1, token.length() - 1);
    }

    private static boolean isQuoted(String token) {
        return token.length() >= 2
                && (token.charAt(0) == '\'' || token.charAt(0) == '"')
                && token.charAt(token.length() - 1) == token.charAt(0);
    }

    private static String literal(String token) {
        if (!isQuoted(token)) {
            return token;
        }
        char quote = token.charAt(0);
        return token.substring(1, token.length() - 1).replace("" + quote + quote, String.valueOf(quote));
    }
}
