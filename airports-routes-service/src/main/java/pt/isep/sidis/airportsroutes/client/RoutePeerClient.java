package pt.isep.sidis.airportsroutes.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;
import pt.isep.sidis.airportsroutes.application.dto.RouteViewDTO;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;

@Component
public class RoutePeerClient {

    private static final Logger log = LoggerFactory.getLogger(RoutePeerClient.class);

    private final RestClient restClient;
    private final List<String> peers;

    public RoutePeerClient(
            @Value("${airports.routes.peers:}") String peersConfig,
            ObjectProvider<OAuth2AuthorizedClientManager> authorizedClientManagerProvider,
            @Value("${airports.routes.oauth2.client-registration-id:keycloak}") String clientRegistrationId) {

        this.peers = Arrays.stream(peersConfig.split(","))
                .map(String::trim)
                .filter(peer -> !peer.isEmpty())
                .map(peer -> peer.replaceAll("/+$", ""))
                .toList();

        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(3));

        RestClient.Builder builder = RestClient.builder().requestFactory(factory);

        OAuth2AuthorizedClientManager clientManager = authorizedClientManagerProvider.getIfAvailable();
        if (clientManager != null) {
            builder.requestInterceptor(bearerTokenInterceptor(clientManager, clientRegistrationId));
        } else {
            log.warn("No OAuth2AuthorizedClientManager available; peer requests will not attach Bearer token");
        }

        this.restClient = builder.build();
    }

    private static ClientHttpRequestInterceptor bearerTokenInterceptor(
            OAuth2AuthorizedClientManager clientManager,
            String clientRegistrationId) {
        return (request, body, execution) -> {
            OAuth2AuthorizeRequest authorizeRequest = OAuth2AuthorizeRequest
                    .withClientRegistrationId(clientRegistrationId)
                    .principal("airports-routes-service")
                    .build();

            OAuth2AuthorizedClient client = clientManager.authorize(authorizeRequest);
            if (client == null || client.getAccessToken() == null) {
                throw new IllegalStateException(
                        "Failed to obtain OAuth2 access token for registration " + clientRegistrationId
                );
            }

            request.getHeaders().set(HttpHeaders.AUTHORIZATION, "Bearer " + client.getAccessToken().getTokenValue());
            return execution.execute(request, body);
        };
    }

    public RouteViewDTO findRouteOnPeers(String routeId) {
        boolean unavailablePeer = false;

        for (String peer : peers) {
            for (int attempt = 1; attempt <= 2; attempt++) {
                try {
                    RouteViewDTO route = restClient.get()
                            .uri(peer + "/api/routes/local/{id}", routeId)
                            .retrieve()
                            .onStatus(
                                    status -> status.value() == 404,
                                    (request, response) -> {
                                        throw new ResponseStatusException(HttpStatus.NOT_FOUND);
                                    }
                            )
                            .onStatus(
                                    HttpStatusCode::isError,
                                    (request, response) -> {
                                        throw new IllegalStateException(
                                                "Peer returned HTTP " + response.getStatusCode()
                                        );
                                    }
                            )
                            .body(RouteViewDTO.class);

                    if (route != null) {
                        log.info("Route {} found on peer {}", routeId, peer);
                        return route;
                    }
                    break;

                } catch (ResponseStatusException e) {
                    if (e.getStatusCode().value() == 404) {
                        break;
                    }
                    throw e;

                } catch (RestClientException | IllegalStateException e) {
                    unavailablePeer = true;
                    log.warn("Peer {} failed (attempt {}): {}", peer, attempt, e.getMessage());
                }
            }
        }

        if (unavailablePeer) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "One or more route peers are unavailable"
            );
        }

        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Route not found: " + routeId);
    }
}