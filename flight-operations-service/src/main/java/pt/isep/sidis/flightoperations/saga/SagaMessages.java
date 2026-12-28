package pt.isep.sidis.flightoperations.saga;

import java.time.LocalDateTime;
import java.util.UUID;

public final class SagaMessages {
    private SagaMessages() {}

    public record ReserveSlotCommand(UUID sagaId, UUID flightId, String routeId,
                                     LocalDateTime scheduledDateTime, String principal) {}
    public record ReserveAircraftCommand(UUID sagaId, UUID flightId, String aircraftRegistrationNumber,
                                         LocalDateTime scheduledDateTime, String principal) {}
    public record ReleaseSlotCommand(UUID sagaId, UUID flightId, String routeId, String principal) {}
    public record TransactionResponse(UUID sagaId, String messageId, String transaction,
                                      boolean accepted, String reason) {}
}
