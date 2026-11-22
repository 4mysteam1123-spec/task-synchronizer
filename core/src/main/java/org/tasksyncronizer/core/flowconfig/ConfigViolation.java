package org.tasksyncronizer.core.flowconfig;

import java.util.Objects;

/**
 * One reason a configuration document is not acceptable (D11).
 *
 * <p>Carries the source it came from because the document has no single
 * readable schema file: the envelope is validated here and every section
 * against the schema its owning capability registered, so an error that only
 * said "invalid" would leave the author guessing which capability's rule was
 * broken.
 *
 * @param source  {@link #ENVELOPE}, or the key of the section whose registered
 *                schema rejected the document
 * @param path    JSON pointer into the document, as far as it could be located
 * @param message operator-facing explanation
 */
public record ConfigViolation(String source, String path, String message) {

    /** Source of a violation raised by the envelope itself, not by a section. */
    public static final String ENVELOPE = "envelope";

    public ConfigViolation {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(message, "message");
    }

    public static ConfigViolation envelope(String path, String message) {
        return new ConfigViolation(ENVELOPE, path, message);
    }

    public static ConfigViolation section(String sectionKey, String path, String message) {
        return new ConfigViolation(sectionKey, path, message);
    }

    @Override
    public String toString() {
        return "[" + source + "] " + path + ": " + message;
    }
}
