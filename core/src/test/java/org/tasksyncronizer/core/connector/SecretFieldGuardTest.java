package org.tasksyncronizer.core.connector;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Task 7.2 (D91). A secret that reaches a canonical field is not contained
 * there: snapshots, {@code operation_log} and {@code sync_incident} all hold
 * canonical values, and N8 gives operators SQL access to them with no
 * access-control layer of its own. So the check belongs at the point a field
 * name first enters the platform, not at the point someone reads the table.
 */
class SecretFieldGuardTest {

    @Test
    void aPlainBusinessFieldIsNotSuspect() {
        assertThat(SecretFieldGuard.suspectFieldNames(List.of("summary", "status", "assignee", "due_date")))
                .isEmpty();
    }

    @Test
    void obviousCredentialMarkersAreFlagged() {
        assertThat(SecretFieldGuard.suspectFieldNames(List.of(
                "api_token", "clientSecret", "password", "authorization", "private_key", "sessionCookie")))
                .containsExactlyInAnyOrder(
                        "api_token", "clientSecret", "password", "authorization", "private_key", "sessionCookie");
    }

    @Test
    void matchingIgnoresCaseAndSeparators() {
        assertThat(SecretFieldGuard.suspectFieldNames(List.of("API-TOKEN", "Client_Secret", "x.auth.token")))
                .hasSize(3);
    }

    /**
     * The check is on the field's <em>name</em>, so a business field whose name
     * merely contains a marker word would be blocked forever without a way out.
     * Allow-listing is that way out, and it is explicit — a name a human wrote
     * down, not a heuristic exception.
     */
    @Test
    void anExplicitlyAllowListedFieldIsNotFlagged() {
        assertThat(SecretFieldGuard.suspectFieldNames(List.of("secret_santa_recipient"), Set.of("secret_santa_recipient")))
                .isEmpty();
    }

    @Test
    void allowListingOneFieldDoesNotAllowTheRest() {
        assertThat(SecretFieldGuard.suspectFieldNames(List.of("secret_santa_recipient", "api_token"),
                Set.of("secret_santa_recipient")))
                .containsExactly("api_token");
    }

    /**
     * A compound marker is two adjacent words, so the scan has to run over the
     * words as written, repeats and all. Deduplicating them first is the
     * natural tidying and it quietly removes the very occurrence that forms the
     * pair: in {@code api_url_api_key} it is the <em>second</em> "api" that sits
     * next to "key", and "key" alone is deliberately not a marker — so the field
     * holding an API key would pass the one check D90/D91 exist for.
     */
    @Test
    void aRepeatedWordStillFormsACompoundMarkerWithWhatFollowsIt() {
        assertThat(SecretFieldGuard.suspectFieldNames(List.of(
                "api_url_api_key", "apiUrlApiKey", "private_repo_private_key")))
                .containsExactly("api_url_api_key", "apiUrlApiKey", "private_repo_private_key");
    }

    /** The other half of that: a repeat must not manufacture a pair either. */
    @Test
    void aRepeatedWordDoesNotInventAMarkerWhereTheWordsAreNotAdjacent() {
        assertThat(SecretFieldGuard.suspectFieldNames(List.of("api_url_key_map", "key_api_reference")))
                .as("'key' next to nothing relevant is still an ordinary business word")
                .isEmpty();
    }

    @Test
    void aWordThatMerelyContainsAMarkerAsASubstringIsNotFlagged() {
        assertThat(SecretFieldGuard.suspectFieldNames(List.of("keyword", "passwordless_login_enabled")))
                .as("'keyword' is not a key, and a boolean flag is not a password")
                .isEmpty();
    }

    @Test
    void checkThrowsSoAConfigurationPathCanFailFast() {
        assertThatThrownBy(() -> SecretFieldGuard.requireNoCredentialFields(
                "discovered schema of 'issue'", List.of("summary", "api_token")))
                .isInstanceOf(CredentialFieldException.class)
                .hasMessageContaining("api_token")
                .hasMessageContaining("discovered schema of 'issue'")
                .hasMessageContaining("D91");
    }

    @Test
    void checkPassesQuietlyWhenNothingIsSuspect() {
        SecretFieldGuard.requireNoCredentialFields("mapping for flow 'tasks_sync'", List.of("summary", "status"));
    }

    /**
     * The exception must not carry the value that tripped it — reporting a
     * leaked secret into a log is the leak the guard exists to prevent.
     */
    @Test
    void theFailureNamesTheFieldButNeverAValue() {
        assertThatThrownBy(() -> SecretFieldGuard.requireNoCredentialFields("schema", List.of("api_token")))
                .isInstanceOf(CredentialFieldException.class)
                .extracting(Throwable::getMessage)
                .satisfies(message -> assertThat((String) message).doesNotContain("value"));
    }
}
