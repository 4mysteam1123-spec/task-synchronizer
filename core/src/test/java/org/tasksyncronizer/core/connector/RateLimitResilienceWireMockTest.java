package org.tasksyncronizer.core.connector;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tasks 4.2 and 4.3, against a real HTTP server: what a connector does when the
 * external API pushes back (D19). Asserted on the requests the external system
 * actually received, which is the only place "did not retry immediately" and
 * "stopped calling" are visible.
 */
class RateLimitResilienceWireMockTest {

    private static final ScopeDescriptor SCOPE = ScopeDescriptor.of(
            new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("project", "OPS"));

    private WireMockServer externalSystem;

    @BeforeEach
    void startExternalSystem() {
        externalSystem = new WireMockServer(options().dynamicPort());
        externalSystem.start();
    }

    @AfterEach
    void stopExternalSystem() {
        externalSystem.stop();
    }

    @Test
    void aRateLimitedRequestIsRetriedAfterBackingOffRatherThanImmediately() {
        externalSystem.stubFor(get(urlPathEqualTo("/api/issue"))
                .inScenario("rate limit")
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withStatus(429).withHeader("Retry-After", "1"))
                .willSetStateTo("second attempt"));
        externalSystem.stubFor(get(urlPathEqualTo("/api/issue"))
                .inScenario("rate limit")
                .whenScenarioStateIs("second attempt")
                .willReturn(okJson("""
                        {"items": [{"id": "OPS-1", "updatedAt": "2026-01-01T00:00:00Z", "fields": {}}],
                         "nextCursor": null}""")));

        Connector connector = new RestStubConnector(externalSystem.baseUrl(), guard(Duration.ofMillis(150), 3),
                ConnectorCapabilities.builder().partialUpdate(PartialUpdateSupport.supported()).build());

        long startedAt = System.nanoTime();
        Page<ExternalEntity> page = connector.listChanged(SCOPE, Instant.EPOCH, Optional.empty());
        Duration elapsed = Duration.ofNanos(System.nanoTime() - startedAt);

        assertThat(page.items()).extracting(ExternalEntity::id).containsExactly("OPS-1");
        externalSystem.verify(2, getRequestedFor(urlPathEqualTo("/api/issue")));
        assertThat(elapsed)
                .as("the retry waited; an immediate retry would land in single-digit milliseconds")
                .isGreaterThanOrEqualTo(Duration.ofMillis(75));
    }

    @Test
    void aRateLimitThatNeverLiftsFailsTheCallAsTransient() {
        externalSystem.stubFor(get(urlPathEqualTo("/api/issue"))
                .willReturn(aResponse().withStatus(429)));

        Connector connector = new RestStubConnector(externalSystem.baseUrl(), guard(Duration.ofMillis(20), 3),
                ConnectorCapabilities.builder().partialUpdate(PartialUpdateSupport.supported()).build());

        assertThatThrownBy(() -> connector.listChanged(SCOPE, Instant.EPOCH, Optional.empty()))
                .as("transient, so the scheduler tier can bring it back later (D35)")
                .isInstanceOf(TransientConnectorException.class);

        externalSystem.verify(3, getRequestedFor(urlPathEqualTo("/api/issue")));
    }

    @Test
    void sustainedFailuresOpenTheCircuitAndStopFurtherCalls() {
        externalSystem.stubFor(get(urlPathEqualTo("/api/issue"))
                .willReturn(aResponse().withStatus(503)));

        ExternalApiGuard guard = ExternalApiGuard.of("external", ExternalApiGuardSettings.builder()
                .requestsPerPeriod(1000)
                .maxAttempts(1)
                .circuitBreakerWindow(4)
                .failureRateThresholdPercent(50)
                .circuitOpenDuration(Duration.ofMinutes(1))
                .build());
        Connector connector = new RestStubConnector(externalSystem.baseUrl(), guard,
                ConnectorCapabilities.builder().partialUpdate(PartialUpdateSupport.supported()).build());

        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> connector.listChanged(SCOPE, Instant.EPOCH, Optional.empty()))
                    .isInstanceOf(TransientConnectorException.class);
        }
        externalSystem.verify(4, getRequestedFor(urlPathEqualTo("/api/issue")));

        assertThatThrownBy(() -> connector.listChanged(SCOPE, Instant.EPOCH, Optional.empty()))
                .isInstanceOf(CircuitOpenException.class);

        externalSystem.verify(4, getRequestedFor(urlPathEqualTo("/api/issue")));
        assertThat(guard.circuitOpen()).isTrue();
    }

    @Test
    void theCircuitClosesAgainOnceTheExternalApiRecovers() {
        externalSystem.stubFor(get(urlPathEqualTo("/api/issue"))
                .inScenario("recovery")
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withStatus(503)));

        ExternalApiGuard guard = ExternalApiGuard.of("external", ExternalApiGuardSettings.builder()
                .requestsPerPeriod(1000)
                .maxAttempts(1)
                .circuitBreakerWindow(2)
                .failureRateThresholdPercent(50)
                .circuitOpenDuration(Duration.ofMillis(100))
                .permittedCallsInHalfOpenState(1)
                .build());
        Connector connector = new RestStubConnector(externalSystem.baseUrl(), guard,
                ConnectorCapabilities.builder().partialUpdate(PartialUpdateSupport.supported()).build());

        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> connector.listChanged(SCOPE, Instant.EPOCH, Optional.empty()))
                    .isInstanceOf(TransientConnectorException.class);
        }
        assertThat(guard.circuitOpen()).isTrue();

        externalSystem.resetAll();
        externalSystem.stubFor(get(urlPathEqualTo("/api/issue"))
                .willReturn(okJson("{\"items\": [], \"nextCursor\": null}")));

        // Poll until the breaker admits a call again, rather than sleeping out
        // the open duration: the transition is time-based inside Resilience4j,
        // and a fixed sleep would be either flaky or needlessly slow.
        org.awaitility.Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(20))
                .ignoreExceptionsInstanceOf(CircuitOpenException.class)
                .untilAsserted(() -> assertThat(
                        connector.listChanged(SCOPE, Instant.EPOCH, Optional.empty()).items()).isEmpty());

        assertThat(guard.circuitOpen()).isFalse();
    }

    private static ExternalApiGuard guard(Duration backoff, int maxAttempts) {
        return ExternalApiGuard.of("external", ExternalApiGuardSettings.builder()
                .requestsPerPeriod(1000)
                .maxAttempts(maxAttempts)
                .initialBackoff(backoff)
                .circuitBreakerWindow(100)
                .build());
    }

    private static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder okJson(String body) {
        return aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody(body);
    }
}
