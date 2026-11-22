package org.tasksyncronizer.core.usermapping;

import org.junit.jupiter.api.Test;

import java.util.Locale;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tasks 2.1, 2.2 / UM-1, UM-1.3. The one place an identifier is normalized,
 * used both when a row is written and when one is looked up — two spellings of
 * the rule would let a value be stored under one form and searched for under
 * another, which reads exactly like an unpopulated registry.
 */
class UserIdentifierNormalizationTest {

    @Test
    void caseAndSurroundingWhitespaceAreRemoved() {
        assertThat(UserIdentifiers.normalize("  John.Doe@Example.COM "))
                .contains("john.doe@example.com");
    }

    @Test
    void aValueAlreadyNormalizedIsUnchanged() {
        assertThat(UserIdentifiers.normalize("john.doe@example.com"))
                .contains("john.doe@example.com");
    }

    @Test
    void loginIsNormalizedTheSameWayAnEmailIs() {
        assertThat(UserIdentifiers.normalize(" IVANOV "))
                .isEqualTo(UserIdentifiers.normalize("ivanov"));
    }

    @Test
    void anIdentifierThatIsEmptyAfterNormalizationIsNotAnIdentifier() {
        assertThat(UserIdentifiers.normalize("")).isEmpty();
        assertThat(UserIdentifiers.normalize("   ")).isEmpty();
        assertThat(UserIdentifiers.normalize("\t\n")).isEmpty();
        assertThat(UserIdentifiers.normalize(null)).isEmpty();
    }

    /**
     * Turkish is the standard counter-example: the default locale's lower-case
     * of {@code I} is a dotless {@code ı} there, so a registry written on a
     * machine with that locale would not find what a machine with another
     * locale looked up.
     */
    @Test
    void normalizationDoesNotDependOnTheDefaultLocale() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr"));
            Optional<String> normalized = UserIdentifiers.normalize("IVANOV@EXAMPLE.COM");
            assertThat(normalized).contains("ivanov@example.com");
        } finally {
            Locale.setDefault(previous);
        }
    }
}
