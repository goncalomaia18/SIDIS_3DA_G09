package pt.isep.sidis.flightoperations.saga;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.context.ApplicationEventPublisher;

import pt.isep.sidis.flightoperations.events.ScheduledFlightProjectionEvent;
import pt.isep.sidis.flightoperations.application.dto.CreateScheduledFlightDTO;
import pt.isep.sidis.flightoperations.application.dto.ScheduledFlightViewDTO;
import pt.isep.sidis.flightoperations.domain.FlightStatus;
import pt.isep.sidis.flightoperations.domain.ScheduledFlight;
import pt.isep.sidis.flightoperations.repositories.ScheduledFlightRepository;

import java.time.Duration;
import java.time.LocalDateTime;

@Service
public class ScheduleFlightSagaOrchestrator {

    private final ScheduledFlightRepository flightRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final SagaInstanceRepository sagaRepository;
    private final SagaOutboxRepository outboxRepository;
    private final ObjectMapper objectMapper;

    private final Counter sagaStarted;
    private final Counter sagaCompleted;
    private final Counter sagaCompensated;
    private final Timer sagaDuration;

    public ScheduleFlightSagaOrchestrator(
            ScheduledFlightRepository flightRepository,
            SagaInstanceRepository sagaRepository,
            SagaOutboxRepository outboxRepository,
            ObjectMapper objectMapper,
            MeterRegistry meterRegistry,
            ApplicationEventPublisher eventPublisher) {

        this.flightRepository = flightRepository;
        this.sagaRepository = sagaRepository;
        this.outboxRepository = outboxRepository;
        this.objectMapper = objectMapper;
        this.eventPublisher = eventPublisher;

        this.sagaStarted =
                meterRegistry.counter("sidis.saga.started");

        this.sagaCompleted =
                meterRegistry.counter("sidis.saga.completed");

        this.sagaCompensated =
                meterRegistry.counter("sidis.saga.compensated");

        this.sagaDuration =
                meterRegistry.timer("sidis.saga.duration");
    }

    @Transactional
    public ScheduledFlightViewDTO start(
            CreateScheduledFlightDTO dto,
            String principal) {

        LocalDateTime dateTime =
                LocalDateTime.parse(dto.scheduledDateTime());

        if (!dateTime.isAfter(LocalDateTime.now())) {
            throw new IllegalArgumentException(
                    "Scheduled flight date must be in the future.");
        }

        String registration =
                dto.registrationNumber().trim().toUpperCase();

        String routeId = dto.routeId().trim();

        ScheduledFlight flight = flightRepository.saveAndFlush(
                new ScheduledFlight(
                        routeId,
                        registration,
                        dateTime));

        SagaInstance saga = new SagaInstance(
                flight.getFlightUuid(),
                routeId,
                registration,
                dateTime,
                principal);

        saga.waitingT2();

        saga = sagaRepository.saveAndFlush(saga);

        enqueue(saga, "saga.t2.reserve-slot",
                new SagaMessages.ReserveSlotCommand(
                        saga.getSagaUuid(),
                        saga.getFlightUuid(),
                        saga.getRouteId(),
                        dateTime,
                        saga.getPrincipal()));
        publishProjection(flight);
        sagaStarted.increment();

        return toView(flight);
    }

    @Transactional
    public void handleT2(
            SagaMessages.TransactionResponse response) {

        SagaInstance saga = getResponseSaga(response);

        if (!"T2".equalsIgnoreCase(response.transaction()) ||
                saga.getStatus() != SagaStatus.WAITING_T2) {
            return;
        }

        if (!saga.markProcessed(response.messageId())) {
            return;
        }

        if (!response.accepted()) {

            saga.t2Rejected();

            // No slot was reserved: only compensate T1.
            compensateT1(saga);

            return;
        }

        saga.t2Accepted();

        enqueue(saga, "saga.t3.reserve-aircraft",
                new SagaMessages.ReserveAircraftCommand(
                        saga.getSagaUuid(),
                        saga.getFlightUuid(),
                        saga.getAircraftRegistrationNumber(),
                        saga.getScheduledDateTime(),
                        saga.getPrincipal()));
    }

    @Transactional
    public void handleT3(
            SagaMessages.TransactionResponse response) {

        SagaInstance saga = getResponseSaga(response);

        if (!"T3".equalsIgnoreCase(response.transaction()) ||
                saga.getStatus() != SagaStatus.WAITING_T3) {
            return;
        }

        if (!saga.markProcessed(response.messageId())) {
            return;
        }

        if (!response.accepted()) {

            saga.t3Rejected();

            enqueue(saga, "saga.t2.release-slot",
                    new SagaMessages.ReleaseSlotCommand(
                            saga.getSagaUuid(),
                            saga.getFlightUuid(),
                            saga.getRouteId(),
                            saga.getPrincipal()));

            // Wait for confirmation before compensating T1.
            return;
        }

        saga.t3Accepted();

        ScheduledFlight flight = flightRepository
                .findByFlightUuid(saga.getFlightUuid())
                .orElseThrow(() ->
                        new IllegalStateException(
                                "Pending flight not found"));

        flight.updateStatus(FlightStatus.SCHEDULED);

        flightRepository.save(flight);

        publishProjection(flight);

        sagaCompleted.increment();

        sagaDuration.record(
                Duration.between(
                        saga.getCreatedAt(),
                        LocalDateTime.now()));
    }

    @Transactional
    public void handleT2Release(
            SagaMessages.TransactionResponse response) {

        SagaInstance saga = getResponseSaga(response);

        if (!"T2_RELEASE".equalsIgnoreCase(
                response.transaction()) ||
                saga.getStatus() != SagaStatus.COMPENSATING_T2) {
            return;
        }

        if (!saga.markProcessed(response.messageId())) {
            return;
        }

        if (!response.accepted()) {

            saga.compensationFailed(response.reason());

            return;
        }

        // Slot release was confirmed.
        saga.t2Released();

        compensateT1(saga);
    }

    private SagaInstance getResponseSaga(
            SagaMessages.TransactionResponse response) {

        if (response == null || response.sagaId() == null) {
            throw new IllegalArgumentException(
                    "Saga response must contain sagaId");
        }

        return sagaRepository
                .findBySagaUuid(response.sagaId())
                .orElseThrow(() ->
                        new IllegalArgumentException("Unknown saga"));
    }

    private void compensateT1(SagaInstance saga) {

        ScheduledFlight flight = flightRepository
                .findByFlightUuid(saga.getFlightUuid())
                .orElseThrow(() ->
                        new IllegalStateException(
                                "Pending flight not found"));

        flight.updateStatus(FlightStatus.CANCELLED);

        flightRepository.save(flight);

        publishProjection(flight);

        saga.compensated();

        sagaCompensated.increment();

        sagaDuration.record(
                Duration.between(
                        saga.getCreatedAt(),
                        LocalDateTime.now()));
    }

    private void enqueue(
            SagaInstance saga,
            String routingKey,
            Object payload) {

        try {

            outboxRepository.save(new SagaOutbox(
                    saga.getSagaUuid(),
                    routingKey,
                    objectMapper.writeValueAsString(payload)));

        } catch (Exception exception) {

            throw new IllegalStateException(
                    "Could not persist saga command",
                    exception);
        }
    }

    private ScheduledFlightViewDTO toView(
            ScheduledFlight flight) {

        return new ScheduledFlightViewDTO(
                flight.getFlightUuid(),
                flight.getRouteId(),
                flight.getAircraftRegistrationNumber(),
                flight.getScheduledDateTime().toString(),
                flight.getStatus().name());
    }
    private void publishProjection(ScheduledFlight flight) {

        eventPublisher.publishEvent(
                new ScheduledFlightProjectionEvent(
                        flight.getFlightUuid(),
                        flight.getRouteId(),
                        flight.getAircraftRegistrationNumber(),
                        flight.getScheduledDateTime(),
                        flight.getStatus().name()));
    }
}