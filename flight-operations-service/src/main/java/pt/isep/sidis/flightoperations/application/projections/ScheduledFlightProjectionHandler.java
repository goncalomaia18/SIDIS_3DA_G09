package pt.isep.sidis.flightoperations.application.projections;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import pt.isep.sidis.flightoperations.events.ScheduledFlightCreatedEvent;
import pt.isep.sidis.flightoperations.events.ScheduledFlightProjectionEvent;
import pt.isep.sidis.flightoperations.readmodel.ScheduledFlightReadModel;
import pt.isep.sidis.flightoperations.repositories.ScheduledFlightReadRepository;

@Component
public class ScheduledFlightProjectionHandler {

    private static final Logger logger =
            LoggerFactory.getLogger(
                    ScheduledFlightProjectionHandler.class);

    private final ScheduledFlightReadRepository readRepository;

    public ScheduledFlightProjectionHandler(
            ScheduledFlightReadRepository readRepository) {

        this.readRepository = readRepository;
    }

    // Existing Assignment 2 event.
    @TransactionalEventListener(
            phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onScheduledFlightCreated(
            ScheduledFlightCreatedEvent event) {

        ScheduledFlightReadModel readModel =
                new ScheduledFlightReadModel(
                        event.flightId(),
                        event.routeId(),
                        event.registrationNumber(),
                        event.scheduledDateTime(),
                        event.status());

        readRepository.save(readModel);

        logger.info(
                "CQRS - READ MODEL UPDATED: {}",
                event.flightId());
    }

    // Assignment 3 Saga projection event.
    @TransactionalEventListener(
            phase = TransactionPhase.BEFORE_COMMIT)
    @Transactional(propagation = Propagation.MANDATORY)
    public void onScheduledFlightProjection(
            ScheduledFlightProjectionEvent event) {

        ScheduledFlightReadModel readModel =
                new ScheduledFlightReadModel(
                        event.flightId(),
                        event.routeId(),
                        event.registrationNumber(),
                        event.scheduledDateTime(),
                        event.status());

        readRepository.save(readModel);

        logger.info(
                "CQRS - FLIGHT PROJECTED: {} - STATUS: {}",
                event.flightId(),
                event.status());
    }
}