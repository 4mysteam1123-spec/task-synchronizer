package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Objects;

/**
 * What the built-in resolve functions resolve against, for one side of one
 * flow: the enum correspondences of the side being evaluated, and the two
 * registries whose contents belong to other capabilities (D100).
 *
 * <p>Passed per evaluation rather than held by the expression, because the same
 * expression text is evaluated for both sides of a flow and for every flow that
 * declares it — a table bound into the expression would make a flow's
 * resolution depend on which flow compiled it first.
 *
 * <p>It is also where the per-evaluation work that does <em>not</em> vary is
 * kept: the three bound functions, which depend only on this context, and the
 * record currently being evaluated in the form JSONata reads. A cycle evaluates
 * every mapped field of a record against one context, so rebuilding either per
 * field would repeat, once per field, work that changes once per record.
 *
 * <p><b>One instance per record, and never a constant.</b> Those slots are
 * mutable, and one of them — the address the resolve functions read the field
 * and the direction out of — is written before every single evaluation. An
 * instance held in a {@code static final} field would be shared by every thread
 * and every db-scheduler worker of the node, which makes one record's address
 * visible to another record's expression: one field's value resolved through
 * another field's correspondences, or written the wrong way round, with nothing
 * to report it. Guarded by {@code ResolutionContextIsNeverSharedTest}, because a
 * constant is an ordinary-looking line that no other test would catch.
 */
public final class ResolutionContext {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final EnumMappings enums;
    private final UserIdentityResolver users;
    private final CrossFlowValueSource lookups;

    /**
     * Where the resolve functions say what they resolved, so that a reader can
     * be told how a value came out and not only what it came out as (DRY-4).
     * {@link ResolutionTrace#off()} for every evaluation but a dry run's.
     */
    private final ResolutionTrace trace;

    /**
     * Where the resolve functions say what they were <em>asked</em> about, on
     * the way in and whatever the answer turns out to be (COV-5).
     * {@link EncounteredValues#ignored()} for every evaluation but a coverage
     * pass's.
     */
    private final EncounteredValues encountered;

    /**
     * Lazily built, deliberately unsynchronized: two threads racing here build
     * two equivalent instances and one wins, which costs an allocation and
     * changes no answer.
     */
    private ResolveFunctions functions;

    /**
     * The last record converted for JSONata, held with the node it came from so
     * the pair is replaced in one assignment — a torn update would hand one
     * record's fields another record's values.
     */
    private Prepared prepared;

    /**
     * The same, for the record a write expression is handed alongside its value
     * (MAP-8.4). A separate slot rather than the same one, because a write
     * evaluates the value and the record in one call: sharing a single slot
     * would make the two evict each other and convert both, per field, for
     * every field of the record.
     */
    private Prepared preparedBinding;

    /**
     * The canonical field an expression is being evaluated for, and the
     * direction it travels in — the address {@code $mapEnum()} resolves
     * against, now that a call names no table of its own (MAP-3).
     *
     * <p>A slot filled before each field rather than a context rebuilt per
     * field, for the same reason the two above are slots: a context is built
     * once per record and every mapped field of that record is evaluated
     * against it, so rebuilding here would repeat, once per field, work that
     * changes once per record.
     *
     * <p>{@code null} while nothing addressable is being evaluated — a skip
     * rule, say, which belongs to no canonical field and to no direction of a
     * field's mapping. {@code $mapEnum()} then has no address, and says so
     * rather than resolving against whatever field happened to be evaluated
     * last.
     */
    private Evaluating evaluating;

    private ResolutionContext(
            EnumMappings enums,
            UserIdentityResolver users,
            CrossFlowValueSource lookups,
            ResolutionTrace trace,
            EncounteredValues encountered) {
        this.enums = Objects.requireNonNull(enums, "enums");
        this.users = Objects.requireNonNull(users, "users");
        this.lookups = Objects.requireNonNull(lookups, "lookups");
        this.trace = Objects.requireNonNull(trace, "trace");
        this.encountered = Objects.requireNonNull(encountered, "encountered");
    }

    public static ResolutionContext of(
            EnumMappings enums, UserIdentityResolver users, CrossFlowValueSource lookups) {
        return new ResolutionContext(
                enums, users, lookups, ResolutionTrace.off(), EncounteredValues.ignored());
    }

    public static ResolutionContext of(
            EnumMappings enums,
            UserIdentityResolver users,
            CrossFlowValueSource lookups,
            ResolutionTrace trace) {
        return new ResolutionContext(enums, users, lookups, trace, EncounteredValues.ignored());
    }

    /**
     * The same, reporting every value the resolve functions are asked about
     * rather than only what they answered (COV-5).
     */
    public static ResolutionContext of(
            EnumMappings enums,
            UserIdentityResolver users,
            CrossFlowValueSource lookups,
            ResolutionTrace trace,
            EncounteredValues encountered) {
        return new ResolutionContext(enums, users, lookups, trace, encountered);
    }

    /**
     * A context with nothing behind it — what a <b>skip rule</b> is decided
     * against (D104, D106).
     *
     * <p>A rule is a business statement about the record as its own system holds
     * it: its condition is written against native values, and resolving first
     * would have it match a translation of the record instead. So none of the
     * three registries is bound, and a {@code $mapEnum()} or {@code
     * $resolveUser()} in a rule's condition raises rather than borrowing
     * whichever field happened to be evaluated last.
     *
     * <p>A factory and never a constant, for the reason stated above: the slots
     * are mutable and one instance shared by the node makes one record's address
     * readable by another record's expression.
     */
    public static ResolutionContext resolvingNothing() {
        return of(EnumMappings.empty(), UserIdentityResolver.empty(),
                CrossFlowValueSource.noSubscriptions());
    }

    public UserIdentityResolver users() {
        return users;
    }

    public CrossFlowValueSource lookups() {
        return lookups;
    }

    /** Reports one resolution to whoever is listening — nobody, by default. */
    void resolved(Resolution resolution) {
        trace.record(resolution);
    }

    /**
     * Reports one value a resolve function is about to be asked about — before
     * the answer, so that a value nothing resolves is reported too (COV-5).
     */
    void encountered(Encounter encounter) {
        encountered.encountered(encounter);
    }

    /**
     * The address the resolve functions are evaluating under, or {@code null}
     * while nothing addressable is — a skip rule, or the join of a lookup.
     */
    String canonFieldInScope() {
        Evaluating current = evaluating;
        return current == null ? null : current.canonField();
    }

    /**
     * What was resolved since this was last asked, clearing it.
     *
     * <p>Called by {@link MappingComputer} after each field, which is what makes
     * a resolution belong to the field that caused it.
     */
    public List<Resolution> drainResolutions() {
        return trace.drain();
    }

    ResolveFunctions functions() {
        ResolveFunctions built = functions;
        if (built == null) {
            built = new ResolveFunctions(this);
            functions = built;
        }
        return built;
    }

    /**
     * The record as JSONata reads it, converted once however many of the
     * record's fields are mapped.
     *
     * <p>Keyed by node identity rather than by equality: the fields of one
     * record are evaluated against the very node the connector returned, so
     * identity hits every time it can, and a false miss only costs the
     * conversion this method exists to avoid. The converted form is shared
     * across the record's fields, which is sound because evaluation does not
     * mutate its input — JSONata's own transform operator clones before
     * changing anything.
     */
    Object prepared(JsonNode record) {
        Prepared last = prepared;
        if (last != null && last.node() == record) {
            return last.value();
        }
        Object converted = MAPPER.convertValue(record, Object.class);
        prepared = new Prepared(record, converted);
        return converted;
    }

    /**
     * The record a write expression sees as {@code $record}, converted once per
     * record however many of its fields are written.
     */
    Object preparedBinding(JsonNode record) {
        Prepared last = preparedBinding;
        if (last != null && last.node() == record) {
            return last.value();
        }
        Object converted = MAPPER.convertValue(record, Object.class);
        preparedBinding = new Prepared(record, converted);
        return converted;
    }

    /**
     * Says which canonical field the expressions evaluated next belong to, and
     * whether they travel towards the canon or away from it.
     *
     * <p>Called by {@link FieldEvaluation} and by {@link SideMapping} before
     * each entry's condition, which is the whole of "the engine derives the
     * direction and the side from the section the expression sits in".
     */
    void evaluating(String canonField, boolean reversed) {
        this.evaluating = new Evaluating(canonField, reversed);
    }

    /** Says that what follows belongs to no canonical field — a skip rule (D106). */
    void evaluatingNothingAddressable() {
        this.evaluating = null;
    }

    /**
     * Which way round the expressions evaluated next travel: away from the
     * canon on a write channel, towards it on a read one.
     *
     * <p>{@code $resolveUser()} reads it here rather than taking it as a third
     * argument, for the reason {@code $mapEnum()} does: the section an
     * expression sits in is what says the direction, and an author restating it
     * can restate it wrongly — a write expression that omits the flag asks the
     * registry to match an internal identity as if it were a native one, and
     * every outgoing user field reports an unmapped user the moment the registry
     * stops being empty.
     *
     * <p>Towards the canon while nothing addressable is being evaluated. A skip
     * rule is the case, and it is not a fallback: a rule decides about the
     * record as the external system holds it (D106), which is the direction a
     * read travels.
     */
    boolean resolvingBackwards() {
        Evaluating current = evaluating;
        return current != null && current.reversed();
    }

    /**
     * Resolves {@code value} through the correspondences of the canonical field
     * currently being evaluated — {@code $mapEnum()}'s whole body.
     *
     * @throws MappingExpressionException if no canonical field is in scope. A
     * fault of the document, refused at save time (MAP-3.8); raised rather than
     * guessed, because guessing would mean resolving one field's value through
     * another field's correspondences and reporting nothing.
     */
    String mapEnum(String value) {
        Evaluating current = evaluating;
        if (current == null) {
            throw MappingExpressionException.enumOutsideAField();
        }
        // Reported on the way in, so that a value the correspondences do not
        // carry is reported as well as one they do: what is accumulated is the
        // question, and the verdict is somebody else's, later (COV-5).
        encountered.encountered(new Encounter.EnumValue(current.canonField(), value, current.reversed()));
        String resolved = enums.translate(current.canonField(), value, current.reversed());
        // Recorded here rather than in the function, because here is where the
        // address is: the call carries only the value, and what it resolved
        // through is the canonical field this evaluation belongs to (MAP-3).
        trace.record(new Resolution.EnumRow(current.canonField(), value, resolved, current.reversed()));
        return resolved;
    }

    private record Prepared(JsonNode node, Object value) {
    }

    private record Evaluating(String canonField, boolean reversed) {
    }
}
