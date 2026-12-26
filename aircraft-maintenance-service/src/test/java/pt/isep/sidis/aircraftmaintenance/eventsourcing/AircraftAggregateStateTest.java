package pt.isep.sidis.aircraftmaintenance.eventsourcing;

import org.junit.jupiter.api.Test;
import pt.isep.sidis.aircraftmaintenance.domain.AircraftStatus;

import java.time.Instant;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

class AircraftAggregateStateTest {

    private static final String REG = "CS-TVA";

    private AircraftAggregateState registeredAircraft() {
        AircraftAggregateState state = AircraftAggregateState.empty(REG);
        state.apply(new AircraftDomainEvent.AircraftRegistered(
                REG, "A320neo", LocalDate.of(2022, 5, 10), 180,
                "https://img.example/a320.png", "Wi-Fi", "PW1100G"
        ), 1L);
        return state;
    }

    @Test
    void replayOfAllSixDomainEventsReconstructsExpectedState() {
        AircraftAggregateState state = registeredAircraft();
        assertTrue(state.isExists());
        assertEquals(AircraftStatus.ACTIVE, state.getStatus());
        assertEquals(1L, state.getVersion());

        Instant rStart = Instant.parse("2026-12-28T10:00:00Z");
        Instant rEnd = Instant.parse("2026-12-28T12:00:00Z");
        state.apply(new AircraftDomainEvent.AircraftReserved(
                REG, "res-1", "saga-1", "TP100", rStart, rEnd
        ), 2L);
        assertTrue(state.hasReservation("res-1"));
        assertEquals(1, state.getReservations().size());

        Instant mStart = Instant.parse("2026-12-29T08:00:00Z");
        Instant mEnd = Instant.parse("2026-12-29T12:00:00Z");
        state.apply(new AircraftDomainEvent.MaintenanceRecorded(
                REG, "mnt-1", "Check-A", "Inspeção periódica", "AIRFRAME",
                mStart, mEnd, 4, 2500.0, "SCHEDULED"
        ), 3L);
        assertEquals(1, state.getMaintenances().size());

        state.apply(new AircraftDomainEvent.ReservationReleased(
                REG, "res-1", "saga-1", "SAGA_COMPENSATION"
        ), 4L);
        assertFalse(state.hasReservation("res-1"));

        state.apply(new AircraftDomainEvent.AircraftGrounded(REG, "UNSCHEDULED_DEFECT"), 5L);
        assertEquals(AircraftStatus.GROUNDED, state.getStatus());

        state.apply(new AircraftDomainEvent.AircraftReturnedToService(REG, "REPAIRED"), 6L);
        assertEquals(AircraftStatus.ACTIVE, state.getStatus());
        assertEquals(6L, state.getVersion());
    }

    @Test
    void snapshotRoundTripPreservesStateAndAllowsFurtherReplay() {
        AircraftAggregateState original = registeredAircraft();
        original.apply(new AircraftDomainEvent.AircraftReserved(
                REG, "res-1", "saga-1", "TP101",
                Instant.parse("2026-12-28T10:00:00Z"),
                Instant.parse("2026-12-28T12:00:00Z")
        ), 2L);
        original.apply(new AircraftDomainEvent.MaintenanceRecorded(
                REG, "mnt-1", "Hydraulics", "Verificação", "HYDRAULIC",
                Instant.parse("2026-12-29T08:00:00Z"),
                Instant.parse("2026-12-29T10:00:00Z"), 2, 800.0, "SCHEDULED"
        ), 3L);

        AircraftAggregateState.SnapshotData snapshot = original.toSnapshotData();
        AircraftAggregateState restored = AircraftAggregateState.fromSnapshot(snapshot, original.getVersion());

        assertEquals(original.getVersion(), restored.getVersion());
        assertEquals(original.getStatus(), restored.getStatus());
        assertEquals(original.getReservations(), restored.getReservations());
        assertEquals(original.getMaintenances(), restored.getMaintenances());

        restored.apply(new AircraftDomainEvent.ReservationReleased(REG, "res-1", "saga-1", "DONE"), 4L);
        assertEquals(4L, restored.getVersion());
        assertFalse(restored.hasReservation("res-1"));
    }

    @Test
    void reservationTurnaroundRejects38MinutesAndAccepts39MinutesAfterExistingReservation() {
        AircraftAggregateState state = registeredAircraft();
        state.apply(new AircraftDomainEvent.AircraftReserved(
                REG, "res-base", "saga-base", "TP200",
                Instant.parse("2026-12-28T10:00:00Z"),
                Instant.parse("2026-12-28T12:00:00Z")
        ), 2L);

        // 38 min depois (12:38) -> rejeitado
        DomainRuleViolationException ex = assertThrows(DomainRuleViolationException.class, () ->
                state.validateCanReserve(
                        "res-38",
                        Instant.parse("2026-12-28T12:38:00Z"),
                        Instant.parse("2026-12-28T14:00:00Z")
                )
        );
        assertEquals("INSUFFICIENT_TURNAROUND", ex.getCode());

        // 39 min depois (12:39) -> aceite
        assertDoesNotThrow(() -> state.validateCanReserve(
                "res-39",
                Instant.parse("2026-12-28T12:39:00Z"),
                Instant.parse("2026-12-28T14:00:00Z")
        ));
    }

    @Test
    void reservationTurnaroundRejects38MinutesAndAccepts39MinutesBeforeExistingReservation() {
        AircraftAggregateState state = registeredAircraft();
        state.apply(new AircraftDomainEvent.AircraftReserved(
                REG, "res-base", "saga-base", "TP200",
                Instant.parse("2026-12-28T10:00:00Z"),
                Instant.parse("2026-12-28T12:00:00Z")
        ), 2L);

        // 38 min antes (termina 09:22) -> rejeitado
        DomainRuleViolationException ex = assertThrows(DomainRuleViolationException.class, () ->
                state.validateCanReserve(
                        "res-before-38",
                        Instant.parse("2026-12-28T08:00:00Z"),
                        Instant.parse("2026-12-28T09:22:00Z")
                )
        );
        assertEquals("INSUFFICIENT_TURNAROUND", ex.getCode());

        // 39 min antes (termina 09:21) -> aceite
        assertDoesNotThrow(() -> state.validateCanReserve(
                "res-before-39",
                Instant.parse("2026-12-28T08:00:00Z"),
                Instant.parse("2026-12-28T09:21:00Z")
        ));
    }

    @Test
    void scheduledMaintenanceEnforcesOverlapAnd39MinuteTurnaroundWhileCompletedIsIgnored() {
        AircraftAggregateState state = registeredAircraft();
        state.apply(new AircraftDomainEvent.MaintenanceRecorded(
                REG, "mnt-sched", "Engine", "Prevista", "ENGINE",
                Instant.parse("2026-12-28T10:00:00Z"),
                Instant.parse("2026-12-28T12:00:00Z"), 2, 1200.0, "SCHEDULED"
        ), 2L);
        state.apply(new AircraftDomainEvent.MaintenanceRecorded(
                REG, "mnt-done", "Cabin", "Concluída", "CABIN",
                Instant.parse("2026-12-28T16:00:00Z"),
                Instant.parse("2026-12-28T18:00:00Z"), 2, 300.0, "COMPLETED"
        ), 3L);

        assertEquals("MAINTENANCE_CONFLICT", assertThrows(DomainRuleViolationException.class, () ->
                state.validateCanReserve(
                        "res-overlap",
                        Instant.parse("2026-12-28T11:00:00Z"),
                        Instant.parse("2026-12-28T13:00:00Z")
                )).getCode());

        assertEquals("MAINTENANCE_TURNAROUND_CONFLICT", assertThrows(DomainRuleViolationException.class, () ->
                state.validateCanReserve(
                        "res-mnt-38",
                        Instant.parse("2026-12-28T12:38:00Z"),
                        Instant.parse("2026-12-28T14:00:00Z")
                )).getCode());

        assertDoesNotThrow(() -> state.validateCanReserve(
                "res-mnt-39",
                Instant.parse("2026-12-28T12:39:00Z"),
                Instant.parse("2026-12-28T14:00:00Z")
        ));

        // Sobrepõe apenas manutenção COMPLETED -> permitido
        assertDoesNotThrow(() -> state.validateCanReserve(
                "res-over-completed",
                Instant.parse("2026-12-28T16:15:00Z"),
                Instant.parse("2026-12-28T17:45:00Z")
        ));
    }

    @Test
    void groundedAircraftRejectsReservationUntilReturnedToService() {
        AircraftAggregateState state = registeredAircraft();
        state.apply(new AircraftDomainEvent.AircraftGrounded(REG, "AOG"), 2L);

        DomainRuleViolationException ex = assertThrows(DomainRuleViolationException.class, () ->
                state.validateCanReserve(
                        "res-aog",
                        Instant.parse("2026-12-28T10:00:00Z"),
                        Instant.parse("2026-12-28T12:00:00Z")
                )
        );
        assertEquals("AIRCRAFT_UNAVAILABLE", ex.getCode());

        state.apply(new AircraftDomainEvent.AircraftReturnedToService(REG, "OK"), 3L);
        assertDoesNotThrow(() -> state.validateCanReserve(
                "res-after-rts",
                Instant.parse("2026-12-28T10:00:00Z"),
                Instant.parse("2026-12-28T12:00:00Z")
        ));
    }

    @Test
    void nonExistentAircraftAndInvalidTimeWindowAreRejected() {
        AircraftAggregateState empty = AircraftAggregateState.empty("CS-ZZZ");
        assertEquals("AIRCRAFT_NOT_FOUND", assertThrows(DomainRuleViolationException.class, () ->
                empty.validateCanReserve(
                        "r1",
                        Instant.parse("2026-12-28T10:00:00Z"),
                        Instant.parse("2026-12-28T11:00:00Z")
                )).getCode());

        AircraftAggregateState state = registeredAircraft();
        assertEquals("INVALID_TIME_WINDOW", assertThrows(DomainRuleViolationException.class, () ->
                state.validateCanReserve(
                        "r-bad",
                        Instant.parse("2026-12-28T12:00:00Z"),
                        Instant.parse("2026-12-28T12:00:00Z")
                )).getCode());
    }
}
