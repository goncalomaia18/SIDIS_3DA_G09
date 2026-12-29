package pt.isep.sidis.flightoperations.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;
import pt.isep.sidis.flightoperations.resilience.ExternalCallResilience;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Availability guard for new Sagas. Readiness includes the target's database
 * and RabbitMQ; it is deliberately not a replacement for T2 business validation.
 */
@Component
public class AirportsRoutesAvailability {
    private static final Logger log = LoggerFactory.getLogger(AirportsRoutesAvailability.class);
    private static final String DEPENDENCY = "airports-routes-readiness";

    private final List<String> urls;
    private final RestClient restClient;
    private final ExternalCallResilience resilience;

    public AirportsRoutesAvailability(
            @Value("${services.airports-routes.urls:http://localhost:8083,http://localhost:8084}") String urls,
            RestClient.Builder builder,
            ExternalCallResilience resilience) {
        this.urls = Arrays.stream(urls.split(","))
                .map(String::trim)
                .filter(url -> !url.isEmpty())
                .map(url -> url.replaceAll("/+$", ""))
                .toList();
        this.resilience = resilience;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(resilience.timeout());
        factory.setReadTimeout(resilience.timeout());
        // The readiness endpoint is explicitly public in Airports & Routes.
        this.restClient = builder.requestFactory(factory).build();
    }

    public boolean isAvailable() {
        AtomicInteger attempt = new AtomicInteger();
        try {
            return resilience.execute(DEPENDENCY, () -> {
                if (urls.isEmpty()) {
                    throw new IllegalStateException("No Airports & Routes URL configured");
                }
                String url = urls.get(attempt.getAndIncrement() % urls.size());
                Map<?, ?> health = restClient.get()
                        .uri(url + "/actuator/health/readiness")
                        .retrieve()
                        .body(Map.class);
                if (health == null || !"UP".equals(health.get("status"))) {
                    throw new IllegalStateException("Airports & Routes is not ready");
                }
                return true;
            });
        } catch (RuntimeException error) {
            log.warn("Airports & Routes readiness unavailable: {}", error.getMessage());
            return false;
        }
    }

    public void requireAvailable() {
        if (!isAvailable()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Airports & Routes is unavailable; new scheduling is temporarily disabled");
        }
    }
}
