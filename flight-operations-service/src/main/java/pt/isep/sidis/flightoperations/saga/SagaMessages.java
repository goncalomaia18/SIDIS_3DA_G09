package pt.isep.sidis.flightoperations.saga;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

/** Wire contracts matching the actual Airports & Routes and Aircraft & Maintenance participants. */
public final class SagaMessages {
    private SagaMessages() {}

    public static final String T2_RESERVE = "saga.t2.reserve";
    public static final String T2_COMPENSATE = "saga.t2.compensate";
    public static final String T2_REPLY = "saga.t2.reply";
    public static final String T3_RESERVE = "aircraft.saga.cmd.reserve";
    public static final String T3_RESERVED = "aircraft.saga.reply.reserved";
    public static final String T3_REJECTED = "aircraft.saga.reply.rejected";

    // Same command identity in the body and AMQP header, even after an Outbox retry.
    public static UUID commandId(UUID sagaId, String routingKey) {
        return UUID.nameUUIDFromBytes((sagaId + ":" + routingKey)
                .getBytes(StandardCharsets.UTF_8));
    }

    public record ReserveSlotCommand(UUID messageId, UUID sagaId, UUID flightId,
                                     String routeId, String aircraftModelOrCategory,
                                     Instant departureTime) {}

    public record ReserveAircraftCommand(UUID messageId, UUID sagaId, String reservationId,
                                         UUID flightId, String registrationNumber,
                                         Instant startTime, Instant endTime, String actorId) {}

    public record ReleaseSlotCommand(UUID messageId, UUID sagaId, UUID flightId, String reason) {}

    // Internal normalized response (not transmitted to either participant).
    public record TransactionResponse(UUID sagaId, String messageId, String transaction,
                                      boolean accepted, String reason, Integer estimatedFlightTime,
                                      UUID flightId, String reservationId, String registrationNumber) {}
}
