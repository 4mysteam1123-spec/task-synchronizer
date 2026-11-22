package org.tasksyncronizer.core.flowconfig;

/**
 * The level of the envelope a section attaches to.
 *
 * <p>Two levels rather than one because the platform already keys work both
 * ways: a flow chooses one master (F14) and one poll schedule, while watermark
 * and load_progress are per {@code (flow_id, selection, scope)} (D78). A
 * section that could sit at either level would leave "which selection does
 * this apply to" unanswered for exactly the settings D78 keys per selection.
 */
public enum SectionLevel {

    /** Configured once for the whole flow, next to {@code sides}. */
    FLOW,

    /** Configured per selection, inside that selection's subtree. */
    SELECTION
}
