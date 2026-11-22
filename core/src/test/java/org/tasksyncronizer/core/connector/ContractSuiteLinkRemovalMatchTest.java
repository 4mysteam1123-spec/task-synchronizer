package org.tasksyncronizer.core.connector;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ConnectorContractTestSuite.WriteRequest;

import java.io.IOException;
import java.io.UncheckedIOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * CONN-20.7's widening, from the side that decides whether it is a widening or
 * a hole: what may stand for "the removal happened".
 *
 * <p>The check looks at the whole request because two APIs express a removal in
 * exact opposites — a partial write names the target in its <b>body</b>, a call
 * of its own names it in the <b>path</b> and has no body at all. Looked for in
 * the body alone, a connector of the second kind fails the suite for nothing
 * but the shape its system offers.
 *
 * <p>Which is why the path is only ever read on a request that <em>could</em>
 * be such a call. Read on every request, an ordinary entity identifier stands
 * in for the removal: a connector whose {@code existingLinkTargetToRemove()}
 * happens to equal its {@code existingId()} passes the check having removed
 * nothing — the one hole the narrow, whole-segment comparison exists to close.
 */
class ContractSuiteLinkRemovalMatchTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void anIdentifierInAnOrdinaryRequestPathDoesNotStandForARemoval() {
        assertThat(ConnectorContractTestSuite.namesRemoved(
                new WriteRequest("GET", "/api/v1/entities/PPTS-1", body("{}")), "PPTS-1"))
                .as("a read of the entity says nothing about a removal, and its path names it")
                .isFalse();
        assertThat(ConnectorContractTestSuite.namesRemoved(
                new WriteRequest("PATCH", "/api/v1/entities/PPTS-1",
                        body("{\"children\":[\"LINK-ADDED\"]}")), "PPTS-1"))
                .as("a write carrying only additions says nothing about a removal either, however its "
                        + "path is spelled")
                .isFalse();
    }

    @Test
    void aCallOfItsOwnAddressedByTheTargetIsARemoval() {
        assertThat(ConnectorContractTestSuite.namesRemoved(
                new WriteRequest("DELETE", "/api/v1/entities/PPTS-1/attributes/children/PPTS-17",
                        body("{}")), "PPTS-17"))
                .isTrue();
    }

    @Test
    void aPartialWriteNamingTheTargetInItsBodyIsARemoval() {
        assertThat(ConnectorContractTestSuite.namesRemoved(
                new WriteRequest("PATCH", "/_apis/wit/workitems/17",
                        body("{\"op\":\"remove\",\"value\":\"LINK-REMOVED\"}")), "LINK-REMOVED"))
                .as("the positional API says it in the body, and that reading is unchanged")
                .isTrue();
    }

    @Test
    void aSegmentThatMerelyContainsTheTargetIsNotTheTarget() {
        assertThat(ConnectorContractTestSuite.namesRemoved(
                new WriteRequest("DELETE", "/api/v1/entities/PPTS-1/attributes/children/PPTS-170",
                        body("{}")), "PPTS-17"))
                .as("whole segments, so a longer identifier does not stand in for a shorter one")
                .isFalse();
    }

    /**
     * {@code URLDecoder.decode} throws on a lone {@code %} that is not followed
     * by two hexadecimal digits, and a path segment is an unconstrained string
     * — so the suite would end in a decoding error instead of in a readable
     * assertion about the contract.
     */
    @Test
    void aSegmentThatIsNotValidPercentEncodingFailsNoDecoderAndNamesNothing() {
        assertThatCode(() -> assertThat(ConnectorContractTestSuite.namesRemoved(
                new WriteRequest("DELETE", "/api/v1/entities/PPTS-1/attributes/children/100%",
                        body("{}")), "PPTS-17"))
                .isFalse())
                .doesNotThrowAnyException();
        assertThat(ConnectorContractTestSuite.namesRemoved(
                new WriteRequest("DELETE", "/api/v1/entities/PPTS-1/attributes/children/100%",
                        body("{}")), "100%"))
                .as("undecodable is read as itself, so a target spelled that way is still found")
                .isTrue();
    }

    private static com.fasterxml.jackson.databind.JsonNode body(String json) {
        try {
            return JSON.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
