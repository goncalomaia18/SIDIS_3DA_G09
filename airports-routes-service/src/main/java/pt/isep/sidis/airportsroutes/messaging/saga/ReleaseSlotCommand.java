package pt.isep.sidis.airportsroutes.messaging.saga;

import java.util.Objects;

public record ReleaseSlotCommand(
        String messageId,
        String sagaId,
        String flightId,
        String reason
) {
    public ReleaseSlotCommand {
        Objects.requireNonNull(sagaId, "sagaId must not be null");
        Objects.requireNonNull(flightId, "flightId must not be null");
    }
}