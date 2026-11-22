package org.tasksyncronizer.connectors.sferatasks;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.tasksyncronizer.core.connector.ExternalApiGuard;
import org.tasksyncronizer.core.connector.ScopeDescriptor;

import java.util.Map;

/**
 * One WireMock-hosted sferaTasks per test, and connectors pointed at it.
 *
 * <p>The token is a fake, and it is the only token that ever exists in this
 * repository: nothing in CI or in these tests reads a real credential (D90).
 */
abstract class SferaTasksTestBase {

    protected static final ObjectMapper MAPPER = new ObjectMapper();

    /** What a pass hands a connector for a side that declares no selection (D98). */
    protected static final ScopeDescriptor WHOLE_SELECTION = ScopeDescriptor.everything();

    protected static final String FAKE_TOKEN = "test-only-bearer-token";

    protected SferaTasksStub stub;
    protected WireMockServer wireMock;

    @BeforeEach
    void startSferaTasks() {
        stub = new SferaTasksStub();
        wireMock = SferaTasksStub.startServing(stub);
    }

    @AfterEach
    void stopSferaTasks() {
        wireMock.stop();
    }

    protected SferaTasksConnector connector(int pageSize) {
        return new SferaTasksConnector(settings(), ExternalApiGuard.unrestricted("sfera-tasks"), pageSize);
    }

    protected SferaTasksSettings settings() {
        return SferaTasksSettings.from(Map.of(
                SferaTasksSettings.BASE_URL_VARIABLE, wireMock.baseUrl(),
                SferaTasksSettings.TOKEN_VARIABLE, FAKE_TOKEN)::get);
    }
}
