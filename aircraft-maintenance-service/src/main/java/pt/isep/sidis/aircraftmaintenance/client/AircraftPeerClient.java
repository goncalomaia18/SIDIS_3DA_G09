
package pt.isep.sidis.aircraftmaintenance.client;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import pt.isep.sidis.aircraftmaintenance.application.dto.AircraftViewDTO;
import pt.isep.sidis.aircraftmaintenance.resilience.ExternalCallResilience;

import java.util.Arrays;
import java.util.List;

@Component
public class AircraftPeerClient {

    private final RestClient restClient;
    private final ExternalCallResilience resilience;
    private final List<String> peers;

    public AircraftPeerClient(
            @Value("${aircraft.maintenance.peers:}") String peersConfig,
            @Value("${spring.security.user.name:user}") String username,
            @Value("${spring.security.user.password:Sidis123!}") String password,
            RestClient.Builder restClientBuilder,
            ExternalCallResilience resilience) {

        this.peers = Arrays.stream(peersConfig.split(","))
                .map(String::trim)
                .filter(peer -> !peer.isEmpty())
                .map(peer -> peer.replaceAll("/+$", ""))
                .toList();

        SimpleClientHttpRequestFactory factory =
                new SimpleClientHttpRequestFactory();

        this.resilience = resilience;
        factory.setConnectTimeout(resilience.timeout());
        factory.setReadTimeout(resilience.timeout());

        this.restClient = restClientBuilder
                .requestFactory(factory)
                .defaultHeaders(headers ->
                        headers.setBasicAuth(username, password))
                .build();
    }

    public AircraftViewDTO findAircraftOnPeers(
            String registrationNumber) {

        boolean unavailablePeer = false;

        for (int i = 0; i < peers.size(); i++) {
            String peer = peers.get(i);
            try {
                AircraftViewDTO aircraft = resilience.execute("aircraft-peer-" + i, () -> {
                    AircraftViewDTO result = restClient.get()
                            .uri(peer + "/api/aircraft-models/instances/local/{registrationNumber}", registrationNumber)
                            .retrieve()
                            .onStatus(status -> status.value() == 404, (request, response) -> {
                                throw new PeerNotFoundException();
                            })
                            .body(AircraftViewDTO.class);
                    if (result == null) {
                        throw new IllegalStateException("Aircraft peer returned an empty response");
                    }
                    return result;
                });
                return aircraft;
            } catch (PeerNotFoundException notFound) {
                // A missing aircraft is a business outcome, not a failed remote dependency.
                // Search the next configured peer without retrying this 404.
            } catch (RuntimeException error) {
                unavailablePeer = true;
                System.err.println("Aircraft peer " + peer + " unavailable: " + error.getMessage());
            }
        }

        if (unavailablePeer) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Unable to complete aircraft lookup: peer unavailable");
        }
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Aircraft not found: " + registrationNumber);
    }

    private static class PeerNotFoundException extends IllegalArgumentException {
    }
}
