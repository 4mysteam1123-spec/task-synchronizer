package org.tasksyncronizer.api;

/**
 * A request named the start of a period as something that is not an ISO-8601
 * instant.
 *
 * <p>The caller's mistake rather than a defect of the service, kept apart for the
 * same reason as {@link UnknownPairStateException}: a bare
 * {@code DateTimeParseException} would travel as a 500 and send an operator to
 * the service log for something they typed.
 */
public class MalformedPeriodException extends RuntimeException {

    public MalformedPeriodException(String since) {
        super("'" + since + "' is not an ISO-8601 instant, such as 2026-09-23T12:00:00Z;"
                + " the period runs from it to now");
    }
}
