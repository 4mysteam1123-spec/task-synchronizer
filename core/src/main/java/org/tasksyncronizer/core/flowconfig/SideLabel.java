package org.tasksyncronizer.core.flowconfig;

/**
 * The two sides of a flow, labelled as {@code entity_pair} already labels them
 * (D79: {@code external_id_a} / {@code external_id_b}).
 *
 * <p>Positional labels rather than roles ({@code own} / {@code external}) on
 * purpose: a second, differently-named axis in the configuration would need a
 * mapping to the pair table's axis that nothing carries, so every join between
 * a pair row and its configuration would have to know which of {@code a}/{@code
 * b} is own for that flow anyway. One axis, with the role stated as a property
 * of it ({@link FlowConfigEnvelope#ownSide()}), keeps the two agreeing by
 * construction.
 */
public enum SideLabel {

    A,
    B;

    /** The other side of the same flow — a flow has exactly two (D6, F13). */
    public SideLabel other() {
        return this == A ? B : A;
    }
}
