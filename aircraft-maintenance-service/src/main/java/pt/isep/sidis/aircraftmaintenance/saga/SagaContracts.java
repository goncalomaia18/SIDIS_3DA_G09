package pt.isep.sidis.aircraftmaintenance.saga;

import java.time.Instant;
import java.util.UUID;

public final class SagaContracts {

    private SagaContracts() {}

    public record ReserveAircraftCommand(
            UUID messageId,
            String sagaId,
            String reservationId,
            String flightId,
            String registrationNumber,
            Instant startTime,
            Instant endTime,
            String actorId
    ) {}

    public record ReleaseAircraftReservationCommand(
            UUID messageId,
            String sagaId,
            String reservationId,
            String registrationNumber,
            String reason,
            String actorId
    ) {}

    public record SagaReplyMessage(
            UUID messageId,
            String sagaId,
            String reservationId,
            String registrationNumber,
            String status,          // RESERVED | REJECTED | RELEASED | DUPLICATE_IGNORED
            String reasonCode,
            String reason,
            Long aggregateVersion,
            Instant processedAt
    ) {}
}