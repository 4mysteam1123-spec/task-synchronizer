package org.tasksyncronizer.core.mapping;

/**
 * The property names of the {@code mappings} section, spelled once.
 *
 * <p>Named constants rather than string literals scattered across the schema's
 * readers: the schema resource and the code that walks a document have to agree
 * exactly, and a typo in one of them is a rule that silently never fires.
 */
final class MappingKeys {

    /**
     * The inline enum correspondences of one side, keyed by canonical field
     * code (MAP-3). No longer keyed by a table name: the field code is the one
     * name both sides already have to agree on (MAP-20), so it is the address,
     * and {@code enumTable} is refused by name.
     */
    static final String ENUM_MAP = "enumMap";

    /** The canonical fields one side declares, keyed by canonical field name (MAP-18). */
    static final String CANON_FIELDS = "canonFields";

    /** The two directional sections, each keyed by canonical field name (MAP-18). */
    static final String READ = "read";
    static final String WRITE = "write";

    static final String KIND = "kind";

    /** The one native field a write entry addresses, or a read entry's single source. */
    static final String NATIVE_FIELD = "nativeField";

    /** A read entry's several sources — a composite key, a glued display name (MAP-8). */
    static final String NATIVE_FIELDS = "nativeFields";

    /** Whether a directional entry applies to the record at hand (MAP-19). */
    static final String WHEN = "when";

    /** A directional entry's transformation; absent means direct access to the named field. */
    static final String EXPRESSION = "expression";

    static final String ON_UNMAPPED = "onUnmapped";
    static final String CARDINALITY = "cardinality";
    static final String MERGE_STRATEGY = "mergeStrategy";
    static final String SOURCE_FLOW = "sourceFlow";
    static final String SOURCE_SELECTION = "sourceSelection";
    static final String SOURCE_PATH = "sourcePath";
    static final String JOIN_BY = "joinBy";
    static final String RECALC_INTERVAL = "recalcInterval";
    static final String ON_SOURCE_MISSING = "onSourceMissing";

    /** The one property of a {@code skipRules} rule that carries an expression (D106). */
    static final String CONDITION = "condition";

    /** Which direction a skip rule suppresses; absent means both (D106). */
    static final String APPLIES_TO = "appliesTo";

    private MappingKeys() {
    }
}
