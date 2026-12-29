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
import org.springframework.web.client.RestClientException;

import pt.isep.sidis.flightoperations.application.dto.ScheduledFlightViewDTO;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@Component
public class FlightPeerClient {

    private final RestClient restClient;
    private final List<String> peers;

    public FlightPeerClient(
            @Value("${flight.peers:}") String peersConfig,
            @Value("${flight.peer.username:user}") String username,
            @Value("${flight.peer.password:}") String password,
            @Value("${sidis.security.peer-oauth-enabled:false}")
            boolean oauthEnabled,
            ObjectProvider<OAuth2AuthorizedClientManager> managerProvider,
            RestClient.Builder restClientBuilder) {

        SimpleClientHttpRequestFactory factory =
                new SimpleClientHttpRequestFactory();

        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(3));

        RestClient.Builder builder = RestClient.builder()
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

            for (int attempt = 1; attempt <= 2; attempt++) {

                try {

                    ScheduledFlightViewDTO[] result =
                            restClient.get()
                                    .uri(
                                            peer + "/api/scheduled-flights/local/aircraft/{registration}",
                                            registrationNumber
                                    )
                                    .retrieve()
                                    .onStatus(
                                            HttpStatusCode::isError,
                                            (request, response) -> {

                                                throw new IllegalStateException(
                                                        "Peer returned HTTP "
                                                                + response.getStatusCode()
                                                );
                                            }
                                    )
                                    .body(ScheduledFlightViewDTO[].class);

                    System.out.println(
                            "Peer " + peer
                                    + " responded successfully. Flights: "
                                    + (result == null ? 0 : result.length)
                    );

                    if (result != null && result.length > 0) {

                        return List.of(result);
                    }

                    break;

                } catch (RestClientException | IllegalStateException ex) {

                    System.err.println(
                            "Peer " + peer
                                    + " failed (attempt "
                                    + attempt + "): "
                                    + ex.getMessage()
                    );
                }
            }
        }

        return List.of();
    }
}