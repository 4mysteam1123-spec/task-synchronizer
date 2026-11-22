package org.tasksyncronizer.connectors.sferatasks;

import java.util.Objects;
import java.util.function.UnaryOperator;

/**
 * Where this connector gets the two things it needs to reach sferaTasks, and
 * the one place either of them exists (N10, D90, D91).
 *
 * <p>Read from the deployment's environment inside the connector module. The
 * core has nowhere to put a credential — the flow document's side declaration
 * is closed to {@code connector} and {@code own}, and nothing on the D8 surface
 * takes one — so a token reaching this class from anywhere else would mean the
 * boundary had been crossed somewhere upstream.
 *
 * <p>{@link #toString()} is overridden rather than inherited from the record:
 * a settings object is exactly the thing that gets logged at startup, and the
 * generated rendering would put the bearer token in that log.
 */
public record SferaTasksSettings(String baseUrl, String token) {

    /** The deployment environment variable naming sferaTasks' REST root. */
    public static final String BASE_URL_VARIABLE = "SFERA_TASKS_BASE_URL";

    /** The deployment environment variable carrying the bearer token. */
    public static final String TOKEN_VARIABLE = "SFERA_TASKS_TOKEN";

    public SferaTasksSettings {
        Objects.requireNonNull(baseUrl, "baseUrl");
        Objects.requireNonNull(token, "token");
    }

    /** The deployment's own environment. */
    public static SferaTasksSettings fromEnvironment() {
        return from(System::getenv);
    }

    /**
     * @param environment the variable lookup, so a test can supply one without
     *                    mutating the process environment
     * @throws IllegalStateException naming the missing variable. Failing at
     *                               construction rather than on the first
     *                               request is the difference between a
     *                               deployment that will not start and one that
     *                               fails every batch of every flow, tick after
     *                               tick, in a log nobody reads as a
     *                               configuration mistake
     */
    public static SferaTasksSettings from(UnaryOperator<String> environment) {
        Objects.requireNonNull(environment, "environment");
        return new SferaTasksSettings(
                withoutTrailingSlash(required(environment, BASE_URL_VARIABLE)),
                required(environment, TOKEN_VARIABLE));
    }

    private static String required(UnaryOperator<String> environment, String variable) {
        String value = environment.apply(variable);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(
                    "The sferaTasks connector needs " + variable + " in its environment (N10, D90)");
        }
        return value.trim();
    }

    /**
     * Paths are appended verbatim, so a base URL an operator wrote with a
     * trailing slash would otherwise produce {@code //api/v1/tasks} — which
     * some gateways route and some reject, making the failure depend on the
     * deployment rather than on the setting.
     */
    private static String withoutTrailingSlash(String baseUrl) {
        return baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    @Override
    public String toString() {
        return "SferaTasksSettings[baseUrl=" + baseUrl + ", token=<redacted>]";
    }
}
