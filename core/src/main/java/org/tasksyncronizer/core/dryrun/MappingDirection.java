package org.tasksyncronizer.core.dryrun;

import org.tasksyncronizer.core.mapping.MappingSections;

/**
 * Which of a side's two directional sections a field's entry stands in
 * (MAP-18).
 *
 * <p>Not {@link org.tasksyncronizer.core.flowconfig.Direction}, which says
 * where a <em>record</em> travels. A record travelling towards the external
 * system is read through the own side's {@code read} section and written
 * through the external side's {@code write} one, so one direction of travel
 * names both sections, and one enum for the two would make "which section" and
 * "which way" the same word.
 */
public enum MappingDirection {

    READ(MappingSections.READ_SECTION),
    WRITE(MappingSections.WRITE_SECTION);

    private final String section;

    MappingDirection(String section) {
        this.section = section;
    }

    /** The key this direction's entries stand under in a side's mapping. */
    public String section() {
        return section;
    }
}
