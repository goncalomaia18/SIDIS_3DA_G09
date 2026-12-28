package pt.isep.sidis.flightoperations.events;

import java.time.LocalDateTime;

public record ScheduledFlightProjectionEvent(
        Long flightId,
        String routeId,
        String registrationNumber,
        LocalDateTime scheduledDateTime,
        String status
) {
}