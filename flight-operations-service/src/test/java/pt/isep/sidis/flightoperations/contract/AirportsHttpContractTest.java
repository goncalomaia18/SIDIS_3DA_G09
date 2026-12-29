package pt.isep.sidis.flightoperations.contract;

import au.com.dius.pact.consumer.MockServer;
import au.com.dius.pact.consumer.dsl.PactDslJsonBody;
import au.com.dius.pact.consumer.dsl.PactDslWithProvider;
import au.com.dius.pact.consumer.junit5.PactConsumerTestExt;
import au.com.dius.pact.consumer.junit5.PactTestFor;
import au.com.dius.pact.core.model.PactSpecVersion;
import au.com.dius.pact.core.model.RequestResponsePact;
import au.com.dius.pact.core.model.annotations.Pact;
import au.com.dius.pact.core.model.annotations.PactDirectory;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.client.RestClient;
import pt.isep.sidis.flightoperations.client.AirportsRoutesAvailability;
import pt.isep.sidis.flightoperations.resilience.ExternalCallResilience;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

@ExtendWith(PactConsumerTestExt.class)
@PactTestFor(providerName = "airports-routes-service", pactVersion = PactSpecVersion.V3)
@PactDirectory("../contracts")
class AirportsHttpContractTest {

    @Pact(consumer = "flight-operations-service")
    RequestResponsePact ready(PactDslWithProvider builder) {
        return builder
                .given("Airports & Routes is ready")
                .uponReceiving("a readiness request")
                .path("/actuator/health/readiness")
                .method("GET")
                .willRespondWith()
                .status(200)
                .headers(Map.of("Content-Type", "application/vnd.spring-boot.actuator.v3+json"))
                .body(new PactDslJsonBody().stringValue("status", "UP"))
                .toPact();
    }

    @Test
    @SuppressWarnings("unchecked")
    @PactTestFor(pactMethod = "ready")
    void seesAirportsRoutesAsAvailable(MockServer server) {
        MockEnvironment env = new MockEnvironment()
                .withProperty("resilience4j.timelimiter.instances.external.timeout-duration", "5s");
        try (ExternalCallResilience resilience = new ExternalCallResilience(
                env, new SimpleMeterRegistry(), (ObjectProvider<Tracer>) mock(ObjectProvider.class))) {
            assertTrue(new AirportsRoutesAvailability(server.getUrl(), RestClient.builder(), resilience)
                    .isAvailable());
        }
    }
}