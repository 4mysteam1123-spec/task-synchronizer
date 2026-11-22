package org.tasksyncronizer.core.mapping;

/**
 * How a {@code cardinality: many} link field is merged when both sides changed
 * its set (D107, LINK-15, LINK-17).
 *
 * <p>Declared only on a multi-valued link (MAP-5): a single link is compared as
 * one value whatever it declares, and the save path refuses a strategy there
 * rather than accepting a promise nothing keeps.
 */
public enum MergeStrategy {

    /**
     * Each target is compared with the baseline on its own: what either side
     * removed is removed, what either side added is added, and no element can
     * conflict (LINK-15). The default.
     *
     * <p>Not a union of additions, which is what the retired {@code unionMerge}
     * promised: a union brings a removed target back exactly when the other
     * side also edited the set, while the same removal made alone travels
     * (LINK-22).
     */
    ELEMENTWISE("elementwise"),

    /** The whole set is one value of the three-way compare, master breaking ties (LINK-17). */
    STRICT("strict");

    private final String configured;

    MergeStrategy(String configured) {
        this.configured = configured;
    }

    /** The value a document spells, which is also what an undeclared strategy compares as (MAP-20.4). */
    public String configured() {
        return configured;
    }

    static MergeStrategy of(String configured) {
        return STRICT.configured.equals(configured) ? STRICT : ELEMENTWISE;
    }
}
