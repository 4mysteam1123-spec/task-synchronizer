package org.tasksyncronizer.core.enumdictionary;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * An edit of the dictionary that the platform will not make, and why (ENM-7,
 * ENM-8, MAP-3.9).
 *
 * <p>One exception with a stated {@link Reason} rather than three classes: the
 * three refusals differ in what the operator has to go and do, and that
 * difference is what a surface in front of this service will branch on — not
 * the Java type.
 */
public final class EnumDictionaryEditRefusedException extends RuntimeException {

    /** What has to change before the edit is allowed. */
    public enum Reason {

        /**
         * A flow over this pair of systems is running (ENM-8.1). Changing a
         * canonical value rewrites it for every pair that ever resolved through
         * the row, and removing one sends every record holding that native
         * value to its unmapped policy — both of them across the whole volume,
         * and both invisible until applying changes ships.
         */
        FLOWS_ARE_ACTIVE,

        /**
         * A stored document declares these correspondences inline (MAP-3.9).
         * The mirror of the save path's rule, and needed for the same reason
         * from this side: without it the collision first arises after a
         * document is saved, and nothing reports it.
         */
        DECLARED_INLINE,

        /**
         * A stored document declares this canonical field and takes its values
         * from here (ENM-8.2). Clearing the code would leave that field with
         * nothing to resolve through on any record.
         */
        A_DOCUMENT_RELIES_ON_IT
    }

    private final transient Reason reason;

    private EnumDictionaryEditRefusedException(Reason reason, String message) {
        super(message);
        this.reason = Objects.requireNonNull(reason, "reason");
    }

    public Reason reason() {
        return reason;
    }

    static EnumDictionaryEditRefusedException flowsAreActive(
            ConnectorPair pair, String what, List<UUID> flows) {
        return new EnumDictionaryEditRefusedException(Reason.FLOWS_ARE_ACTIVE,
                what + " in the dictionary of " + pair + " while " + flows.size()
                        + " flow(s) over that pair are active: "
                        + flows.stream().map(UUID::toString).collect(Collectors.joining(", "))
                        + ". Adding a value needs no stop; changing or removing one reaches every"
                        + " record that already resolved through it, so stop those flows first"
                        + " (ENM-8.1).");
    }

    static EnumDictionaryEditRefusedException declaredInline(
            ConnectorPair pair, String canonField, List<UUID> flows) {
        return new EnumDictionaryEditRefusedException(Reason.DECLARED_INLINE,
                "canonical field '" + canonField + "' is declared inline by the document of flow "
                        + flows.getFirst() + ", so its correspondences already live there."
                        + " They are declared in one place or the other, never both (MAP-3.9):"
                        + " remove the inline section from that document, or record this value"
                        + " there instead of in " + pair + "'s dictionary.");
    }

    static EnumDictionaryEditRefusedException documentReliesOnIt(
            String canonField, List<UUID> flows) {
        return new EnumDictionaryEditRefusedException(Reason.A_DOCUMENT_RELIES_ON_IT,
                "canonical field '" + canonField + "' is declared as kind: enum by the document of"
                        + " flow " + flows.getFirst() + ", which takes its correspondences from"
                        + " here. Clearing them would send every record carrying that field to its"
                        + " onUnmapped policy (ENM-8.2).");
    }
}
