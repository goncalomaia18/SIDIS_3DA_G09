package pt.isep.sidis.flightoperations.saga;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import pt.isep.sidis.flightoperations.client.AircraftClient;
import pt.isep.sidis.flightoperations.application.dto.AircraftResponseDTO;
import pt.isep.sidis.flightoperations.application.dto.CreateScheduledFlightDTO;
import pt.isep.sidis.flightoperations.domain.FlightStatus;
import pt.isep.sidis.flightoperations.domain.ScheduledFlight;
import pt.isep.sidis.flightoperations.repositories.ScheduledFlightRepository;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ScheduleFlightSagaOrchestratorTest {

    private ScheduledFlightRepository flightRepository;
    private SagaInstanceRepository sagaRepository;
    private SagaOutboxRepository outboxRepository;

    private ScheduleFlightSagaOrchestrator orchestrator;

    private SagaInstance saga;
    private ScheduledFlight flight;
    private ObjectMapper objectMapper;
    private AircraftClient aircraftClient;

    @BeforeEach
    void setUp() {

        flightRepository = mock(
                ScheduledFlightRepository.class);

        sagaRepository = mock(
                SagaInstanceRepository.class);

        outboxRepository = mock(
                SagaOutboxRepository.class);

        objectMapper = new ObjectMapper();
        objectMapper.registerModule(new JavaTimeModule());
        aircraftClient = mock(AircraftClient.class);

        orchestrator = new ScheduleFlightSagaOrchestrator(
                flightRepository,
                sagaRepository,
                outboxRepository,
                objectMapper,
                new SimpleMeterRegistry(),
                mock(ApplicationEventPublisher.class),
                aircraftClient);

        UUID flightId = UUID.randomUUID();

        saga = new SagaInstance(
                flightId,
                "RT-OPOLIS",
                "CS-TPA",
                LocalDateTime.now().plusDays(1),
                "raul");

        saga.waitingT2();

        flight = mock(ScheduledFlight.class);

        AtomicReference<FlightStatus> currentStatus =
                new AtomicReference<>(FlightStatus.PENDING);

        when(flight.getStatus())
                .thenAnswer(invocation -> currentStatus.get());

        doAnswer(invocation -> {

            FlightStatus newStatus =
                    invocation.getArgument(0);

            currentStatus.set(newStatus);

            return null;

        }).when(flight).updateStatus(any(FlightStatus.class));

        when(flight.getPk()).thenReturn(1L);

        when(flight.getFlightUuid()).thenReturn(flightId);

        when(flight.getRouteId()).thenReturn("RT-OPOLIS");

        when(flight.getAircraftRegistrationNumber())
                .thenReturn("CS-TPA");

        when(flight.getScheduledDateTime())
                .thenReturn(saga.getScheduledDateTime());

        when(sagaRepository.findBySagaUuid(
                saga.getSagaUuid()))
                .thenReturn(Optional.of(saga));

        when(flightRepository.findByFlightUuid(flightId))
                .thenReturn(Optional.of(flight));
    }

    @Test
    void startPublishesT2WireContractWithActualAircraftModel() throws Exception {
        LocalDateTime departure = LocalDateTime.now(java.time.ZoneOffset.UTC).plusDays(2);
        when(aircraftClient.getAircraftByRegistrationNumber("CS-TPA"))
                .thenReturn(new AircraftResponseDTO("CS-TPA", "A320neo", null,
                        180, "ACTIVE", null, null, null));
        when(flightRepository.saveAndFlush(any(ScheduledFlight.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(sagaRepository.saveAndFlush(any(SagaInstance.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        var result = orchestrator.start(new CreateScheduledFlightDTO(
                "RT-OPOLIS", "CS-TPA", departure.toString()), "raul");
        assertEquals("PENDING", result.status());

        ArgumentCaptor<SagaOutbox> captor = ArgumentCaptor.forClass(SagaOutbox.class);
        verify(outboxRepository).save(captor.capture());
        var entry = captor.getValue();
        var body = objectMapper.readTree(entry.getPayload());
        assertEquals(SagaMessages.T2_RESERVE, entry.getRoutingKey());
        assertEquals("A320neo", body.get("aircraftModelOrCategory").asText());
        assertEquals(departure.toInstant(java.time.ZoneOffset.UTC),
                java.time.Instant.parse(body.get("departureTime").asText()));
        assertEquals(SagaMessages.commandId(entry.getSagaUuid(), SagaMessages.T2_RESERVE).toString(),
                body.get("messageId").asText());
    }

    @Test
    void missingFlightDurationCompensatesSlotWithoutStartingT3() {
        var response = new SagaMessages.TransactionResponse(saga.getSagaUuid(), "t2-missing-duration",
                "T2", true, null, null, saga.getFlightUuid(), null, null);
        orchestrator.handleT2(response);
        assertEquals(SagaStatus.COMPENSATING_T2, saga.getStatus());
        ArgumentCaptor<SagaOutbox> captor = ArgumentCaptor.forClass(SagaOutbox.class);
        verify(outboxRepository).save(captor.capture());
        assertEquals(SagaMessages.T2_COMPENSATE, captor.getValue().getRoutingKey());
    }

    @Test
    void f4_duplicate_and_out_of_order_responses()
            throws Exception {

        // T3 arrives before T2.
        orchestrator.handleT3(response("T3", true));

        assertEquals(
                SagaStatus.WAITING_T2,
                saga.getStatus());

        assertFalse(
                saga.hasProcessed(
                        saga.getSagaUuid() + ":T3"));

        // T2 arrives twice.
        orchestrator.handleT2(response("T2", true));
        orchestrator.handleT2(response("T2", true));

        assertEquals(
                SagaStatus.WAITING_T3,
                saga.getStatus());

        // T3 arrives again, now in the correct order.
        orchestrator.handleT3(response("T3", true));
        orchestrator.handleT3(response("T3", true));

        assertEquals(
                SagaStatus.COMPLETED,
                saga.getStatus());

        assertTrue(saga.isT2Reserved());
        assertTrue(saga.isT3Reserved());

        assertTrue(
                saga.hasProcessed(
                        saga.getSagaUuid() + ":T2"));

        assertTrue(
                saga.hasProcessed(
                        saga.getSagaUuid() + ":T3"));

        verify(flight, times(1))
                .updateStatus(FlightStatus.SCHEDULED);

        verify(flightRepository, times(1))
                .save(flight);

        // Only one T3 reservation command must be created.
        ArgumentCaptor<SagaOutbox> captor =
                ArgumentCaptor.forClass(SagaOutbox.class);

        verify(outboxRepository, times(1))
                .save(captor.capture());

        SagaOutbox command = captor.getValue();

        assertEquals(
                SagaMessages.T3_RESERVE,
                command.getRoutingKey());

        var payload = objectMapper.readTree(command.getPayload());
        assertEquals("raul", payload.get("actorId").asText());
        assertEquals(saga.getSagaUuid().toString(), payload.get("reservationId").asText());
        assertEquals(SagaMessages.commandId(saga.getSagaUuid(), SagaMessages.T3_RESERVE).toString(),
                payload.get("messageId").asText());
        assertEquals(java.time.Duration.ofMinutes(45),
                java.time.Duration.between(java.time.Instant.parse(payload.get("startTime").asText()),
                        java.time.Instant.parse(payload.get("endTime").asText())));
    }

    @Test
    void t2_rejection_cancels_flight() {

        orchestrator.handleT2(response("T2", false));

        assertEquals(
                SagaStatus.COMPENSATED,
                saga.getStatus());

        assertFalse(saga.isT2Reserved());
        assertFalse(saga.isT3Reserved());

        verify(flight, times(1))
                .updateStatus(FlightStatus.CANCELLED);

        verify(flightRepository, times(1))
                .save(flight);

        verifyNoInteractions(outboxRepository);
    }

    @Test
    void t3_rejection_waits_for_slot_release()
            throws Exception {

        orchestrator.handleT2(response("T2", true));

        orchestrator.handleT3(response("T3", false));

        assertEquals(
                SagaStatus.COMPENSATING_T2,
                saga.getStatus());

        assertTrue(saga.isT2Reserved());
        assertFalse(saga.isT3Reserved());

        // Flight must not be cancelled before confirmation.
        verify(flight, never())
                .updateStatus(FlightStatus.CANCELLED);

        ArgumentCaptor<SagaOutbox> captor =
                ArgumentCaptor.forClass(SagaOutbox.class);

        verify(outboxRepository, times(2))
                .save(captor.capture());

        SagaOutbox releaseCommand =
                captor.getAllValues().get(1);

        assertEquals(
                SagaMessages.T2_COMPENSATE,
                releaseCommand.getRoutingKey());

        assertEquals(
                "Rejected during test",
                objectMapper
                        .readTree(releaseCommand.getPayload())
                        .get("reason").asText());

        // Confirm that the airport released the slot.
        orchestrator.handleT2Release(
                response("T2_RELEASE", true));

        // Duplicate compensation confirmation.
        orchestrator.handleT2Release(
                response("T2_RELEASE", true));

        assertEquals(
                SagaStatus.COMPENSATED,
                saga.getStatus());

        assertFalse(saga.isT2Reserved());
        assertFalse(saga.isT3Reserved());

        verify(flight, times(1))
                .updateStatus(FlightStatus.CANCELLED);

        verify(flightRepository, times(1))
                .save(flight);
    }

    @Test
    void failed_slot_release_does_not_complete_compensation() {

        orchestrator.handleT2(response("T2", true));

        orchestrator.handleT3(response("T3", false));

        orchestrator.handleT2Release(
                response("T2_RELEASE", false));

        assertEquals(
                SagaStatus.FAILED,
                saga.getStatus());

        // Reservation has not been confirmed as released.
        assertTrue(saga.isT2Reserved());

        assertFalse(saga.isT3Reserved());

        assertNotNull(saga.getFailureReason());

        verify(flight, never())
                .updateStatus(FlightStatus.CANCELLED);
    }

    private SagaMessages.TransactionResponse response(
            String transaction,
            boolean accepted) {

        return new SagaMessages.TransactionResponse(
                saga.getSagaUuid(),
                saga.getSagaUuid() + ":" + transaction,
                transaction,
                accepted,
                accepted ? null : "Rejected during test",
                "T2".equals(transaction) && accepted ? 45 : null,
                saga.getFlightUuid(),
                saga.getSagaUuid().toString(),
                saga.getAircraftRegistrationNumber());
    }
}