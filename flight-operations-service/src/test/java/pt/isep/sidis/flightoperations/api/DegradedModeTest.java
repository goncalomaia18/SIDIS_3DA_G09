package pt.isep.sidis.flightoperations.api;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import pt.isep.sidis.flightoperations.application.commands.ScheduledFlightCommandHandler;
import pt.isep.sidis.flightoperations.application.dto.CreateScheduledFlightDTO;
import pt.isep.sidis.flightoperations.application.dto.RouteUtilizationDTO;
import pt.isep.sidis.flightoperations.application.queries.ScheduledFlightQueryHandler;
import pt.isep.sidis.flightoperations.client.AirportsRoutesAvailability;
import pt.isep.sidis.flightoperations.client.FlightPeerClient;
import pt.isep.sidis.flightoperations.readmodel.ScheduledFlightReadModel;
import pt.isep.sidis.flightoperations.repositories.ScheduledFlightReadRepository;
import pt.isep.sidis.flightoperations.repositories.ScheduledFlightRepository;
import pt.isep.sidis.flightoperations.saga.ScheduleFlightSagaOrchestrator;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DegradedModeTest {
    private final CreateScheduledFlightDTO request =
            new CreateScheduledFlightDTO("RT-LISJFK", "CS-BOA", "2027-03-11T14:00");

    @Test
    void unavailableRoutesRejectNewSchedulingBeforeStartingSaga() {
        var guard = mock(AirportsRoutesAvailability.class);
        var orchestrator = mock(ScheduleFlightSagaOrchestrator.class);
        doThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE))
                .when(guard).requireAvailable();
        var handler = new ScheduledFlightCommandHandler(orchestrator, guard);

        var error = assertThrows(ResponseStatusException.class,
                () -> handler.scheduleFlight(request, "planner"));
        assertEquals(503, error.getStatusCode().value());
        verifyNoInteractions(orchestrator);
    }

    @Test
    void healthyRoutesAllowSagaToStart() {
        var guard = mock(AirportsRoutesAvailability.class);
        var orchestrator = mock(ScheduleFlightSagaOrchestrator.class);
        var handler = new ScheduledFlightCommandHandler(orchestrator, guard);

        handler.scheduleFlight(request, "planner");

        var ordered = inOrder(guard, orchestrator);
        ordered.verify(guard).requireAvailable();
        ordered.verify(orchestrator).start(request, "planner");
    }

    @Test
    void degradedQueriesUseOnlyLocalPersistedData() {
        var read = mock(ScheduledFlightReadRepository.class);
        var write = mock(ScheduledFlightRepository.class);
        var peer = mock(FlightPeerClient.class);
        var id = UUID.randomUUID();
        when(read.findByAircraftRegistrationNumber("CS-BOA"))
                .thenReturn(List.of(new ScheduledFlightReadModel(id, "RT-LISJFK", "CS-BOA",
                        LocalDateTime.parse("2027-03-11T14:00"), "SCHEDULED")));
        var query = new ScheduledFlightQueryHandler(read, peer, write);

        var flights = query.getCachedFlightsByAircraft("CS-BOA");

        assertEquals(1, flights.size());
        assertEquals(id, flights.get(0).id());
        assertEquals("SCHEDULED", flights.get(0).status());
        verifyNoInteractions(peer, write);
    }

    @Test
    void degradedEmptyQueryDoesNotContactPeers() {
        var read = mock(ScheduledFlightReadRepository.class);
        var write = mock(ScheduledFlightRepository.class);
        var peer = mock(FlightPeerClient.class);
        when(read.findByAircraftRegistrationNumber("CS-BOA")).thenReturn(List.of());
        when(write.findByAircraftRegistrationNumber("CS-BOA")).thenReturn(List.of());

        var query = new ScheduledFlightQueryHandler(read, peer, write);
        assertTrue(query.getCachedFlightsByAircraft("CS-BOA").isEmpty());
        verify(write).findByAircraftRegistrationNumber("CS-BOA");
        verifyNoInteractions(peer);
    }

    @Test
    void degradedAircraftQueryReturnsStaleHeadersAndUsesCache() {
        var guard = mock(AirportsRoutesAvailability.class);
        var query = mock(ScheduledFlightQueryHandler.class);
        when(guard.isAvailable()).thenReturn(false);
        when(query.getCachedFlightsByAircraft("CS-BOA")).thenReturn(List.of());
        var controller = new ScheduledFlightController(
                mock(ScheduledFlightCommandHandler.class), query, guard);

        var response = controller.getFlightsByAircraft("CS-BOA");

        assertEquals(204, response.getStatusCode().value());
        assertEquals("true", response.getHeaders().getFirst("X-Data-Stale"));
        assertEquals("false", response.getHeaders().getFirst("X-Airports-Routes-Available"));
        assertEquals("local-persisted-data", response.getHeaders().getFirst("X-Data-Source"));
        verify(query).getCachedFlightsByAircraft("CS-BOA");
        verify(query, never()).getScheduledFlightsByAircraft(anyString());
    }

    @Test
    void routeUtilizationReportRemainsAvailableAndIndicatesDegradedMode() {
        var guard = mock(AirportsRoutesAvailability.class);
        var query = mock(ScheduledFlightQueryHandler.class);
        when(guard.isAvailable()).thenReturn(false, true);
        var report = List.of(new RouteUtilizationDTO("RT-LISJFK", 2L));
        when(query.getRouteUtilizationReport()).thenReturn(report);
        var controller = new ScheduledFlightController(
                mock(ScheduledFlightCommandHandler.class), query, guard);

        var degraded = controller.getRouteUtilizationReport();
        assertEquals(200, degraded.getStatusCode().value());
        assertEquals(report, degraded.getBody());
        assertEquals("true", degraded.getHeaders().getFirst("X-Data-Stale"));

        var healthy = controller.getRouteUtilizationReport();
        assertEquals("false", healthy.getHeaders().getFirst("X-Data-Stale"));
    }

    @Test
    void dependencyFailureRetainsHttp503() {
        var result = new ScheduledFlightErrorHandler().handle(
                new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Unavailable"));
        assertEquals(503, result.getStatusCode().value());
        assertNotNull(result.getBody());
        assertEquals(503, result.getBody().getStatus());
    }
}
