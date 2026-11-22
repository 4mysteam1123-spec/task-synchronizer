package org.tasksyncronizer.connectors.sferatasks;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * As much of sferaTasks' {@code sfera-dsl} as the connector actually issues,
 * plus the three refusals the live instance answers with.
 *
 * <p>Written from {@code recorded/errors/} and {@code recorded/watermark/}, not
 * from the published grammar, and the refusals are the point of it:
 *
 * <ul>
 *   <li>an identifier the system does not know is a {@code 400}, which is what
 *       makes a bad selection fail loudly on the first listing rather than
 *       quietly find nothing (D-SF13);</li>
 *   <li>{@code number} refuses ordering comparisons outright — {@code 400
 *       Unsupported condition 'GREATER'};</li>
 *   <li>{@code id} accepts them, answers {@code 200}, and <b>matches
 *       nothing</b> (D-SF6). A connector that paginated on it would report an
 *       exhausted side after zero records, and no status code would say so.</li>
 * </ul>
 */
final class SferaTasksQl {

    /**
     * Spelled out here rather than taken from the connector: a fixture that
     * read its wire format off the code under test could not disagree with it,
     * and disagreeing is what it is for.
     */
    private static final String NUMBER = "number";
    private static final String UPDATE_DATE = "updateDate";

    /** Raised as the instance's {@code 400}: a refusal on the query's merits. */
    static final class Refused extends RuntimeException {
        Refused(String message) {
            super(message);
        }
    }

    private final Set<String> knownIdentifiers;

    SferaTasksQl(Set<String> knownIdentifiers) {
        this.knownIdentifiers = knownIdentifiers;
    }

    /**
     * @param query    the {@code query} parameter, absent for an unfiltered listing
     * @param stored   the entity's stored change time, at the sub-second precision
     *                 the wire never shows (D-SF14)
     */
    boolean matches(String query, ObjectNode entity, Instant stored) {
        if (query == null || query.isBlank()) {
            return true;
        }
        for (String term : conjunctsOf(query)) {
            if (!matchesTerm(term, entity, stored)) {
                return false;
            }
        }
        return true;
    }

    /** Splits on {@code and} at parenthesis depth zero, leaving groups intact. */
    private static List<String> conjunctsOf(String query) {
        List<String> terms = new ArrayList<>();
        int depth = 0;
        int start = 0;
        boolean quoted = false;
        for (int at = 0; at < query.length(); at++) {
            char character = query.charAt(at);
            if (character == '"') {
                quoted = !quoted;
            } else if (!quoted && character == '(') {
                depth++;
            } else if (!quoted && character == ')') {
                depth--;
            } else if (!quoted && depth == 0 && query.startsWith(" and ", at)) {
                terms.add(query.substring(start, at));
                start = at + " and ".length();
                at = start - 1;
            }
        }
        terms.add(query.substring(start));
        return terms;
    }

    private boolean matchesTerm(String term, ObjectNode entity, Instant stored) {
        String trimmed = term.trim();
        if (trimmed.startsWith("(") && trimmed.endsWith(")")) {
            return matchesGroup(trimmed.substring(1, trimmed.length() - 1), entity, stored);
        }
        int inAt = indexOfOperator(trimmed, " in ");
        if (inAt > 0) {
            String identifier = trimmed.substring(0, inAt).trim();
            List<String> values = valuesOf(trimmed.substring(inAt + " in ".length()).trim());
            return values.contains(scalarOf(identifier, entity));
        }
        for (String operator : List.of(">=", "<=", "!=", ">", "<", "=")) {
            int at = indexOfOperator(trimmed, operator);
            if (at > 0) {
                String identifier = trimmed.substring(0, at).trim();
                String value = unquote(trimmed.substring(at + operator.length()).trim());
                return compare(identifier, operator, value, entity, stored);
            }
        }
        throw new Refused("Некорректный запрос: cannot parse '" + trimmed + "'");
    }

    /**
     * A disjunction, which the grammar does compose — and which the connector
     * deliberately never issues, because the branch a keyset walk would put in
     * it is dead twice over (D-SF6, D-SF14).
     */
    private boolean matchesGroup(String group, ObjectNode entity, Instant stored) {
        for (String alternative : group.split(" or ")) {
            if (matches(alternative.trim(), entity, stored)) {
                return true;
            }
        }
        return false;
    }

    private boolean compare(String identifier, String operator, String value, ObjectNode entity, Instant stored) {
        requireKnown(identifier);
        if (identifier.equals(NUMBER) && !operator.equals("=") && !operator.equals("!=")) {
            throw new Refused("Некорректный запрос: Unsupported condition '"
                    + conditionNameOf(operator) + "' for identifier '" + identifier + "'");
        }
        if (identifier.equals("id")) {
            // Accepted, answered 200, and matching nothing — the observation
            // this whole cursor design exists for (D-SF6, errors/id-*.json).
            return false;
        }
        if (identifier.equals(UPDATE_DATE)) {
            return compareInstant(stored, operator, Instant.parse(value));
        }
        String actual = scalarOf(identifier, entity);
        return switch (operator) {
            case "=" -> value.equals(actual);
            case "!=" -> !value.equals(actual);
            default -> actual != null && sign(actual.compareTo(value), operator);
        };
    }

    /**
     * The stored value against a bound written at wire precision. Nothing
     * rounds here: the instance stores a fraction and serializes without it, so
     * {@code = T} taken from its own answer matches nothing at all (D-SF14).
     */
    private static boolean compareInstant(Instant stored, String operator, Instant bound) {
        return sign(stored.compareTo(bound), operator);
    }

    private static boolean sign(int comparison, String operator) {
        return switch (operator) {
            case "=" -> comparison == 0;
            case "!=" -> comparison != 0;
            case ">" -> comparison > 0;
            case ">=" -> comparison >= 0;
            case "<" -> comparison < 0;
            case "<=" -> comparison <= 0;
            default -> throw new Refused("Некорректный запрос: unsupported operator " + operator);
        };
    }

    private static String conditionNameOf(String operator) {
        return switch (operator) {
            case ">" -> "GREATER";
            case ">=" -> "GREATER_OR_EQUAL";
            case "<" -> "LESS";
            case "<=" -> "LESS_OR_EQUAL";
            default -> operator;
        };
    }

    private void requireKnown(String identifier) {
        if (!knownIdentifiers.contains(identifier)) {
            throw new Refused("Некорректный запрос: Unsupported identifier '" + identifier + "'");
        }
    }

    private String scalarOf(String identifier, ObjectNode entity) {
        requireKnown(identifier);
        JsonNode value = entity.get(identifier);
        return value == null || value.isNull() ? null : value.asText();
    }

    /** The first occurrence outside a quoted literal. */
    private static int indexOfOperator(String term, String operator) {
        boolean quoted = false;
        for (int at = 0; at < term.length(); at++) {
            char character = term.charAt(at);
            if (character == '"') {
                quoted = !quoted;
            } else if (!quoted && term.startsWith(operator, at)) {
                return at;
            }
        }
        return -1;
    }

    private static List<String> valuesOf(String list) {
        String inner = list.startsWith("(") ? list.substring(1, list.lastIndexOf(')')) : list;
        List<String> values = new ArrayList<>();
        for (String value : inner.split(",")) {
            values.add(unquote(value.trim()));
        }
        return values;
    }

    private static String unquote(String value) {
        return value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")
                ? value.substring(1, value.length() - 1)
                : value;
    }
}
