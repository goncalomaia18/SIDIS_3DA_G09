
package pt.isep.sidis.flightoperations.client;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import pt.isep.sidis.flightoperations.resilience.ExternalCallResilience;
import pt.isep.sidis.flightoperations.application.dto.RouteResponseDTO;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

@Component
public class RouteClient {

    private final RestClient restClient;
    private final ExternalCallResilience resilience;
    private final List<String> serviceUrls;

    public RouteClient(
            @Value("${services.airports-routes.urls:http://localhost:8083,http://localhost:8084}") String urls,
            @Value("${services.airports-routes.username:user}") String username,
            @Value("${services.airports-routes.password:Sidis123!}") String password,
            RestClient.Builder restClientBuilder,
            ExternalCallResilience resilience) {

        this.serviceUrls = Arrays.stream(urls.split(","))
                .map(String::trim)
                .filter(url -> !url.isEmpty())
                .map(url -> url.replaceAll("/+$", ""))
                .toList();

        SimpleClientHttpRequestFactory factory =
                new SimpleClientHttpRequestFactory();

        this.resilience = resilience;
        factory.setConnectTimeout(resilience.timeout());
        factory.setReadTimeout(resilience.timeout());

        this.restClient = restClientBuilder
                .requestFactory(factory)
                .defaultHeaders(headers -> headers.setBasicAuth(username, password))
                .build();
    }

    public RouteResponseDTO getRouteById(String routeId) {

        AtomicInteger attempt = new AtomicInteger();
        try {
            return resilience.execute("airports-routes", () -> {
                if (serviceUrls.isEmpty()) {
                    throw new IllegalStateException("No Airports & Routes URL configured");
                }
                String serviceUrl = serviceUrls.get(attempt.getAndIncrement() % serviceUrls.size());
                RouteResponseDTO route = restClient.get()
                        .uri(serviceUrl + "/api/routes/{id}", routeId)
                        .retrieve()
                        .onStatus(status -> status.value() == 404, (request, response) -> {
                            throw new IllegalArgumentException("Route not found: " + routeId);
                        })
                        .onStatus(HttpStatusCode::isError, (request, response) -> {
                            throw new IllegalStateException("Airports & Routes returned HTTP " + response.getStatusCode());
                        })
                        .body(RouteResponseDTO.class);
                if (route == null) {
                    throw new IllegalStateException("Airports & Routes returned an empty response");
                }
                return route;
            });
        } catch (IllegalArgumentException error) {
            throw error;
        } catch (RuntimeException error) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                    "Airports & Routes is unavailable", error);
        }
    }
}
