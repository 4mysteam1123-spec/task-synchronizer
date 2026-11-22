package org.tasksyncronizer.core.usermapping;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The kinds of identifier F10 names, and what happens to a literal that is
 * neither.
 *
 * <p>The kind arrives inside a flow's expression as a literal
 * ({@code $resolveUser(..., 'email')}) and cannot be checked when the document
 * is saved — the same reason D11 does not check a computed native field name.
 * A misspelled kind therefore has to behave as "nothing matches" rather than
 * raise: that is the accepted trade-off recorded in this change's design, and
 * it is pinned here so nobody "fixes" it into an exception that would fail
 * every record of a flow.
 */
class UserMatchTypeTest {

    @Test
    void theTwoKindsAreNamedAsAFlowSpellsThem() {
        assertThat(UserMatchType.of("email")).contains(UserMatchType.EMAIL);
        assertThat(UserMatchType.of("login")).contains(UserMatchType.LOGIN);
        assertThat(UserMatchType.EMAIL.literal()).isEqualTo("email");
        assertThat(UserMatchType.LOGIN.literal()).isEqualTo("login");
    }

    @Test
    void aKindNobodyDeclaresIsNotAKind() {
        assertThat(UserMatchType.of("emial")).isEmpty();
        assertThat(UserMatchType.of("EMAIL")).isEmpty();
        assertThat(UserMatchType.of("")).isEmpty();
        assertThat(UserMatchType.of(null)).isEmpty();
    }
}
