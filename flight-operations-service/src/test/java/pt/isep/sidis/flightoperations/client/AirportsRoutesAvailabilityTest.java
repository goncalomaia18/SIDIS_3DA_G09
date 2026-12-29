package pt.isep.sidis.flightoperations.client;

import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;
import pt.isep.sidis.flightoperations.resilience.ExternalCallResilience;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AirportsRoutesAvailabilityTest {

    @Test
    void healthyReadinessAllowsScheduling() throws Exception {
        checkReadiness(200, "UP", true, 1);
    }

    @Test
    void unavailableReadinessRejectsSchedulingAfterTwoAttempts() throws Exception {
        checkReadiness(503, "DOWN", false, 2);
    }

    @Test
    void downHealthBodyIsNotAcceptedEvenWithHttp200() throws Exception {
        checkReadiness(200, "DOWN", false, 2);
    }

    private void checkReadiness(int status, String health, boolean available, int attempts)
            throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/actuator/health/readiness", exchange -> {
            calls.incrementAndGet();
            byte[] body = ("{\"status\":\"" + health + "\"}").getBytes(StandardCharsets.UTF_8);
            try {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, body.length);
                exchange.getResponseBody().write(body);
            } finally {
                exchange.close();
            }
        });
        server.start();

        MockEnvironment env = new MockEnvironment()
                .withProperty("resilience4j.retry.instances.external.wait-duration", "1ms")
                .withProperty("resilience4j.retry.instances.external.enable-exponential-backoff", "false")
                .withProperty("resilience4j.retry.instances.external.enable-randomized-wait", "false")
                .withProperty("resilience4j.timelimiter.instances.external.timeout-duration", "2s");
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        try (ExternalCallResilience resilience = new ExternalCallResilience(
                env, meters, new DefaultListableBeanFactory().getBeanProvider(Tracer.class))) {
            AirportsRoutesAvailability guard = new AirportsRoutesAvailability(
                    "http://127.0.0.1:" + server.getAddress().getPort(),
                    RestClient.builder(), resilience);

            if (available) {
                assertDoesNotThrow(guard::requireAvailable);
            } else {
                ResponseStatusException error = assertThrows(
                        ResponseStatusException.class, guard::requireAvailable);
                assertEquals(503, error.getStatusCode().value());
            }
            assertEquals(attempts, calls.get());
        } finally {
            meters.close();
            server.stop(0);
        }
    }
}
