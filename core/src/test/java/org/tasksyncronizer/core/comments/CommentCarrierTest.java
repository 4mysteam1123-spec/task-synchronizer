package org.tasksyncronizer.core.comments;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The carrier itself (CMT-2): a row per comment of one side, a copy that names
 * the original it was written from, and a journal nothing takes a row out of.
 *
 * <p>Where the attachment carrier <em>computes</em> the correspondence by an
 * anti-join over content hashes (D17), this one <b>stores</b> it — there is
 * nothing to compute it from. The same text twice is two comments in both
 * systems here, and two people legitimately write «+1».
 */
class CommentCarrierTest extends AbstractCommentPostgresTest {

    private static final Instant NOW = Instant.parse("2026-09-16T10:00:00Z");

    private final CommentRefRepository carrier = new CommentRefRepository();

    @Test
    @DisplayName("CMT-2: a comment read on a side becomes a row, and reading it again adds none")
    void takingInACommentIsInsertionAndOnlyInsertion() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");

        carrier.record(dsl(), flow, pair, SideLabel.A, "20", NOW);
        carrier.record(dsl(), flow, pair, SideLabel.A, "20", NOW.plusSeconds(60));

        assertThat(carrier.ofPair(dsl(), pair)).singleElement().satisfies(row -> {
            assertThat(row.externalId()).isEqualTo("20");
            assertThat(row.side()).isEqualTo(SideLabel.A);
            assertThat(row.originId()).as("written by a person on this side").isNull();
            assertThat(row.firstSeenAt()).isEqualTo(NOW);
        });
    }

    @Test
    @DisplayName("CMT-2: an original with no copy is what the transfer works on")
    void anOriginalWithNoCopyIsWork() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        UUID original = carrier.record(dsl(), flow, pair, SideLabel.A, "20", NOW);

        assertThat(carrier.untransferred(dsl(), pair, SideLabel.A))
                .extracting(StoredComment::id).containsExactly(original);

        UUID copy = carrier.reserve(dsl(), flow, pair, SideLabel.B, original, "digest", NOW);
        carrier.confirm(dsl(), copy, "99");

        assertThat(carrier.untransferred(dsl(), pair, SideLabel.A))
                .as("what makes a repeated tick write nothing is this row, not a comparison of text")
                .isEmpty();
    }

    @Test
    @DisplayName("CMT-2.1: a copy is never work, whichever side it sits on")
    void aCopyIsNeverCarriedBack() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        UUID original = carrier.record(dsl(), flow, pair, SideLabel.A, "20", NOW);
        UUID copy = carrier.reserve(dsl(), flow, pair, SideLabel.B, original, "digest", NOW);
        carrier.confirm(dsl(), copy, "99");

        assertThat(carrier.untransferred(dsl(), pair, SideLabel.B))
                .as("a copy carries origin_id and is out of the transfer by construction — which is"
                        + " why the attribution header never has to be recognized (CMT-5)")
                .isEmpty();
    }

    @Test
    @DisplayName("CMT-2.2: the same text on two sides is two originals, and both travel")
    void twoIdenticalTextsAreTwoOriginals() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        carrier.record(dsl(), flow, pair, SideLabel.A, "20", NOW);
        carrier.record(dsl(), flow, pair, SideLabel.B, "99", NOW);

        assertThat(carrier.untransferred(dsl(), pair, SideLabel.A)).hasSize(1);
        assertThat(carrier.untransferred(dsl(), pair, SideLabel.B)).hasSize(1);
    }

    @Test
    @DisplayName("CMT-9: a reservation stands until it is settled, and it is what is looked for first")
    void aReservationIsAReadableRowWithNoIdentifier() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        UUID original = carrier.record(dsl(), flow, pair, SideLabel.A, "20", NOW);

        UUID reservation = carrier.reserve(dsl(), flow, pair, SideLabel.B, original, "digest", NOW);

        assertThat(carrier.reservationsOn(dsl(), pair, SideLabel.B))
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.id()).isEqualTo(reservation);
                    assertThat(row.externalId()).isNull();
                    assertThat(row.originId()).isEqualTo(original);
                    assertThat(row.sentDigest()).isEqualTo("digest");
                });
        assertThat(carrier.untransferred(dsl(), pair, SideLabel.A))
                .as("a reservation already claims the original: a second write would be the duplicate"
                        + " the reservation exists to prevent")
                .isEmpty();
    }

    @Test
    @DisplayName("CMT-9.3: dropping a reservation puts its original back into work")
    void droppingAReservationReleasesItsOriginal() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        UUID original = carrier.record(dsl(), flow, pair, SideLabel.A, "20", NOW);
        UUID reservation = carrier.reserve(dsl(), flow, pair, SideLabel.B, original, "digest", NOW);

        carrier.dropReservation(dsl(), reservation);

        assertThat(carrier.reservationsOn(dsl(), pair, SideLabel.B)).isEmpty();
        assertThat(carrier.untransferred(dsl(), pair, SideLabel.A))
                .as("the operator's repeat is their statement that the copy is not there")
                .extracting(StoredComment::id).containsExactly(original);
        assertThat(carrier.ofPair(dsl(), pair))
                .as("the original itself is untouched: only the reservation goes")
                .hasSize(1);
    }

    @Test
    @DisplayName("CMT-8.3: an original that is gone from the read is closed, not deleted")
    void anOriginalThatVanishedIsClosedAndStopsBeingWork() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        UUID original = carrier.record(dsl(), flow, pair, SideLabel.A, "20", NOW);

        carrier.close(dsl(), original, CommentClosure.GONE_BEFORE_TRANSFER, NOW);

        assertThat(carrier.untransferred(dsl(), pair, SideLabel.A)).isEmpty();
        assertThat(carrier.ofPair(dsl(), pair))
                .as("the carrier is a journal: a row that is deleted would be taken in again on the"
                        + " next read and carried, which is what the row exists to prevent")
                .singleElement()
                .satisfies(row -> assertThat(row.closedReason())
                        .isEqualTo(CommentClosure.GONE_BEFORE_TRANSFER));
    }

    @Test
    @DisplayName("CMT-9.2: an unsettled reservation is marked, and the mark is what a repeat reads")
    void anUnconfirmedReservationCarriesWhenItWasRaised() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        UUID original = carrier.record(dsl(), flow, pair, SideLabel.A, "20", NOW);
        UUID reservation = carrier.reserve(dsl(), flow, pair, SideLabel.B, original, "digest", NOW);

        carrier.markUnconfirmed(dsl(), reservation, NOW.plusSeconds(300));

        assertThat(carrier.reservationsOn(dsl(), pair, SideLabel.B))
                .singleElement()
                .satisfies(row -> assertThat(row.unconfirmedAt()).isEqualTo(NOW.plusSeconds(300)));
    }
}
