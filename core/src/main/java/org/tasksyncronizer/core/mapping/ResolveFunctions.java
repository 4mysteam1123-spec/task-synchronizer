package org.tasksyncronizer.core.mapping;

import com.dashjoin.jsonata.Jsonata;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;

import java.util.List;
import java.util.Optional;

/**
 * The three functions of D100, bound into an evaluation's frame.
 *
 * <p>Registered by the core, in one place, for every flow: a flow's
 * configuration declares <em>which</em> correspondence, user match or source to resolve
 * against, never <em>how</em> to resolve it. That is what keeps two flows
 * mapping the same kind of value from drifting apart, and what lets a fix to
 * resolution reach every flow without a configuration edit.
 *
 * <p>Built per {@link ResolutionContext} rather than per evaluation: each
 * function closes over the context of the side being evaluated, which is fixed
 * for a whole cycle, while binding them into the compiled expression instead
 * would tie that expression to whichever side compiled it first.
 */
final class ResolveFunctions {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Jsonata.JFunction mapEnum;
    private final Jsonata.JFunction resolveUser;
    private final Jsonata.JFunction lookup;

    ResolveFunctions(ResolutionContext context) {
        this.mapEnum = Jsonata.function("mapEnum",
                (Jsonata.FnVarArgs<Object>) args -> mapEnum(context, args), null);
        this.resolveUser = Jsonata.function("resolveUser",
                (Jsonata.FnVarArgs<Object>) args -> resolveUser(context, args), null);
        this.lookup = Jsonata.function("lookup",
                (Jsonata.FnVarArgs<Object>) args -> lookup(context, args), null);
    }

    void bindInto(Jsonata.Frame frame) {
        frame.bind("mapEnum", mapEnum);
        frame.bind("resolveUser", resolveUser);
        frame.bind("lookup", lookup);
    }

    /**
     * {@code $mapEnum(value)} — D100, D45 as rewritten, D44.
     *
     * <p>One argument, and no reverse flag. The address is the canonical field
     * being evaluated and the direction is the section the expression sits in,
     * both of which the engine already knows: a call that carried them would be
     * the author restating what the surrounding declaration says, and a
     * restatement that can disagree with it.
     *
     * <p>A call with more arguments is refused when the document is saved
     * (MAP-3.8). It has to be refused there rather than here: the previous form
     * {@code $mapEnum(x, 'status')} is still a legal call, and its second
     * argument would have read as "resolve backwards" — a valid configuration
     * producing wrong canonical values on every read.
     */
    private static Object mapEnum(ResolutionContext context, List<?> args) {
        Object value = argument(args, 0);
        if (unresolvable(value)) {
            return value;
        }
        // The address and the direction are the context's, and so is recording
        // what was resolved (DRY-4): the call carries only the value.
        return context.mapEnum(text(value));
    }

    /**
     * {@code $resolveUser(value, matchType)} — D100, D26, MAP-4.
     *
     * <p>Two arguments, and no reverse flag. Which way round to resolve is the
     * section the expression sits in — a user field's {@code write} starts from
     * the canonical value and needs the native identifier back — and the engine
     * already knows it, exactly as it knows {@code $mapEnum}'s direction: MAP-4
     * requires the reverse direction to be requested "the same way
     * {@code $mapEnum()}'s is", and since MAP-3 that way is derivation.
     *
     * <p>What the flag cost while it was written by hand is why it is gone
     * rather than merely optional: a write expression that omitted it asked the
     * registry to match an internal identity as if it were a native one, and
     * every outgoing user field reported an unmapped user the moment the
     * registry stopped being empty — a document nobody rejected, failing on
     * live data. A call still carrying it is refused when the document is saved
     * (MAP-4.4).
     */
    private static Object resolveUser(ResolutionContext context, List<?> args) {
        Object value = argument(args, 0);
        String matchType = text(argument(args, 1));
        boolean reversed = context.resolvingBackwards();
        if (unresolvable(value)) {
            return value;
        }
        String identifier = text(value);
        // Reported on the way in, whatever the registry answers: what a
        // coverage pass accumulates is the question (COV-5). The address is the
        // context's, as it is for a correspondence — a call carries the value
        // and the match, never the field.
        String canonField = context.canonFieldInScope();
        if (canonField != null) {
            context.encountered(
                    new Encounter.UserIdentifier(canonField, matchType, identifier, reversed));
        }
        Optional<String> resolved = reversed
                ? context.users().toNative(identifier, matchType)
                : context.users().resolve(identifier, matchType);
        resolved.ifPresent(identity ->
                context.resolved(new Resolution.UserIdentity(matchType, identifier, identity, reversed)));
        return resolved.orElseThrow(() -> new UnresolvedValueException(
                UnresolvedValueException.Cause.USER_NOT_MAPPED,
                reversed
                        ? "no native identifier is recorded for user identity '" + identifier
                                + "' matched by " + matchType
                        : "no user identity matches '" + identifier + "' by " + matchType));
    }

    /** {@code $lookup(sourceFlow, sourceSelection, sourcePath, joinValue)} — D92, D94, D100. */
    private static Object lookup(ResolutionContext context, List<?> args) {
        String sourceFlow = text(argument(args, 0));
        String sourceSelection = text(argument(args, 1));
        String sourcePath = text(argument(args, 2));
        Object joinValue = argument(args, 3);
        JsonNode join = unresolvable(joinValue)
                ? MissingNode.getInstance()
                : MAPPER.valueToTree(joinValue);

        MappingOutcome outcome =
                CrossFlowLookup.valueOf(sourceFlow, sourceSelection, sourcePath, join, context);
        return switch (outcome) {
            case MappingOutcome.Resolved resolved -> MAPPER.convertValue(resolved.value(), Object.class);
            // The same "references nothing" the kind-driven path reports as
            // Absent; inside an expression that is the absence of a value, which
            // JSONata spells as nothing at all.
            case MappingOutcome.Absent ignored -> null;
            case MappingOutcome.Deferred deferred -> throw new UnresolvedValueException(
                        UnresolvedValueException.Cause.SOURCE_NOT_READY, deferred.reason());
            // Unreachable: the primitive resolves, defers, or finds nothing to
            // look up. Stated rather than defaulted so a fourth outcome added
            // later stops here instead of being silently read as one of these.
            case MappingOutcome.Incident incident -> throw new IllegalStateException(
                    "a cross-flow lookup does not produce an incident: " + incident.detail());
        };
    }

    /**
     * Nothing to resolve: the value is either absent from the record ({@code
     * null}) or explicitly cleared in the external system ({@link
     * Jsonata#NULL_VALUE}). Both are returned unchanged rather than sent to a
     * correspondence or a registry — a cleared field is a value to propagate
     * (D10), not a value nobody mapped.
     */
    private static boolean unresolvable(Object value) {
        return value == null || value == Jsonata.NULL_VALUE;
    }

    private static Object argument(List<?> args, int index) {
        return index < args.size() ? args.get(index) : null;
    }

    /**
     * A correspondence's native value is text, while an external system may
     * hand back the same status as a number. Whole numbers lose the fractional tail the parser
     * gives them, so {@code 20} and {@code "20"} address one entry rather
     * than two.
     */
    private static String text(Object value) {
        if (value instanceof Number number && number.doubleValue() == Math.rint(number.doubleValue())
                && !(value instanceof java.math.BigDecimal decimal && decimal.scale() > 0)) {
            return String.valueOf(number.longValue());
        }
        return String.valueOf(value);
    }
}
