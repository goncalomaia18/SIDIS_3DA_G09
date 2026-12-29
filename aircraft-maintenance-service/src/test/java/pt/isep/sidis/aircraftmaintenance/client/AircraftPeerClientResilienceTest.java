package pt.isep.sidis.aircraftmaintenance.client;

import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;
import pt.isep.sidis.aircraftmaintenance.resilience.ExternalCallResilience;

import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AircraftPeerClientResilienceTest {

    @Test
    void retriesAnUnavailableHttpPeerOnlyOnce() throws Exception {
        checkHttpFailure(503, 2);
    }

    @Test
    void doesNotRetryValidNotFoundResponse() throws Exception {
        checkHttpFailure(404, 1);
    }

    private void checkHttpFailure(int status, int expectedCalls) throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/aircraft-models/instances/local/CS-TEST", exchange -> {
            calls.incrementAndGet();
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        server.start();
        try {
            MockEnvironment env = new MockEnvironment()
                    .withProperty("resilience4j.retry.instances.external.wait-duration", "1ms")
                    .withProperty("resilience4j.retry.instances.external.enable-exponential-backoff", "false")
                    .withProperty("resilience4j.retry.instances.external.enable-randomized-wait", "false")
                    // Keep the HTTP dispatch test deterministic on slow test machines.
                    .withProperty("resilience4j.timelimiter.instances.external.timeout-duration", "2s");
            DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
            beans.registerSingleton("meters", new SimpleMeterRegistry());
            try (ExternalCallResilience resilience = new ExternalCallResilience(
                    env, beans.getBeanProvider(MeterRegistry.class), beans.getBeanProvider(Tracer.class))) {
                String url = "http://127.0.0.1:" + server.getAddress().getPort();
                AircraftPeerClient client = new AircraftPeerClient(url, "test", "test", RestClient.builder(), resilience);
                ResponseStatusException error = assertThrows(ResponseStatusException.class,
                        () -> client.findAircraftOnPeers("CS-TEST"));
                assertEquals(status, error.getStatusCode().value());
                assertEquals(expectedCalls, calls.get());
            }
        } finally {
            server.stop(0);
        }
    }
}
