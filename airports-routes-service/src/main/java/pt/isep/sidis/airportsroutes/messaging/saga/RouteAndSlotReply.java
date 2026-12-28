package pt.isep.sidis.airportsroutes.messaging.saga;

import java.time.Instant;

public record RouteAndSlotReply(
        String messageId,
        String sagaId,
        String flightId,
        boolean success,
        String status,          // "RESERVED", "REJECTED", "RELEASED"
        String failureReason,   // null se success == true
        String originIata,
        String destinationIata,
        Integer estimatedFlightTime,
        Instant slotHour
) {}