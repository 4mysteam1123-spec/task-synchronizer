package org.tasksyncronizer.connectors.mstfs;

import java.util.Objects;
import java.util.function.UnaryOperator;

/**
 * Where this connector gets the two things it needs to reach TFS, and the one
 * place either of them exists (N10, D90, D91, D-T4).
 *
 * <p>Read from the deployment's environment inside the connector module. The
 * core has nowhere to put a credential — the flow document's side declaration
 * is closed to {@code connector} and {@code own}, and nothing on the D8 surface
 * takes one — so a token reaching this class from anywhere else would mean the
 * boundary had been crossed somewhere upstream.
 *
 * <p><b>The collection URL is per deployment, not per flow.</b> One connector
 * bean serves every flow bound to that collection; a deployment needing two
 * collections wires two beans under two names, which is a wiring question this
 * change does not answer.
 *
 * <p>{@link #toString()} is overridden rather than inherited from the record: a
 * settings object is exactly the thing that gets logged at startup, and the
 * generated rendering would put the personal access token in that log.
 */
public record MsTfsSettings(String collectionUrl, String personalAccessToken) {

    /**
     * The deployment environment variable naming the TFS collection — the whole
     * URL up to and including the collection, e.g.
     * {@code https://tfs.example.org/DefaultCollection}.
     */
    public static final String COLLECTION_URL_VARIABLE = "MS_TFS_COLLECTION_URL";

    /** The deployment environment variable carrying the personal access token. */
    public static final String PAT_VARIABLE = "MS_TFS_PAT";

    public MsTfsSettings {
        Objects.requireNonNull(collectionUrl, "collectionUrl");
        Objects.requireNonNull(personalAccessToken, "personalAccessToken");
    }

    /** The deployment's own environment. */
    public static MsTfsSettings fromEnvironment() {
        return from(System::getenv);
    }

    /**
     * @param environment the variable lookup, so a test can supply one without
     *                    mutating the process environment
     * @throws IllegalStateException naming the missing variable and never its
     *                               value. Failing at construction rather than
     *                               on the first request is the difference
     *                               between a deployment that will not start
     *                               and one that fails every batch of every
     *                               flow, tick after tick, in a log nobody
     *                               reads as a configuration mistake
     */
    public static MsTfsSettings from(UnaryOperator<String> environment) {
        Objects.requireNonNull(environment, "environment");
        return new MsTfsSettings(
                withoutTrailingSlash(required(environment, COLLECTION_URL_VARIABLE)),
                required(environment, PAT_VARIABLE));
    }

    private static String required(UnaryOperator<String> environment, String variable) {
        String value = environment.apply(variable);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(
                    "The ms-tfs connector needs " + variable + " in its environment (N10, D90)");
        }
        return value.trim();
    }

    /**
     * Paths are appended verbatim, so a collection URL an operator wrote with a
     * trailing slash would otherwise produce {@code //_apis/wit/...} — which
     * some gateways route and some reject, making the failure depend on the
     * deployment rather than on the setting.
     */
    private static String withoutTrailingSlash(String collectionUrl) {
        return collectionUrl.endsWith("/")
                ? collectionUrl.substring(0, collectionUrl.length() - 1)
                : collectionUrl;
    }

    @Override
    public String toString() {
        return "MsTfsSettings[collectionUrl=" + collectionUrl + ", personalAccessToken=<redacted>]";
    }
}
