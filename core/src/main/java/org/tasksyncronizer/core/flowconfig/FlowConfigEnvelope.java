package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * A flow's configuration document, read through the structure the core itself
 * interprets: the two sides (D79) and the selections beneath them (D78).
 *
 * <p><b>A selection is the flow's own label.</b> A key under {@code selections}
 * belongs to this flow: it stays the addressable level everything keyed by
 * {@code (flow_id, selection, ...)} is configured at, but the core never sends
 * it to an external system and never requires it to resolve against one. Which
 * records a selection covers is declared per side by {@code flow-selection},
 * and one selection may span several of a system's own types — which is why a
 * field mapping under a selection describes how a <em>field</em> resolves to
 * canon and back, never how an external <em>type</em> does.
 *
 * <p>Everything else in the document belongs to the capability that registered
 * it as a section; this class hands such a subtree over
 * ({@link #section(String)}, {@link #section(String, String)}) without reading
 * inside it.
 *
 * <p>Obtained only from a document validation has already cleared — {@link #of}
 * throws otherwise, because a caller reasoning about "the own side" of a
 * document that declares two of them has no correct answer to be given.
 */
public final class FlowConfigEnvelope {

    static final String SIDES = "sides";

    /**
     * Public for the same reason {@link #connectorOf(JsonNode, SideLabel)} is:
     * a capability that reads its own section out of a <em>stored</em> document
     * — rather than being handed the subtree by the save path — has to walk to
     * it, and a second spelling of this key would be a second thing to keep in
     * step with the envelope.
     */
    public static final String SELECTIONS = "selections";
    static final String CONNECTOR = "connector";
    static final String OWN = "own";
    static final String POLLED = "polled";

    private final JsonNode document;
    private final SideLabel ownSide;

    private FlowConfigEnvelope(JsonNode document, SideLabel ownSide) {
        this.document = document;
        this.ownSide = ownSide;
    }

    /**
     * @throws IllegalArgumentException if {@code document} does not satisfy the
     * envelope — reaching here with an unvalidated document is a programming
     * error, not an operator error
     */
    public static FlowConfigEnvelope of(JsonNode document) {
        Objects.requireNonNull(document, "document");
        var violations = EnvelopeValidator.validate(document);
        if (!violations.isEmpty()) {
            throw new IllegalArgumentException(
                    "Document does not satisfy the flow-config envelope: " + violations);
        }
        return new FlowConfigEnvelope(document, ownSideOf(document));
    }

    /** The whole document, sections included. */
    public JsonNode document() {
        return document;
    }

    /** The side serving the organization's own system (F13). */
    public SideLabel ownSide() {
        return ownSide;
    }

    /** The side serving the external business system. */
    public SideLabel externalSide() {
        return ownSide.other();
    }

    /**
     * Resolves a configured direction (D106) to the side it acts on. The single
     * entry point for that resolution: no other code derives a direction from a
     * side label, so a flow whose own system is side {@code B} behaves the same
     * as one whose own system is side {@code A}.
     */
    public SideLabel sideFor(Direction direction) {
        Objects.requireNonNull(direction, "direction");
        return direction == Direction.TO_OWN ? ownSide() : externalSide();
    }

    /**
     * The other half of the same resolution: which direction a change read from
     * {@code source} would travel in (D106).
     *
     * <p>Here rather than at the two call sites that need it — the skip decision
     * a backfill takes on a record it just read, and the one the D69 sweep
     * retakes on a suppressed pair's record. Written out, both are
     * {@code ownSide() == source.other() ? TO_OWN : TO_EXTERNAL}: an expression
     * that reads as a tautology, is wrong in a way nothing fails on, and would
     * have to be corrected in two places. A rule evaluated in the wrong
     * direction lets a suppressed record through or suppresses one that should
     * travel, and no test of either site would notice.
     *
     * @param source the side the record was read from
     */
    public Direction directionFrom(SideLabel source) {
        Objects.requireNonNull(source, "source");
        return source == externalSide() ? Direction.TO_OWN : Direction.TO_EXTERNAL;
    }

    /**
     * Whether {@code side} is polled for changes (FC-10, D139) — {@code true}
     * unless the document says otherwise.
     *
     * <p><b>The one reader of the key, and deliberately not the answer anybody
     * downstream wants.</b> What a pass needs to know is whether a direction is
     * open — this side polled <em>and</em> the opposite one writing — and that
     * is {@code SelectionMapping.carriesFrom}, the single predicate every
     * reader goes through. This is only its first half. A caller that combines
     * it with a "does the other side write" of its own has assembled the rule
     * at a call site, which is the form nine readers take when the ninth
     * forgets one half; {@code PollingFlagIsReadByTheEnvelopeOnlyTest} holds
     * the key itself to this file.
     *
     * <p>{@code false} closes the direction out of the side, not the side: it
     * is still written to, read back after a write (APL-6), read as the
     * counterpart in a comparison, enumerated by the reconciliation pass
     * (DEL-12.5) and access-checked at activation (CONN-22, D124).
     */
    public boolean polled(SideLabel side) {
        return polled(document, side);
    }

    /**
     * The same reading on a document that has only been checked structurally,
     * for the reason {@link #connectorOf(JsonNode, SideLabel)} has one: a
     * registered section's own rule — the mapping section's MAP-21 and MAP-22
     * — is handed the whole document so it can read the envelope rather than
     * derive a second answer, and must not need that document to have passed
     * the envelope's own rules first.
     *
     * <p>Anything but a boolean {@code false} reads as polled. The schema
     * refuses such a value by name (FC-10.2); a rule that ran beside that
     * refusal and read {@code "false"} as unpolled would add a second verdict
     * on a document the first has already rejected.
     */
    public static boolean polled(JsonNode document, SideLabel side) {
        JsonNode flag = document.path(SIDES).path(side.name()).path(POLLED);
        return !flag.isBoolean() || flag.booleanValue();
    }

    /**
     * Whether {@code side} is declared the own system, on a document that has
     * only been checked structurally — for the same reader {@link
     * #polled(JsonNode, SideLabel)} serves. MAP-21 and MAP-22 advise a polled
     * side with nothing to read or nowhere to carry to, and the advice differs
     * by exactly this: only the own side may stop being polled (FC-11), so
     * telling the external side to is advice the envelope then refuses.
     *
     * <p>Advice and not a verdict: on a document whose {@code own} designation
     * is itself faulty this answers about the side as written, and the
     * envelope's own rule reports the fault.
     */
    public static boolean declaredOwn(JsonNode document, SideLabel side) {
        return document.path(SIDES).path(side.name()).path(OWN).asBoolean(false);
    }

    /** The connector serving {@code side} — a name; never a credential (N10, D90). */
    public String connectorOf(SideLabel side) {
        return connectorOf(document, side);
    }

    public Set<String> selections() {
        return selectionsOf(document);
    }

    /**
     * The same readings on a document that has only been checked structurally.
     * Used by the mapped-field half of validation, which needs to know which
     * connector serves which side and which selections exist — but not which
     * side is the own system, so it can still run on a document whose only
     * remaining fault is that designation.
     *
     * <p>Public because a registered section's own rule needs it too: which
     * connectors a flow's sides name decides which pair dictionary an
     * {@code enum} field addresses (MAP-3.9), and a {@link SectionCheck} is
     * handed the document precisely so it can read this rather than derive a
     * second answer of its own.
     */
    public static String connectorOf(JsonNode document, SideLabel side) {
        return document.get(SIDES).get(side.name()).get(CONNECTOR).asText();
    }

    static Set<String> selectionsOf(JsonNode document) {
        Set<String> names = new LinkedHashSet<>();
        document.get(SELECTIONS).fieldNames().forEachRemaining(names::add);
        return names;
    }

    /**
     * The selection's subtree — its sections, keyed by section owner.
     *
     * @throws IllegalArgumentException if the flow does not synchronize it
     */
    public JsonNode selection(String selection) {
        JsonNode node = document.get(SELECTIONS).get(selection);
        if (node == null) {
            throw new IllegalArgumentException("Flow does not synchronize selection '" + selection + "'");
        }
        return node;
    }

    /** A flow-level section's subtree, or {@code null} if this flow does not configure it. */
    public JsonNode section(String sectionKey) {
        return document.get(sectionKey);
    }

    /** A selection-level section's subtree, or {@code null} if this selection does not configure it. */
    public JsonNode section(String selection, String sectionKey) {
        return selection(selection).get(sectionKey);
    }

    private static SideLabel ownSideOf(JsonNode document) {
        JsonNode sides = document.get(SIDES);
        for (SideLabel label : SideLabel.values()) {
            JsonNode own = sides.get(label.name()).get(OWN);
            if (own != null && own.asBoolean()) {
                return label;
            }
        }
        throw new IllegalStateException("Validated document has no own system");
    }
}
