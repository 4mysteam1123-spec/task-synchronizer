package org.tasksyncronizer.core.usermapping;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.exception.IntegrityConstraintViolationException;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tasks 1.3, 1.4 / UM-7. The registry's two unique indexes are the shape of the
 * table, not a nicety: one keeps the forward resolve unambiguous (a system's
 * identifier belongs to one identity), the other keeps the reverse resolve
 * unambiguous (an identity has one identifier of a kind per system). Both are
 * asserted against a real Postgres, because a constraint that exists only in
 * the code that writes rows is not a constraint.
 */
class UserMappingRepositoryTest extends AbstractFlowConfigPostgresTest {

    private static final Instant NOW = Instant.parse("2026-08-27T10:00:00Z");

    private final UserMappingRepository repository = new UserMappingRepository();

    private DSLContext dsl;

    @BeforeEach
    void freshRegistry() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        dsl.execute("delete from user_mapping");
    }

    @Test
    void anIdentifierIsFoundByItsNormalizedFormAndAnswersWithTheIdentity() {
        UUID identity = UUID.randomUUID();
        repository.insert(dsl, row(identity, "sferaTasks", UserMatchType.EMAIL, "John.Doe@Example.com"), NOW);

        assertThat(repository.findIdentity(dsl, "sferaTasks", UserMatchType.EMAIL, "john.doe@example.com"))
                .contains(identity);
    }

    @Test
    void theReverseDirectionAnswersWithTheIdentifierAsTheSystemSpellsIt() {
        UUID identity = UUID.randomUUID();
        repository.insert(dsl, row(identity, "sferaTasks", UserMatchType.EMAIL, "John.Doe@Example.com"), NOW);

        assertThat(repository.findIdentifier(dsl, identity, "sferaTasks", UserMatchType.EMAIL))
                .as("the stored spelling, not the normalized one — a system may be case sensitive")
                .contains("John.Doe@Example.com");
    }

    @Test
    void oneSystemsIdentifierCannotBelongToTwoIdentities() {
        repository.insert(dsl, row(UUID.randomUUID(), "sferaTasks", UserMatchType.LOGIN, "ivanov"), NOW);

        assertThatThrownBy(() -> repository.insert(
                dsl, row(UUID.randomUUID(), "sferaTasks", UserMatchType.LOGIN, "IVANOV"), NOW))
                .isInstanceOf(IntegrityConstraintViolationException.class);
    }

    @Test
    void anIdentityCannotHaveTwoIdentifiersOfOneKindInOneSystem() {
        UUID identity = UUID.randomUUID();
        repository.insert(dsl, row(identity, "sferaTasks", UserMatchType.LOGIN, "ivanov"), NOW);

        assertThatThrownBy(() -> repository.insert(
                dsl, row(identity, "sferaTasks", UserMatchType.LOGIN, "ivanov.new"), NOW))
                .isInstanceOf(IntegrityConstraintViolationException.class);
    }

    @Test
    void theSameIdentityCarriesOneIdentifierPerKindAndPerSystem() {
        UUID identity = UUID.randomUUID();
        repository.insert(dsl, row(identity, "sferaTasks", UserMatchType.LOGIN, "ivanov"), NOW);
        repository.insert(dsl, row(identity, "sferaTasks", UserMatchType.EMAIL, "ivanov@example.com"), NOW);
        repository.insert(dsl, row(identity, "msTfs", UserMatchType.LOGIN, "CORP\\ivanov"), NOW);

        assertThat(repository.findIdentifier(dsl, identity, "msTfs", UserMatchType.LOGIN))
                .contains("CORP\\ivanov");
        assertThat(repository.findIdentity(dsl, "msTfs", UserMatchType.LOGIN, "ivanov"))
                .as("an identifier recorded for one system does not answer for another (UM-8.1)")
                .isEmpty();
    }

    @Test
    void theRowsOfOneSystemAreReadableAsAWhole() {
        UUID identity = UUID.randomUUID();
        repository.insert(dsl, row(identity, "sferaTasks", UserMatchType.LOGIN, "ivanov"), NOW);
        repository.insert(dsl, row(UUID.randomUUID(), "msTfs", UserMatchType.LOGIN, "petrov"), NOW);

        assertThat(repository.allFor(dsl, "sferaTasks"))
                .singleElement()
                .satisfies(stored -> {
                    assertThat(stored.identity()).isEqualTo(identity);
                    assertThat(stored.identifierNormalized()).isEqualTo("ivanov");
                    assertThat(stored.source()).isEqualTo(UserMappingSource.AUTO);
                });
    }

    private static UserMappingRow row(UUID identity, String connector, UserMatchType type, String identifier) {
        return UserMappingRow.of(identity, connector, type, identifier, UserMappingSource.AUTO);
    }
}
