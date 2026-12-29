package pt.isep.sidis.flightoperations.application.commands;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import pt.isep.sidis.flightoperations.application.dto.CreateScheduledFlightDTO;
import pt.isep.sidis.flightoperations.application.dto.ScheduledFlightViewDTO;
import pt.isep.sidis.flightoperations.saga.ScheduleFlightSagaOrchestrator;
import pt.isep.sidis.flightoperations.client.AirportsRoutesAvailability;

@Service
public class ScheduledFlightCommandHandler {
    private final ScheduleFlightSagaOrchestrator sagaOrchestrator;
    private final AirportsRoutesAvailability airportsRoutesAvailability;

    public ScheduledFlightCommandHandler(
            ScheduleFlightSagaOrchestrator sagaOrchestrator,
            AirportsRoutesAvailability airportsRoutesAvailability) {
        this.sagaOrchestrator = sagaOrchestrator;
        this.airportsRoutesAvailability = airportsRoutesAvailability;
    }

    @Transactional
    public ScheduledFlightViewDTO scheduleFlight(CreateScheduledFlightDTO dto) {
        return scheduleFlight(dto, "anonymous");
    }

    @Transactional
    public ScheduledFlightViewDTO scheduleFlight(CreateScheduledFlightDTO dto, String principal) {
        // Check before creating the flight, saga or outbox entry.
        airportsRoutesAvailability.requireAvailable();
        return sagaOrchestrator.start(dto, principal);
    }
}
