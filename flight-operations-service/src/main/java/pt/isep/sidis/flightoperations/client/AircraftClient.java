
package pt.isep.sidis.flightoperations.client;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import pt.isep.sidis.flightoperations.resilience.ExternalCallResilience;
import pt.isep.sidis.flightoperations.application.dto.AircraftResponseDTO;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

@Component
public class AircraftClient {

    private final RestClient restClient;
    private final ExternalCallResilience resilience;
    private final List<String> serviceUrls;

    public AircraftClient(
            @Value("${services.aircraft-maintenance.urls:http://localhost:8081,http://localhost:8085}")
            String urls,

            @Value("${services.aircraft-maintenance.username:user}")
            String username,

            @Value("${services.aircraft-maintenance.password:Sidis123!}")
            String password,

            @Value("${sidis.security.aircraft-oauth-enabled:${sidis.security.peer-oauth-enabled:false}}")
            boolean oauthEnabled,
            @Value("${services.aircraft-maintenance.oauth-registration-id:flight-peer}")
            String registrationId,
            ObjectProvider<OAuth2AuthorizedClientManager> managerProvider,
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

        RestClient.Builder builder = restClientBuilder.requestFactory(factory);
        if (oauthEnabled) {
            OAuth2AuthorizedClientManager manager = managerProvider.getObject();
            builder.requestInterceptor((request, body, execution) -> {
                OAuth2AuthorizedClient client;
                try {
                    client = manager.authorize(OAuth2AuthorizeRequest
                            .withClientRegistrationId(registrationId)
                            .principal("flight-operations-service")
                            .build());
                } catch (RuntimeException exception) {
                    throw new IllegalStateException("Could not obtain Aircraft OAuth2 access token", exception);
                }
                if (client == null || client.getAccessToken() == null) {
                    throw new IllegalStateException("Aircraft OAuth2 token unavailable");
                }
                request.getHeaders().setBearerAuth(client.getAccessToken().getTokenValue());
                return execution.execute(request, body);
            });
        } else {
            // Legacy development mode only.
            builder.defaultHeaders(headers -> headers.setBasicAuth(username, password));
        }
        this.restClient = builder.build();
    }

    public AircraftResponseDTO getAircraftByRegistrationNumber(
            String registrationNumber) {

        AtomicInteger attempt = new AtomicInteger();
        try {
            return resilience.execute("aircraft-maintenance", () -> {
                if (serviceUrls.isEmpty()) {
                    throw new IllegalStateException("No Aircraft & Maintenance URL configured");
                }
                String serviceUrl = serviceUrls.get(attempt.getAndIncrement() % serviceUrls.size());
                AircraftResponseDTO aircraft = restClient.get()
                        .uri(serviceUrl + "/api/aircraft-models/instances/{registrationNumber}", registrationNumber)
                        .retrieve()
                        .onStatus(status -> status.value() == 404, (request, response) -> {
                            throw new IllegalArgumentException("Aircraft not found: " + registrationNumber);
                        })
                        .onStatus(HttpStatusCode::isError, (request, response) -> {
                            throw new IllegalStateException("Aircraft & Maintenance returned HTTP " + response.getStatusCode());
                        })
                        .body(AircraftResponseDTO.class);
                if (aircraft == null) {
                    throw new IllegalStateException("Aircraft & Maintenance returned an empty response");
                }
                return aircraft;
            });
        } catch (IllegalArgumentException error) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Aircraft not found: " + registrationNumber, error);
        } catch (RuntimeException error) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Aircraft & Maintenance is unavailable", error);
        }
    }
}
