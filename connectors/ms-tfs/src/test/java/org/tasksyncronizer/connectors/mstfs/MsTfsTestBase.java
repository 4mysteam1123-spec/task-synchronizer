package org.tasksyncronizer.connectors.mstfs;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.tasksyncronizer.core.connector.ExternalApiGuard;
import org.tasksyncronizer.core.connector.ScopeDescriptor;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * One WireMock-hosted TFS collection per test, and connectors pointed at it.
 *
 * <p>The personal access token is a fake, and it is the only token that ever
 * exists in this module: nothing in CI or in these tests reads a real
 * credential (D90).
 */
abstract class MsTfsTestBase {

    protected static final ObjectMapper MAPPER = new ObjectMapper();

    protected static final String FAKE_PAT = "test-only-personal-access-token";
    protected static final String PROJECT = "Contoso";

    protected MsTfsStub tfs;
    protected WireMockServer wireMock;

    @BeforeEach
    void startTfs() {
        tfs = new MsTfsStub();
        wireMock = MsTfsStub.startServing(tfs);
    }

    @AfterEach
    void stopTfs() {
        wireMock.stop();
    }

    protected MsTfsConnector connector(int pageSize) {
        return new MsTfsConnector(settings(), ExternalApiGuard.unrestricted(MsTfsStub.NAME), pageSize);
    }

    protected MsTfsSettings settings() {
        return MsTfsSettings.from(Map.of(
                MsTfsSettings.COLLECTION_URL_VARIABLE, wireMock.baseUrl(),
                MsTfsSettings.PAT_VARIABLE, FAKE_PAT)::get);
    }

    /**
     * A response body the real collection served, read out of the recorded set.
     *
     * <p>Failure classification is built on what the server put in the body, so
     * a test that hand-wrote one would prove the classifier agrees with the
     * test's author rather than with TFS. These are the collection's own bytes
     * (TFS-19).
     */
    protected static String recorded(String response) {
        try (InputStream stream = MsTfsTestBase.class.getClassLoader()
                .getResourceAsStream("recorded/" + response)) {
            if (stream == null) {
                throw new IllegalStateException("missing recorded response: " + response);
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The selection a flow declares for its TFS side (D-T7). */
    protected static ScopeDescriptor scope(String teamProject, String... workItemTypes) {
        ObjectNode declared = MAPPER.createObjectNode().put("teamProject", teamProject);
        if (workItemTypes.length > 0) {
            var types = declared.putArray("workItemTypes");
            for (String type : workItemTypes) {
                types.add(type);
            }
        }
        return ScopeDescriptor.of(declared);
    }
}
