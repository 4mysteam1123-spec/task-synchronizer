package org.tasksyncronizer.core.mapping;

/**
 * A mapping expression could not be compiled or evaluated.
 *
 * <p>Distinct from {@link UnresolvedValueException}: that one is a value the
 * platform has a declared policy for (an incident, a default, a deferral), this
 * one is a fault of the expression itself, which no policy covers and an
 * analyst has to correct.
 */
public final class MappingExpressionException extends RuntimeException {

    private MappingExpressionException(String message, Throwable cause) {
        super(message, cause);
    }

    /** The text is not a JSONata expression at all — reported against the text. */
    static MappingExpressionException notCompilable(String expression, Throwable cause) {
        return new MappingExpressionException(
                "mapping expression '" + expression + "': " + cause.getMessage(), cause);
    }

    /**
     * {@code $mapEnum()} was called where no canonical field is being
     * evaluated — inside a skip rule, which belongs to no field and to no
     * direction of one (D106).
     *
     * <p>A fault of the document, refused at save time (MAP-3.8) and raised
     * here for a document that predates that rule. Raised rather than resolved
     * against whichever field happened to be evaluated last: that would map one
     * field's value through another field's correspondences and report nothing.
     */
    static MappingExpressionException enumOutsideAField() {
        return new MappingExpressionException(
                "$mapEnum() resolves through the correspondences of the canonical field being"
                        + " evaluated, and nothing addressable is being evaluated here. Two"
                        + " expressions belong to no canonical field: a skip rule's condition, and"
                        + " a crossFlowLookup's joinBy, which produces a key rather than a value of"
                        + " the field declaring it. Neither has correspondences to resolve against"
                        + " (MAP-3), and both are refused when the document is saved.", null);
    }

    /**
     * The expression compiled but failed on this record's data. The message
     * carries the cause rather than the text: the expression is already known
     * to be well-formed, so what an operator needs is what went wrong now.
     */
    static MappingExpressionException evaluationFailed(Throwable cause) {
        return new MappingExpressionException("mapping expression failed: " + cause.getMessage(), cause);
    }
}
