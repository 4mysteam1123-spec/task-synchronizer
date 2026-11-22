package org.tasksyncronizer.core.links;

import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The key a {@code pending_operation} row carries has to name exactly one
 * record (F11, D28): what ends a wait is a string comparison, so two different
 * records sharing a key means loading one of them resumes a pair that was
 * waiting for the other — and the attachment phase then writes the dangling
 * link the deferral existed to prevent.
 *
 * <p>Two parts since `untyped-link-targets`, not three: at the moment a link is
 * resolved the selection of its target is not known, so a key that carried
 * one could not be rebuilt by the side that ends the wait (D-U4).
 */
class LinkDependencyTest {

    @Test
    void twoDifferentRecordsNeverShareAKey() {
        // The id is not the core's to choose — it is whatever the other system
        // puts in it, separator included.
        assertThat(LinkDependency.on(SideLabel.A, "child:B:parent").key())
                .isNotEqualTo(LinkDependency.on(SideLabel.B, "parent").key());
    }

    @Test
    void anEscapeCharacterInARecordIdDoesNotForgeAnotherKey() {
        assertThat(LinkDependency.on(SideLabel.A, "a\\:b").key())
                .isNotEqualTo(LinkDependency.on(SideLabel.A, "a").key() + ":b");
    }

    @Test
    void theSameRecordAlwaysProducesTheSameKey() {
        assertThat(LinkDependency.on(SideLabel.B, "EXT-1").key())
                .isEqualTo(LinkDependency.on(SideLabel.B, "EXT-1").key());
    }

    @Test
    void oneRecordIdIsOneKeyWhateverSelectionTheRecordTurnsOutToBe() {
        // The wait is recorded by link resolution, which knows only the id, and
        // ended by the load, which knows the record's selection as well. A key
        // that carried the type would be built one way on one side and another
        // on the other, and the wait would simply never end (D-U4).
        assertThat(LinkDependency.on(SideLabel.B, "EXT-1").key())
                .isEqualTo("link:B:EXT-1");
    }

    @Test
    void theSideIsPartOfTheKey() {
        assertThat(LinkDependency.on(SideLabel.A, "EXT-1").key())
                .as("the ids of the two systems are different namespaces that happen to be strings")
                .isNotEqualTo(LinkDependency.on(SideLabel.B, "EXT-1").key());
    }
}
