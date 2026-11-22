package org.tasksyncronizer.core.mapping;

import com.dashjoin.jsonata.Jsonata;
import com.dashjoin.jsonata.Utils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.NullNode;

import java.util.Objects;

/**
 * One {@code read} or {@code write} expression of a mapped field, compiled once
 * and evaluated with the three built-in resolve functions bound (D100).
 *
 * <p>The functions come from the {@link ResolutionContext} of the side being
 * evaluated rather than from the expression, because the same expression text
 * is evaluated for both sides of a flow — see {@link ResolveFunctions}.
 */
public final class MappingExpression {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * The name a write expression reaches the whole canonical record by
     * (MAP-8.4). Spelled once here; {@code docs/mapping-configuration.md} is
     * the other place it appears.
     */
    private static final String RECORD_VARIABLE = "record";

    private final Jsonata compiled;

    private MappingExpression(Jsonata compiled) {
        this.compiled = compiled;
    }

    /**
     * @throws MappingExpressionException if the text is not a usable JSONata
     * expression — a fault of the document, caught while its author can still
     * fix it (the {@code mappings} and {@code skipRules} section checks compile
     * every expression at save time for exactly that reason)
     */
    public static MappingExpression compile(String expression) {
        Objects.requireNonNull(expression, "expression");
        try {
            Jsonata compiled = Jsonata.jsonata(expression);
            // The library otherwise flattens its own null marker into a Java
            // null on the way out, which is the one distinction this capability
            // may not lose: see evaluate().
            compiled.setOutputConvertNulls(false);
            return new MappingExpression(compiled);
        } catch (RuntimeException e) {
            throw MappingExpressionException.notCompilable(expression, e);
        }
    }

    /**
     * @return the value the expression produced; {@link JsonNode#isMissingNode()
     * a missing node} when it produced nothing — the shape a vanished field
     * takes (D10) — and a {@link NullNode} when it produced a JSON null, which
     * is a field the external system explicitly cleared and a value to
     * propagate like any other
     * @throws UnresolvedValueException when a resolve function had no answer;
     * the field's policy decides what that means (D26, D70, D93)
     * @throws MappingExpressionException if evaluation itself failed
     */
    public JsonNode evaluate(JsonNode input, ResolutionContext context) {
        return evaluate(input, null, context);
    }

    /**
     * Evaluates with the whole record of this direction bound to
     * {@code $record}, alongside {@code $} — which stays what it always was
     * (MAP-8.4, D-M11).
     *
     * <p>Only the write channel needs this: a read expression is already
     * evaluated over the native record, so {@code $} is the record there. A
     * write expression is evaluated over the canonical <em>value</em> of its own
     * field, and D99 forbids fetching the native record to make up the
     * difference — so the canonical record is passed alongside rather than
     * instead. Passing it instead would have rewritten every write expression
     * ever authored for no gain: reaching for another field is the minority
     * case.
     *
     * @param record the record to bind to {@code $record}, or {@code null} to
     *               bind nothing
     */
    public JsonNode evaluate(JsonNode input, JsonNode record, ResolutionContext context) {
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(context, "context");

        Object result;
        // A compiled expression carries mutable evaluation state, so two flows
        // sharing one must not evaluate it at the same time. Contention is
        // nominal: a flow's own cycles are already serialized by its advisory
        // lock (D34).
        synchronized (this) {
            Jsonata.Frame frame = compiled.createFrame();
            context.functions().bindInto(frame);
            if (record != null) {
                frame.bind(RECORD_VARIABLE, context.preparedBinding(record));
            }
            try {
                result = compiled.evaluate(context.prepared(input), frame);
            } catch (UnresolvedValueException e) {
                throw e;
            } catch (RuntimeException e) {
                throw unwrap(e);
            }
        }
        return toJson(result);
    }

    /**
     * The two empties the library hands back are not one empty: {@code null} is
     * "the path matched nothing", while its own null marker is "the path
     * matched a JSON null". Collapsing them would make a field an external
     * system cleared indistinguishable from a field that vanished (D10) — the
     * clearing would never propagate, and the old value would stay in the canon
     * and in the other system for good.
     *
     * <p>Below the top level the marker is converted the way the library itself
     * would have, so a produced object carries ordinary JSON nulls.
     */
    private static JsonNode toJson(Object result) {
        if (result == null) {
            return MissingNode.getInstance();
        }
        if (result == Jsonata.NULL_VALUE) {
            return NullNode.getInstance();
        }
        return MAPPER.valueToTree(Utils.convertNulls(result));
    }

    /**
     * The library wraps anything a bound function throws in a
     * {@link RuntimeException}, so an unresolved value would otherwise reach
     * the caller as a generic failure — and be reported as a broken expression
     * rather than as the incident or deferral it is.
     */
    private static RuntimeException unwrap(RuntimeException thrown) {
        for (Throwable cause = thrown.getCause(); cause != null; cause = cause.getCause()) {
            if (cause instanceof UnresolvedValueException unresolved) {
                return unresolved;
            }
        }
        return MappingExpressionException.evaluationFailed(thrown);
    }
}
