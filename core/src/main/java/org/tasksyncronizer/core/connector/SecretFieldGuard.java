package org.tasksyncronizer.core.connector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Refuses field names that look like credentials before they can be mapped into
 * a canonical field (D91).
 *
 * <p>Placed at the entry point rather than at the readers, because a secret
 * that reaches the canon is not contained there: it lands in the persisted
 * snapshot, in {@code operation_log}, and in {@code sync_incident}, all of
 * which N8 exposes to operators as plain SQL with no access-control layer of
 * its own. There is no later checkpoint that would catch it.
 *
 * <p><b>This is a heuristic, and its limits are the point.</b> It reads names,
 * never values, so it cannot catch a token mapped into a field called
 * {@code notes} — nothing automated can. What it does catch is the accident
 * D91 actually describes: an external system exposing {@code authToken} or
 * {@code X-Api-Key} as just another field, and a mapping picking it up along
 * with everything else. Treat a clean result as "no obvious mistake", not as
 * "no secrets".
 *
 * <p>Matching is on whole words, so {@code keyword} is not a key and
 * {@code passwordless_login_enabled} is not a password. A genuine business
 * field that still trips it is allow-listed by name — deliberately by hand, so
 * the exception is a decision someone made rather than a pattern that quietly
 * widened.
 */
public final class SecretFieldGuard {

    /**
     * Word-level markers. Kept narrow on purpose: a list broad enough to catch
     * everything would be allow-listed around until it caught nothing.
     */
    private static final Set<String> CREDENTIAL_MARKERS = Set.of(
            "token", "secret", "password", "passwd", "pwd", "credential", "credentials",
            "authorization", "auth", "apikey", "privatekey", "accesskey", "secretkey",
            "cookie", "session", "bearer", "signature", "certificate");

    /** Markers only meaningful as a two-word pair, so "key" alone is not flagged. */
    private static final Set<String> COMPOUND_MARKERS = Set.of(
            "apikey", "privatekey", "accesskey", "secretkey", "sessioncookie", "authtoken", "clientsecret");

    private SecretFieldGuard() {
    }

    /** {@link #suspectFieldNames(Collection, Set)} with nothing allow-listed. */
    public static List<String> suspectFieldNames(Collection<String> fieldNames) {
        return suspectFieldNames(fieldNames, Set.of());
    }

    /**
     * @param fieldNames the names to inspect — a discovered schema's fields, or
     *                   the native fields a mapping refers to
     * @param allowList  names explicitly cleared by a human, matched exactly
     * @return the suspect names, in the order given
     */
    public static List<String> suspectFieldNames(Collection<String> fieldNames, Set<String> allowList) {
        Objects.requireNonNull(fieldNames, "fieldNames");
        Objects.requireNonNull(allowList, "allowList");

        List<String> suspect = new ArrayList<>();
        for (String fieldName : fieldNames) {
            if (!allowList.contains(fieldName) && looksLikeCredential(fieldName)) {
                suspect.add(fieldName);
            }
        }
        return List.copyOf(suspect);
    }

    /**
     * @throws CredentialFieldException naming the offending fields, so a
     * configuration path fails at the moment the mapping is accepted rather
     * than on the first sync cycle
     */
    public static void requireNoCredentialFields(String context, Collection<String> fieldNames) {
        requireNoCredentialFields(context, fieldNames, Set.of());
    }

    public static void requireNoCredentialFields(
            String context, Collection<String> fieldNames, Set<String> allowList) {

        List<String> suspect = suspectFieldNames(fieldNames, allowList);
        if (!suspect.isEmpty()) {
            throw new CredentialFieldException(context, suspect);
        }
    }

    /**
     * Splits a field name into words on case boundaries and separators, then
     * looks for a marker among them. Whole words rather than substrings: a
     * substring match flags {@code keyword} and {@code passwordless_login} —
     * false positives that teach people to reach for the allow-list reflexively,
     * which is how a check like this stops meaning anything.
     */
    private static boolean looksLikeCredential(String fieldName) {
        String normalized = fieldName.toLowerCase(Locale.ROOT);
        if (COMPOUND_MARKERS.contains(normalized.replaceAll("[^a-z0-9]", ""))) {
            return true;
        }

        // Every word in the order it was written, repeats included. Deduplicating
        // first would be the natural tidying and it silently breaks the pair scan
        // below: in "api_url_api_key" the second "api" is the one adjacent to
        // "key", so dropping it as a repeat leaves "api url key" and the compound
        // marker never forms — a field holding an API key sails through the one
        // check D90/D91 exist for.
        List<String> words = new ArrayList<>(Arrays.asList(
                fieldName.replaceAll("([a-z0-9])([A-Z])", "$1 $2")
                        .toLowerCase(Locale.ROOT)
                        .split("[^a-z0-9]+")));
        words.removeIf(String::isEmpty);

        // Adjacent pairs too, so "api key" and "private key" are caught while
        // "key" on its own stays innocent.
        for (int i = 0; i < words.size() - 1; i++) {
            if (COMPOUND_MARKERS.contains(words.get(i) + words.get(i + 1))) {
                return true;
            }
        }
        return words.stream().anyMatch(CREDENTIAL_MARKERS::contains);
    }
}
