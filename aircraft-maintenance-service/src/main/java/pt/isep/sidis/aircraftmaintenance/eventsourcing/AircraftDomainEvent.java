package pt.isep.sidis.aircraftmaintenance.eventsourcing;

import java.time.Instant;
import java.time.LocalDate;

public sealed interface AircraftDomainEvent permits
        AircraftDomainEvent.AircraftRegistered,
        AircraftDomainEvent.AircraftReserved,
        AircraftDomainEvent.ReservationReleased,
        AircraftDomainEvent.MaintenanceRecorded,
        AircraftDomainEvent.AircraftGrounded,
        AircraftDomainEvent.AircraftReturnedToService {

    String registrationNumber();
    String eventType();
    int eventVersion();

    record AircraftRegistered(
            String registrationNumber,
            String modelName,
            LocalDate manufacturingDate,
            Integer seatingCapacity,
            String modelPhotoUrl,
            String features,
            String engineType
    ) implements AircraftDomainEvent {
        @Override public String eventType() { return "AircraftRegistered"; }
        @Override public int eventVersion() { return 1; }
    }

    record AircraftReserved(
            String registrationNumber,
            String reservationId,
            String sagaId,
            String flightId,
            Instant startTime,
            Instant endTime
    ) implements AircraftDomainEvent {
        @Override public String eventType() { return "AircraftReserved"; }
        @Override public int eventVersion() { return 1; }
    }

    record ReservationReleased(
            String registrationNumber,
            String reservationId,
            String sagaId,
            String reason
    ) implements AircraftDomainEvent {
        @Override public String eventType() { return "ReservationReleased"; }
        @Override public int eventVersion() { return 1; }
    }

    record MaintenanceRecorded(
            String registrationNumber,
            String maintenanceId,
            String templateName,
            String description,
            String componentCategory,
            Instant startTime,
            Instant endTime,
            Integer expectedDurationHours,
            Double cost,
            String status
    ) implements AircraftDomainEvent {
        @Override public String eventType() { return "MaintenanceRecorded"; }
        @Override public int eventVersion() { return 1; }
    }

    record AircraftGrounded(
            String registrationNumber,
            String reason
    ) implements AircraftDomainEvent {
        @Override public String eventType() { return "AircraftGrounded"; }
        @Override public int eventVersion() { return 1; }
    }

    record AircraftReturnedToService(
            String registrationNumber,
            String notes
    ) implements AircraftDomainEvent {
        @Override public String eventType() { return "AircraftReturnedToService"; }
        @Override public int eventVersion() { return 1; }
    }
}