package org.tasksyncronizer.connectors.sferatasks;

import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.PageCursor;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tasks 3.5 and 3.12: the cursor names a <em>value</em> — the change time it is
 * anchored on — together with <b>which records were already handed out at that
 * value</b>, and never an offset into the API's paging.
 *
 * <p>The set is what replaces a tiebreak sferaTasks does not have (D-SF6).
 * Nothing about the order of a same-instant group can be requested: a second
 * sort key is ignored, {@code number} refuses ordering comparisons and an
 * {@code id} filter answers 200 and matches nothing. Discarding an already-read
 * prefix by comparing identities would therefore assume an order the API never
 * promised, and would lose a record every time it returned the group
 * differently.
 */
class SferaTasksCursorTest {

    private static final Instant CHANGED_AT = Instant.parse("2026-08-21T11:17:31Z");

    @Test
    void roundTripsTheAnchorAndEveryIdentityHandedOutAtIt() {
        SferaTasksCursor anchor = new SferaTasksCursor(CHANGED_AT, Set.of("PPTS-17", "PPTS-1"));

        assertThat(SferaTasksCursor.decode(anchor.encode())).isEqualTo(anchor);
    }

    @Test
    void survivesIdentitiesCarryingWhateverCharactersAnExternalIdMayCarry() {
        SferaTasksCursor anchor = new SferaTasksCursor(
                CHANGED_AT, new LinkedHashSet<>(Set.of("weird id/with:separators", "a\"quoted\"one")));

        assertThat(SferaTasksCursor.decode(anchor.encode())).isEqualTo(anchor);
    }

    @Test
    void carriesNothingButTheAnchorAndItsSeenSet() {
        PageCursor encoded = new SferaTasksCursor(CHANGED_AT, Set.of("PPTS-1")).encode();

        assertThat(encoded.value())
                .as("a page index in the cursor is an offset, and an offset skips a record whose "
                        + "neighbour was updated mid-load (D119)")
                .doesNotContain("page");
    }

    @Test
    void discardsByMembershipInTheSeenSetAndNeverByComparingIdentities() {
        SferaTasksCursor anchor = new SferaTasksCursor(CHANGED_AT, Set.of("PPTS-17", "PPTS-9"));

        assertThat(anchor.alreadyHandedOut(CHANGED_AT, "PPTS-17")).isTrue();
        assertThat(anchor.alreadyHandedOut(CHANGED_AT, "PPTS-9")).isTrue();
        assertThat(anchor.alreadyHandedOut(CHANGED_AT, "PPTS-18"))
                .as("PPTS-18 sorts below PPTS-9 as a string, so any discard by comparison drops it — "
                        + "and no order within one change time was ever requested or promised (D-SF6)")
                .isFalse();
        assertThat(anchor.alreadyHandedOut(CHANGED_AT.minusSeconds(1), "PPTS-99")).isTrue();
        assertThat(anchor.alreadyHandedOut(CHANGED_AT.plusSeconds(1), "PPTS-0")).isFalse();
    }

    /**
     * The bound the connector puts on the wire is the anchor truncated to the
     * second, because that is the precision this API speaks in (D-SF14). An
     * anchor keeping a fraction would therefore ask sferaTasks for a second and
     * then discard every record in it: the query widens correctly to
     * {@code >= …:31Z}, the records come back at {@code …:31.000Z}, and a
     * discard comparing at full precision answers "already handed out" for all
     * of them though the seen set names none.
     *
     * <p>Reachable, and this connector promises the opposite: a cursor decoded
     * from the previous {@code (updateDate, id)} shape may carry a fraction, and
     * the documented degradation is that its second is <em>re-read</em>.
     */
    @Test
    void anAnchorCarryingAFractionDiscardsNothingItNeverHandedOut() {
        SferaTasksCursor anchor = new SferaTasksCursor(CHANGED_AT.plusMillis(500), Set.of("PPTS-1"));

        assertThat(anchor.filterFrom())
                .as("the bound that goes on the wire and the bound the discard uses have to be one value")
                .isEqualTo(CHANGED_AT);
        assertThat(anchor.alreadyHandedOut(CHANGED_AT, "PPTS-2"))
                .as("a record the query legitimately returned and the seen set does not name")
                .isFalse();
        assertThat(anchor.alreadyHandedOut(CHANGED_AT, "PPTS-1")).isTrue();
    }

    /**
     * {@link SferaTasksCursor#encode()} writes the seen set out, so its order is
     * part of the encoded value: an immutable hash set would emit the
     * identities in an order that depends on a per-JVM salt, and two connectors
     * at the same logical position would mint different cursor strings.
     */
    @Test
    void theEncodedFormIsReproducibleBecauseTheSeenSetKeepsItsOrder() {
        Set<String> handedOut = new LinkedHashSet<>(
                List.of("PPTS-17", "PPTS-1", "PPTS-18", "PPTS-4", "PPTS-31", "PPTS-2"));

        SferaTasksCursor anchor = new SferaTasksCursor(CHANGED_AT, handedOut);

        assertThat(anchor.handedOut()).containsExactlyElementsOf(handedOut);
        assertThat(anchor.encode().value())
                .isEqualTo(new SferaTasksCursor(CHANGED_AT, handedOut).encode().value());
        assertThat(SferaTasksCursor.decode(anchor.encode()).handedOut())
                .containsExactlyElementsOf(handedOut);
    }

    @Test
    void theAnchorIsInclusiveSoTheInstantItNamesIsReReadRatherThanSkipped() {
        SferaTasksCursor anchor = new SferaTasksCursor(CHANGED_AT, Set.of("PPTS-1"));

        assertThat(anchor.filterFrom())
                .as("a strict '>' would drop every record sharing the anchor's second that had not been "
                        + "read yet — silently (D4: a duplicate is harmless, a skip is not)")
                .isEqualTo(CHANGED_AT);
    }

    /**
     * Task 3.12. {@code load_progress.page_cursor} stores this value opaquely
     * and never parses it (V7), and V11 restarts a side's load only when its
     * selection changes — so a cursor minted in the previous
     * {@code (updateDate, id)} shape outlives the deploy that changes the shape.
     * Refusing it would leave the flow standing until someone cleaned the
     * progress row by hand; degrading to its anchor with an empty seen set
     * re-reads that one second, and a re-read record is idempotent (D4).
     */
    @Test
    void aCursorInThePreviousShapeResumesFromItsAnchorRatherThanStoppingTheFlow() {
        PageCursor previousShape = new PageCursor(Base64.getUrlEncoder().withoutPadding()
                .encodeToString((CHANGED_AT + " PPTS-1").getBytes(StandardCharsets.UTF_8)));

        SferaTasksCursor degraded = SferaTasksCursor.decode(previousShape);

        assertThat(degraded.filterFrom()).isEqualTo(CHANGED_AT);
        assertThat(degraded.handedOut())
                .as("the old shape names one identity where the new one needs the whole group, so the "
                        + "safe reading of it is 'none of them' — the second is re-read, not skipped")
                .isEmpty();
    }

    @Test
    void aCursorThisConnectorDidNotProduceIsRejectedRatherThanGuessedAt() {
        assertThatThrownBy(() -> SferaTasksCursor.decode(new PageCursor("not-a-sfera-cursor")))
                .as("silently starting from the beginning would re-create every entity already paired")
                .isInstanceOf(ConnectorException.class);
    }

    @Test
    void aNewShapeCursorSaysSoInItselfSoAFutureShapeCanTellThemApart() {
        String decoded = new String(
                Base64.getUrlDecoder().decode(new SferaTasksCursor(CHANGED_AT, Set.of("PPTS-1")).encode().value()),
                StandardCharsets.UTF_8);

        assertThat(decoded)
                .as("without a version marker the next shape change has nothing to recognise this one by, "
                        + "and a stored cursor becomes a flow that has to be repaired by hand")
                .contains("\"v\":2");
    }
}
