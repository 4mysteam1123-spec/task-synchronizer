package org.tasksyncronizer.core.connector;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConnectorCapabilitiesTest {

    @Test
    void partialUpdateSupportedReportsTheD108FlagAsTrue() {
        ConnectorCapabilities capabilities = ConnectorCapabilities.builder()
                .partialUpdate(PartialUpdateSupport.supported())
                .build();

        assertThat(capabilities.supportsPartialUpdate()).isTrue();
    }

    @Test
    void partialUpdateUnsupportedReportsTheD108FlagAsFalse() {
        ConnectorCapabilities capabilities = ConnectorCapabilities.builder()
                .partialUpdate(PartialUpdateSupport.unsupported(OptimisticConcurrency.ETAG))
                .build();

        assertThat(capabilities.supportsPartialUpdate()).isFalse();
    }

    /**
     * D108's "documented limitation" case is the whole reason the flag is not
     * just a boolean: a connector that can neither patch nor detect a
     * concurrent write has an unprotected race window, and §12 of the
     * requirements doc requires that to be visible rather than assumed away.
     */
    @Test
    void unguardedReadModifyWriteIsMachineVisible() {
        ConnectorCapabilities unguarded = ConnectorCapabilities.builder()
                .partialUpdate(PartialUpdateSupport.unsupported(OptimisticConcurrency.NONE))
                .build();
        ConnectorCapabilities guarded = ConnectorCapabilities.builder()
                .partialUpdate(PartialUpdateSupport.unsupported(OptimisticConcurrency.VERSION_NUMBER))
                .build();
        ConnectorCapabilities patching = ConnectorCapabilities.builder()
                .partialUpdate(PartialUpdateSupport.supported())
                .build();

        assertThat(unguarded.hasUnguardedWriteRaceWindow()).isTrue();
        assertThat(guarded.hasUnguardedWriteRaceWindow()).isFalse();
        assertThat(patching.hasUnguardedWriteRaceWindow()).isFalse();
    }

    @Test
    void defaultsAreTheConservativeChoice() {
        ConnectorCapabilities capabilities = ConnectorCapabilities.builder().build();

        assertThat(capabilities.supportsPartialUpdate()).isFalse();
        assertThat(capabilities.supportsIdCursorPagination()).isFalse();
        assertThat(capabilities.supportsRevisions()).isFalse();
    }

    /**
     * The one flag whose default is the permissive answer, and deliberately so.
     * {@code delete} is a required method of the D8 surface, not an optional
     * extra like revision history: every connector is expected to serve it, and
     * this flag records an <em>exception</em> to the contract rather than an
     * addition to it. Defaulting it to {@code false} would silently exempt
     * every existing connector from D4's idempotent-delete requirement — the
     * opposite of what a conservative default is for.
     */
    @Test
    void deletionIsServedUnlessAConnectorDeclaresOtherwise() {
        assertThat(ConnectorCapabilities.builder().build().supportsDeletion()).isTrue();
        assertThat(ConnectorCapabilities.builder().supportsDeletion(false).build().supportsDeletion())
                .isFalse();
    }

    /**
     * F9/§12: an external system that cannot delete is a limitation the
     * platform reports rather than one each connector's README states by hand
     * and then forgets.
     */
    @Test
    void aConnectorThatCannotDeleteCarriesThatAsADocumentedLimitation() {
        ConnectorCapabilities cannotDelete = ConnectorCapabilities.builder()
                .partialUpdate(PartialUpdateSupport.supported())
                .supportsDeletion(false)
                .build();

        assertThat(ConnectorLimitations.describe("sferaTasks", cannotDelete))
                .hasValueSatisfying(limitation -> assertThat(limitation)
                        .contains("sferaTasks")
                        .contains("deletion"));
    }

    @Test
    void partialUpdateSupportIsRequired() {
        assertThatThrownBy(() -> new ConnectorCapabilities(
                null, false, false, true, CommentTextFormat.HTML))
                .isInstanceOf(NullPointerException.class);
    }

    /**
     * The markup a comment is <b>written</b> in is declared, never guessed
     * (CMT-6), and the undeclared answer is the loud one rather than the tidy
     * one.
     *
     * <p>The two mistakes are not symmetric, and that is the whole reason this
     * default is what it is. Escaped HTML written into a system that stores
     * text verbatim shows up as visible tags in the comment feed: ugly, and
     * nothing is lost. Raw text written into a system that reads it as markup
     * loses everything from the first {@code <} — measured against TFS, which
     * answered {@code 200} to it. A connector that forgets to declare therefore
     * gets the mistake somebody notices.
     */
    @Test
    void anUndeclaredCommentFormatIsTheOneThatLosesNoText() {
        assertThat(ConnectorCapabilities.builder()
                .partialUpdate(PartialUpdateSupport.supported())
                .build()
                .commentTextFormat())
                .isEqualTo(CommentTextFormat.HTML);

        assertThat(ConnectorCapabilities.builder()
                .partialUpdate(PartialUpdateSupport.supported())
                .commentTextFormat(CommentTextFormat.PLAIN)
                .build()
                .commentTextFormat())
                .isEqualTo(CommentTextFormat.PLAIN);
    }

    @Test
    void unsupportedRequiresAnExplicitConcurrencyAnswer() {
        assertThatThrownBy(() -> PartialUpdateSupport.unsupported(null))
                .isInstanceOf(NullPointerException.class);
    }
}
