package pt.isep.sidis.aircraftmaintenance.eventsourcing;

import java.time.Instant;
import java.util.UUID;

public record StoredEvent(
        long globalSeq,
        UUID eventId,
        String aggregateId,
        String eventType,
        int eventVersion,
        long version,
        AircraftDomainEvent payload,
        String principal,
        String sagaId,
        String traceId,
        Instant occurredAt
) {}