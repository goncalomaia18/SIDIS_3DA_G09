
package pt.isep.sidis.flightoperations.application.queries;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import pt.isep.sidis.flightoperations.application.dto.RouteUtilizationDTO;
import pt.isep.sidis.flightoperations.application.dto.ScheduledFlightViewDTO;
import pt.isep.sidis.flightoperations.client.FlightPeerClient;
import pt.isep.sidis.flightoperations.readmodel.ScheduledFlightReadModel;
import pt.isep.sidis.flightoperations.repositories.ScheduledFlightReadRepository;
import pt.isep.sidis.flightoperations.repositories.ScheduledFlightRepository;

import java.util.List;

@Service
public class ScheduledFlightQueryHandler {

    private final ScheduledFlightReadRepository readRepository;
    private final FlightPeerClient flightPeerClient;
    private final ScheduledFlightRepository writeRepository;

    public ScheduledFlightQueryHandler(
            ScheduledFlightReadRepository readRepository,
            FlightPeerClient flightPeerClient,
            ScheduledFlightRepository writeRepository) {

        this.readRepository = readRepository;
        this.flightPeerClient = flightPeerClient;
        this.writeRepository = writeRepository;
    }

    @Transactional(readOnly = true)
    public List<ScheduledFlightViewDTO> getLocalFlightsByAircraft(
            String registrationNumber) {

        return readRepository
                .findByAircraftRegistrationNumber(
                        registrationNumber.trim().toUpperCase())
                .stream()
                .map(this::toViewDTO)
                .toList();
    }

    public List<ScheduledFlightViewDTO> getScheduledFlightsByAircraft(
            String registrationNumber) {

        List<ScheduledFlightViewDTO> localFlights =
                getLocalFlightsByAircraft(registrationNumber);

        if (!localFlights.isEmpty()) {
            return localFlights;
        }

        List<ScheduledFlightViewDTO> peerFlights =
                flightPeerClient.findFlightsOnPeers(
                        registrationNumber.trim().toUpperCase());
        if (!peerFlights.isEmpty()) {
            return peerFlights;
        }

        // Query-side graceful degradation: use the write model if read peers fail.
        return getFlightsFromWriteModel(registrationNumber);
    }

    /**
     * Persistent local CQRS projection (with local write-model fallback).
     * No additional remote calls are needed while Airports & Routes is down.
     */
    public List<ScheduledFlightViewDTO> getCachedFlightsByAircraft(String registrationNumber) {
        List<ScheduledFlightViewDTO> local = getLocalFlightsByAircraft(registrationNumber);
        return local.isEmpty() ? getFlightsFromWriteModel(registrationNumber) : local;
    }

    private List<ScheduledFlightViewDTO> getFlightsFromWriteModel(String registrationNumber) {
        return writeRepository
                .findByAircraftRegistrationNumber(
                        registrationNumber.trim().toUpperCase())
                .stream()
                .map(flight -> new ScheduledFlightViewDTO(
                        flight.getFlightUuid(),
                        flight.getRouteId(),
                        flight.getAircraftRegistrationNumber(),
                        flight.getScheduledDateTime().toString(),
                        flight.getStatus().name()))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<RouteUtilizationDTO> getRouteUtilizationReport() {

        return readRepository
                .countFlightsGroupedByRoute()
                .stream()
                .map(result -> new RouteUtilizationDTO(
                        (String) result[0],
                        ((Number) result[1]).longValue()
                ))
                .toList();
    }

    private ScheduledFlightViewDTO toViewDTO(
            ScheduledFlightReadModel flight) {

        return new ScheduledFlightViewDTO(
                flight.getId(),
                flight.getRouteId(),
                flight.getAircraftRegistrationNumber(),
                flight.getScheduledDateTime().toString(),
                flight.getStatus()
        );
    }
}
