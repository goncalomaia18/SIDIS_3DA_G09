package pt.isep.sidis.aircraftmaintenance.eventsourcing;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class EventSerializerTest {

    private final EventSerializer serializer = new EventSerializer(JsonMapper.builder().build());

    @Test
    void roundTripsAllSixDomainEvents() {
        List<AircraftDomainEvent> events = List.of(
                new AircraftDomainEvent.AircraftRegistered(
                        "CS-TVA", "A320neo", LocalDate.of(2021, 3, 15), 180,
                        "https://img/a320.png", "Wi-Fi", "LEAP-1A"),
                new AircraftDomainEvent.AircraftReserved(
                        "CS-TVA", "res-1", "saga-1", "TP500",
                        Instant.parse("2026-12-28T10:00:00Z"),
                        Instant.parse("2026-12-28T12:00:00Z")),
                new AircraftDomainEvent.ReservationReleased(
                        "CS-TVA", "res-1", "saga-1", "COMPENSATION"),
                new AircraftDomainEvent.MaintenanceRecorded(
                        "CS-TVA", "mnt-1", "Check-B", "Rotina", "AIRFRAME",
                        Instant.parse("2026-12-29T08:00:00Z"),
                        Instant.parse("2026-12-29T12:00:00Z"), 4, 1500.5, "SCHEDULED"),
                new AircraftDomainEvent.AircraftGrounded("CS-TVA", "DEFECT"),
                new AircraftDomainEvent.AircraftReturnedToService("CS-TVA", "CLEARED")
        );

        for (AircraftDomainEvent original : events) {
            String json = serializer.serialize(original);
            AircraftDomainEvent decoded = serializer.deserialize(
                    original.eventType(), original.eventVersion(), json);
            assertEquals(original, decoded);
        }
    }

    @Test
    void upcastsLegacyMaintenanceRecordedWithoutStatusToScheduled() {
        String legacyV0Json = """
                {
                  "registrationNumber": "CS-TVA",
                  "maintenanceId": "mnt-legacy",
                  "templateName": "Check-A",
                  "description": "Legacy event",
                  "componentCategory": "AIRFRAME",
                  "startTime": "2026-12-20T08:00:00Z",
                  "endTime": "2026-12-20T10:00:00Z",
                  "expectedDurationHours": 2,
                  "cost": 900.0
                }
                """;

        AircraftDomainEvent decoded = serializer.deserialize("MaintenanceRecorded", 0, legacyV0Json);
        assertInstanceOf(AircraftDomainEvent.MaintenanceRecorded.class, decoded);
        assertEquals("SCHEDULED", ((AircraftDomainEvent.MaintenanceRecorded) decoded).status());
    }

    @Test
    void rejectsUnknownEventType() {
        assertThrows(IllegalArgumentException.class,
                () -> serializer.deserialize("UnknownEvent", 1, "{}"));
    }
}
