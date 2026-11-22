package org.tasksyncronizer.core.usermapping;

import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.mapping.UserIdentityResolver;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 2.7 / UM-1, UM-8.1, UM-9. What resolution answers over a populated
 * registry, and — as much of the point — what it refuses to answer.
 */
class RegistryResolveTest {

    private static final UUID IVANOV = UUID.randomUUID();
    private static final UUID PETROV = UUID.randomUUID();

    private final UserRegistrySnapshot sfera = UserRegistrySnapshot.of(List.of(
            UserMappingRow.of(IVANOV, "sferaTasks", UserMatchType.EMAIL,
                    "Ivan.Ivanov@Example.com", UserMappingSource.AUTO),
            UserMappingRow.of(IVANOV, "sferaTasks", UserMatchType.LOGIN,
                    "iivanov", UserMappingSource.AUTO),
            UserMappingRow.of(PETROV, "sferaTasks", UserMatchType.EMAIL,
                    "petrov@example.com", UserMappingSource.AUTO)));

    private final UserIdentityResolver resolver = sfera.resolver();

    @Test
    void spellingsOfOneEmailThatDifferOnlyInCaseAndSpacingAreOnePerson() {
        assertThat(resolver.resolve("ivan.ivanov@example.com", "email"))
                .contains(IVANOV.toString());
        assertThat(resolver.resolve("  IVAN.IVANOV@EXAMPLE.COM  ", "email"))
                .contains(IVANOV.toString());
    }

    @Test
    void aSystemWithoutEmailIdentifiersMatchesOnLoginTheSameWay() {
        assertThat(resolver.resolve(" IIVANOV ", "login")).contains(IVANOV.toString());
    }

    @Test
    void anEmptyIdentifierMatchesNobody() {
        assertThat(resolver.resolve("", "email")).isEmpty();
        assertThat(resolver.resolve("   ", "email")).isEmpty();
        assertThat(resolver.resolve(null, "email")).isEmpty();
    }

    @Test
    void aValueThatLooksLikeAPersonsNameIsNotAMatch() {
        assertThat(resolver.resolve("Ivan Ivanov", "email")).isEmpty();
        assertThat(resolver.resolve("ivan.ivanov", "email"))
                .as("a near miss on a real identifier is a miss (UM-9.1)")
                .isEmpty();
    }

    @Test
    void aKindNobodyDeclaresResolvesToNothingRatherThanRaising() {
        assertThat(resolver.resolve("ivan.ivanov@example.com", "emial")).isEmpty();
    }

    @Test
    void theWriteChannelGetsTheIdentifierBackAsTheSystemSpellsIt() {
        assertThat(resolver.toNative(IVANOV.toString(), "email"))
                .contains("Ivan.Ivanov@Example.com");
        assertThat(resolver.toNative(IVANOV.toString(), "login")).contains("iivanov");
    }

    @Test
    void anIdentityThisSystemDoesNotKnowHasNoIdentifierHere() {
        assertThat(resolver.toNative(UUID.randomUUID().toString(), "email")).isEmpty();
    }

    @Test
    void anIdentityThatIsNotAPlatformKeyIsSimplyUnknown() {
        assertThat(resolver.toNative("ivan.ivanov@example.com", "email"))
                .as("a canonical value that is not an identity key is not guessed at")
                .isEmpty();
        assertThat(resolver.toNative(null, "email")).isEmpty();
    }

    @Test
    void anEmptyRegistryIsTheBehaviourOfADeploymentThatImportedNothing() {
        UserIdentityResolver none = UserRegistrySnapshot.of(List.of()).resolver();

        assertThat(none.resolve("ivan.ivanov@example.com", "email")).isEmpty();
        assertThat(none.toNative(IVANOV.toString(), "email")).isEmpty();
    }
}
