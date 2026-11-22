package org.tasksyncronizer.core.mapping;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Finds calls of one built-in resolve function in an expression and counts what
 * each was given, so the save path can refuse a call carrying more than the
 * engine leaves to the author (MAP-3.8, MAP-4.4).
 *
 * <p>Text, not an abstract syntax tree, because the expression library exposes
 * none. A scanner is enough for the one question asked of it, and it is written
 * to be wrong in the safe direction: everything that is not code is skipped
 * whole — quoted text of all three kinds JSONata has ({@code '...'},
 * {@code "..."} and the backquoted names every TFS field needs) and block
 * comments — so a comma inside {@code `System.Tags, extra`}, and a comma inside
 * a comment, are not read as argument separators and no correct document is
 * refused for either.
 *
 * <p><b>One pass, and one place that decides what is not code.</b> The scan used
 * to be two loops — an outer one finding the calls and an inner one counting one
 * call's arguments — and they disagreed in both directions. The inner loop knew
 * nothing of comments, so a comma commented out inside a call's parentheses was
 * counted as a separator and a correct document was refused; and it returned the
 * index <em>past</em> the whole call, so a call nested inside another call's
 * arguments was never examined at all, which let the retired two-argument form
 * through whenever it was written inside a one-argument one. A stack of open
 * brackets makes both impossible: every character is classified once, and a call
 * is counted wherever it sits.
 *
 * <p>It has to be refused at save time and cannot be caught later: the retired
 * form {@code $mapEnum(x, 'status')} is still a legal call, and its second
 * argument used to mean "resolve backwards". Left to the runtime it would be a
 * document that validates, resolves, and produces the wrong canonical value on
 * every single read (MAP-13).
 */
final class ResolveCalls {

    /** The one-argument enum resolve function; its address is derived (MAP-3.8). */
    static final String MAP_ENUM = "$mapEnum";

    /** The user resolve function; its two arguments are the value and the match type (MAP-4.4). */
    static final String RESOLVE_USER = "$resolveUser";

    private ResolveCalls() {
    }

    /**
     * @return how many arguments each call of {@code function} in
     * {@code expression} carries, in the order the calls open. A bare mention
     * that is not a call — the function passed to {@code $map} as a value — is
     * not here: it is applied with whatever arguments {@code $map} supplies, so
     * it carries nothing the author could have restated wrongly.
     */
    static List<Integer> argumentCountsOf(String function, String expression) {
        List<Integer> counts = new ArrayList<>();
        Deque<Frame> open = new ArrayDeque<>();
        boolean callAhead = false;
        int index = 0;

        while (index < expression.length()) {
            char current = expression.charAt(index);

            if (isQuote(current)) {
                noteContent(open);
                callAhead = false;
                index = endOfQuoted(expression, index);
                continue;
            }
            if (expression.startsWith("/*", index)) {
                // Neither content nor a separator: a comment between the name
                // and its parenthesis leaves the call a call.
                index = endOfComment(expression, index);
                continue;
            }
            if (Character.isWhitespace(current)) {
                index++;
                continue;
            }
            if (isOpening(current)) {
                noteContent(open);
                boolean opensACall = callAhead && current == '(';
                if (opensACall) {
                    // The slot is taken now and filled when the call closes, so
                    // the counts come back in the order the calls appear even
                    // though a nested call closes before the one holding it.
                    counts.add(0);
                }
                open.push(new Frame(opensACall ? counts.size() - 1 : Frame.NOT_A_CALL));
                callAhead = false;
                index++;
                continue;
            }
            if (isClosing(current)) {
                close(open.poll(), counts);
                callAhead = false;
                index++;
                continue;
            }
            if (current == ',' && !open.isEmpty()) {
                open.peek().separators++;
                callAhead = false;
                index++;
                continue;
            }
            if (expression.startsWith(function, index)
                    && !continuesIdentifier(expression, index + function.length())) {
                noteContent(open);
                callAhead = true;
                index += function.length();
                continue;
            }
            noteContent(open);
            callAhead = false;
            index++;
        }
        // An unbalanced expression is not this rule's to report: it fails to
        // compile, and that violation is raised beside this one. What was
        // counted so far is still reported, so an unclosed bracket does not
        // also hide a call's extra argument.
        while (!open.isEmpty()) {
            close(open.poll(), counts);
        }
        return List.copyOf(counts);
    }

    private static void close(Frame frame, List<Integer> counts) {
        if (frame != null && frame.slot != Frame.NOT_A_CALL) {
            counts.set(frame.slot, frame.arguments());
        }
    }

    private static void noteContent(Deque<Frame> open) {
        Frame innermost = open.peek();
        if (innermost != null) {
            innermost.carriesSomething = true;
        }
    }

    /**
     * One bracket that is still open, and — for a call of the function being
     * looked for — the position in the answer its count belongs at.
     */
    private static final class Frame {

        private static final int NOT_A_CALL = -1;

        private final int slot;
        private int separators;
        private boolean carriesSomething;

        private Frame(int slot) {
            this.slot = slot;
        }

        private int arguments() {
            if (separators > 0) {
                return separators + 1;
            }
            return carriesSomething ? 1 : 0;
        }
    }

    private static boolean isOpening(char character) {
        return character == '(' || character == '[' || character == '{';
    }

    private static boolean isClosing(char character) {
        return character == ')' || character == ']' || character == '}';
    }

    private static boolean isQuote(char character) {
        return character == '\'' || character == '"' || character == '`';
    }

    /** @return the index just past the closing quote */
    private static int endOfQuoted(String expression, int start) {
        char quote = expression.charAt(start);
        for (int index = start + 1; index < expression.length(); index++) {
            char current = expression.charAt(index);
            if (current == '\\' && quote != '`') {
                index++;
                continue;
            }
            if (current == quote) {
                return index + 1;
            }
        }
        return expression.length();
    }

    /** @return the index just past the closing {@code *}{@code /} */
    private static int endOfComment(String expression, int start) {
        int close = expression.indexOf("*/", start + 2);
        return close < 0 ? expression.length() : close + 2;
    }

    private static boolean continuesIdentifier(String expression, int index) {
        if (index >= expression.length()) {
            return false;
        }
        char next = expression.charAt(index);
        return Character.isLetterOrDigit(next) || next == '_';
    }
}
