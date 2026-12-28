package pt.isep.sidis.flightoperations.application.commands;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import pt.isep.sidis.flightoperations.application.dto.CreateScheduledFlightDTO;
import pt.isep.sidis.flightoperations.application.dto.ScheduledFlightViewDTO;
import pt.isep.sidis.flightoperations.saga.ScheduleFlightSagaOrchestrator;

@Service
public class ScheduledFlightCommandHandler {
    private final ScheduleFlightSagaOrchestrator sagaOrchestrator;

    public ScheduledFlightCommandHandler(
            ScheduleFlightSagaOrchestrator sagaOrchestrator) {
        this.sagaOrchestrator = sagaOrchestrator;
    }

    @Transactional
    public ScheduledFlightViewDTO scheduleFlight(CreateScheduledFlightDTO dto) {
        return sagaOrchestrator.start(dto, "anonymous");
    }

    @Transactional
    public ScheduledFlightViewDTO scheduleFlight(CreateScheduledFlightDTO dto, String principal) {
        return sagaOrchestrator.start(dto, principal);
    }
}
