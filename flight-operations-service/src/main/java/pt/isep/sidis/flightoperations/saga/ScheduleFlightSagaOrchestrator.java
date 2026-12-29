package pt.isep.sidis.flightoperations.saga;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.context.ApplicationEventPublisher;

import pt.isep.sidis.flightoperations.events.ScheduledFlightProjectionEvent;
import pt.isep.sidis.flightoperations.client.AircraftClient;
import pt.isep.sidis.flightoperations.application.dto.AircraftResponseDTO;
import pt.isep.sidis.flightoperations.application.dto.CreateScheduledFlightDTO;
import pt.isep.sidis.flightoperations.application.dto.ScheduledFlightViewDTO;
import pt.isep.sidis.flightoperations.domain.FlightStatus;
import pt.isep.sidis.flightoperations.domain.ScheduledFlight;
import pt.isep.sidis.flightoperations.repositories.ScheduledFlightRepository;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

@Service
public class ScheduleFlightSagaOrchestrator {

    private final ScheduledFlightRepository flightRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final SagaInstanceRepository sagaRepository;
    private final SagaOutboxRepository outboxRepository;
    private final ObjectMapper objectMapper;
    private final AircraftClient aircraftClient;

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
            ApplicationEventPublisher eventPublisher,
            AircraftClient aircraftClient) {

        this.flightRepository = flightRepository;
        this.sagaRepository = sagaRepository;
        this.outboxRepository = outboxRepository;
        this.objectMapper = objectMapper;
        this.eventPublisher = eventPublisher;
        this.aircraftClient = aircraftClient;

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

        if (!dateTime.isAfter(LocalDateTime.now(ZoneOffset.UTC))) {
            throw new IllegalArgumentException(
                    "Scheduled flight date must be in the future.");
        }

        String registration =
                dto.registrationNumber().trim().toUpperCase();

        String routeId = dto.routeId().trim();

        // T2 validates the actual aircraft model, not its registration number.
        AircraftResponseDTO aircraft = aircraftClient
                .getAircraftByRegistrationNumber(registration);
        if (aircraft == null || aircraft.modelName() == null || aircraft.modelName().isBlank()) {
            throw new IllegalStateException("Aircraft model unavailable for slot validation");
        }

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

        saga.setTraceContext(SagaTraceContext.capture());
        saga.waitingT2();

        saga = sagaRepository.saveAndFlush(saga);

        enqueue(saga, SagaMessages.T2_RESERVE,
                new SagaMessages.ReserveSlotCommand(
                        SagaMessages.commandId(saga.getSagaUuid(), SagaMessages.T2_RESERVE),
                        saga.getSagaUuid(),
                        saga.getFlightUuid(),
                        saga.getRouteId(),
                        aircraft.modelName(),
                        dateTime.toInstant(ZoneOffset.UTC)));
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

        // T2 has reserved a slot: only start T3 when its reply contains a valid duration.
        Integer duration = response.estimatedFlightTime();
        if (duration == null || duration <= 0) {
            saga.t3Rejected();
            enqueueSlotRelease(saga, "T2 returned no valid flight duration");
            return;
        }

        // The API's offset-free timestamps are interpreted as UTC. T3 enforces
        // the G09 turnaround itself; the interval here is just the flight.
        Instant departure = saga.getScheduledDateTime().toInstant(ZoneOffset.UTC);

        enqueue(saga, SagaMessages.T3_RESERVE,
                new SagaMessages.ReserveAircraftCommand(
                        SagaMessages.commandId(saga.getSagaUuid(), SagaMessages.T3_RESERVE),
                        saga.getSagaUuid(),
                        saga.getSagaUuid().toString(),
                        saga.getFlightUuid(),
                        saga.getAircraftRegistrationNumber(),
                        departure,
                        departure.plus(duration, ChronoUnit.MINUTES),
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

            enqueueSlotRelease(saga, response.reason() == null
                    ? "T3 rejected reservation" : response.reason());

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

        SagaInstance saga = sagaRepository
                .findBySagaUuid(response.sagaId())
                .orElseThrow(() ->
                        new IllegalArgumentException("Unknown saga"));

        if (("T2".equals(response.transaction()) || "T2_RELEASE".equals(response.transaction()))
                && !saga.getFlightUuid().equals(response.flightId())) {
            throw new IllegalArgumentException("T2 response flightId does not match saga");
        }
        if ("T3".equals(response.transaction())
                && (!saga.getSagaUuid().toString().equals(response.reservationId())
                || !saga.getAircraftRegistrationNumber().equalsIgnoreCase(response.registrationNumber()))) {
            throw new IllegalArgumentException("T3 response reservation or aircraft does not match saga");
        }
        return saga;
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

    private void enqueueSlotRelease(SagaInstance saga, String reason) {
        enqueue(saga, SagaMessages.T2_COMPENSATE,
                new SagaMessages.ReleaseSlotCommand(
                        SagaMessages.commandId(saga.getSagaUuid(), SagaMessages.T2_COMPENSATE),
                        saga.getSagaUuid(), saga.getFlightUuid(), reason));
    }

    private void enqueue(
            SagaInstance saga,
            String routingKey,
            Object payload) {

        try {

            SagaOutbox entry = new SagaOutbox(
                    saga.getSagaUuid(),
                    routingKey,
                    objectMapper.writer()
                            .without(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                            .writeValueAsString(payload));
            entry.setTraceContext(SagaTraceContext.forSaga(saga.traceContext()));
            outboxRepository.save(entry);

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