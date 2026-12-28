package pt.isep.sidis.airportsroutes.messaging.saga;

import java.time.Instant;
import java.util.Objects;

public record ReserveRouteAndSlotCommand(
        String messageId,
        String sagaId,
        String flightId,
        String routeId,
        String aircraftModelOrCategory,
        Instant departureTime
) {
    public ReserveRouteAndSlotCommand {
        Objects.requireNonNull(sagaId, "sagaId must not be null");
        Objects.requireNonNull(flightId, "flightId must not be null");
        Objects.requireNonNull(routeId, "routeId must not be null");
    }
}