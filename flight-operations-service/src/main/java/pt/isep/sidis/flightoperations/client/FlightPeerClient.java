package pt.isep.sidis.flightoperations.client;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import pt.isep.sidis.flightoperations.resilience.ExternalCallResilience;
import pt.isep.sidis.flightoperations.application.dto.ScheduledFlightViewDTO;

import java.util.ArrayList;
import java.util.List;

@Component
public class FlightPeerClient {

    private final RestClient restClient;
    private final ExternalCallResilience resilience;
    private final List<String> peers;

    public FlightPeerClient(
            @Value("${flight.peers:}") String peersConfig,
            @Value("${flight.peer.username:user}") String username,
            @Value("${flight.peer.password:}") String password,
            @Value("${sidis.security.peer-oauth-enabled:false}")
            boolean oauthEnabled,
            ObjectProvider<OAuth2AuthorizedClientManager> managerProvider,
            RestClient.Builder restClientBuilder,
            ExternalCallResilience resilience) {

        SimpleClientHttpRequestFactory factory =
                new SimpleClientHttpRequestFactory();

        this.resilience = resilience;
        factory.setConnectTimeout(resilience.timeout());
        factory.setReadTimeout(resilience.timeout());

        RestClient.Builder builder = restClientBuilder
                .requestFactory(factory);

        if (oauthEnabled) {

            OAuth2AuthorizedClientManager manager =
                    managerProvider.getObject();

            builder.requestInterceptor((request, body, execution) -> {

                OAuth2AuthorizeRequest authorizeRequest =
                        OAuth2AuthorizeRequest
                                .withClientRegistrationId("flight-peer")
                                .principal("flight-operations-service")
                                .build();

                OAuth2AuthorizedClient client;

                try {

                    client = manager.authorize(authorizeRequest);

                } catch (RuntimeException exception) {

                    throw new IllegalStateException(
                            "Could not obtain Flight Operations access token",
                            exception
                    );
                }

                if (client == null || client.getAccessToken() == null) {

                    throw new IllegalStateException(
                            "OAuth2 access token unavailable"
                    );
                }

                request.getHeaders().setBearerAuth(
                        client.getAccessToken().getTokenValue()
                );

                return execution.execute(request, body);
            });

        } else {

            builder.defaultHeaders(headers ->
                    headers.setBasicAuth(username, password));
        }

        this.restClient = builder.build();

        this.peers = new ArrayList<>();

        if (peersConfig != null && !peersConfig.isBlank()) {

            for (String peer : peersConfig.split(",")) {

                if (!peer.isBlank()) {

                    this.peers.add(
                            peer.trim().replaceAll("/+$", "")
                    );
                }
            }
        }
    }

    public List<ScheduledFlightViewDTO> findFlightsOnPeers(
            String registrationNumber) {

        for (String peer : peers) {
            try {
                ScheduledFlightViewDTO[] result = resilience.execute("flight-peer", () ->
                        restClient.get()
                                .uri(peer + "/api/scheduled-flights/local/aircraft/{registration}", registrationNumber)
                                .retrieve()
                                .onStatus(HttpStatusCode::isError, (request, response) -> {
                                    throw new IllegalStateException("Peer returned HTTP " + response.getStatusCode());
                                })
                                .body(ScheduledFlightViewDTO[].class));
                if (result != null && result.length > 0) {
                    return List.of(result);
                }
            } catch (RuntimeException error) {
                // Preserve query-side fallback to the local write model.
                System.err.println("Peer " + peer + " unavailable: " + error.getMessage());
            }
        }
        return List.of();
    }
}
