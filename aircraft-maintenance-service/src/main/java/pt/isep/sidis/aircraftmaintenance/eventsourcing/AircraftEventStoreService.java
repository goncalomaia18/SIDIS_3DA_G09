package pt.isep.sidis.aircraftmaintenance.eventsourcing;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

@Service
public class AircraftEventStoreService {

    private static final Logger log = LoggerFactory.getLogger(AircraftEventStoreService.class);
    public static final int SNAPSHOT_INTERVAL = 7;

    private final JdbcTemplate jdbcTemplate;
    private final EventSerializer eventSerializer;
    private final TransactionTemplate requiresNewTx;

    public AircraftEventStoreService(
            JdbcTemplate jdbcTemplate,
            EventSerializer eventSerializer,
            PlatformTransactionManager txManager) {
        this.jdbcTemplate = jdbcTemplate;
        this.eventSerializer = eventSerializer;
        this.requiresNewTx = new TransactionTemplate(txManager);
        this.requiresNewTx.setPropagationBehavior(Propagation.REQUIRES_NEW.value());
    }

    public static String normalizeId(String registrationNumber) {
        if (registrationNumber == null || registrationNumber.isBlank()) {
            throw new IllegalArgumentException("registrationNumber must not be blank");
        }
        return registrationNumber.trim().toUpperCase();
    }

    public AircraftAggregateState loadCurrent(String rawId) {
        String id = normalizeId(rawId);

        List<SnapshotRow> snapshots = jdbcTemplate.query(
                """
                SELECT version, state_json, event_occurred_at
                FROM aircraft_snapshots
                WHERE aggregate_id = ?
                ORDER BY version DESC
                LIMIT 1
                """,
                (rs, rowNum) -> new SnapshotRow(
                        rs.getLong("version"),
                        rs.getString("state_json"),
                        rs.getTimestamp("event_occurred_at").toInstant()
                ),
                id
        );

        AircraftAggregateState state;
        long fromVersion;
        if (!snapshots.isEmpty()) {
            SnapshotRow snap = snapshots.get(0);
            state = AircraftAggregateState.fromSnapshot(
                    eventSerializer.deserializeSnapshot(snap.stateJson()),
                    snap.version()
            );
            fromVersion = snap.version();
        } else {
            state = AircraftAggregateState.empty(id);
            fromVersion = 0L;
        }

        List<StoredEvent> events = jdbcTemplate.query(
                """
                SELECT global_seq, event_id, aggregate_id, event_type, event_version, version,
                       payload::text AS payload_text, principal, saga_id, trace_id, occurred_at
                FROM event_store
                WHERE aggregate_id = ? AND version > ?
                ORDER BY version ASC
                """,
                this::mapStoredEvent,
                id, fromVersion
        );

        for (StoredEvent ev : events) {
            state.apply(ev.payload(), ev.version());
        }
        return state;
    }

    public Optional<AircraftAggregateState> loadAt(String rawId, Instant at) {
        String id = normalizeId(rawId);

        // Estritamente anterior a 'at' para evitar ambiguidade se 2 eventos partilharem o mesmo Instant
        List<SnapshotRow> snapshots = jdbcTemplate.query(
                """
                SELECT version, state_json, event_occurred_at
                FROM aircraft_snapshots
                WHERE aggregate_id = ? AND event_occurred_at < ?
                ORDER BY version DESC
                LIMIT 1
                """,
                (rs, rowNum) -> new SnapshotRow(
                        rs.getLong("version"),
                        rs.getString("state_json"),
                        rs.getTimestamp("event_occurred_at").toInstant()
                ),
                id, Timestamp.from(at)
        );

        AircraftAggregateState state;
        long fromVersion;
        if (!snapshots.isEmpty()) {
            SnapshotRow snap = snapshots.get(0);
            state = AircraftAggregateState.fromSnapshot(
                    eventSerializer.deserializeSnapshot(snap.stateJson()),
                    snap.version()
            );
            fromVersion = snap.version();
        } else {
            state = AircraftAggregateState.empty(id);
            fromVersion = 0L;
        }

        List<StoredEvent> events = jdbcTemplate.query(
                """
                SELECT global_seq, event_id, aggregate_id, event_type, event_version, version,
                       payload::text AS payload_text, principal, saga_id, trace_id, occurred_at
                FROM event_store
                WHERE aggregate_id = ? AND version > ? AND occurred_at <= ?
                ORDER BY version ASC
                """,
                this::mapStoredEvent,
                id, fromVersion, Timestamp.from(at)
        );

        for (StoredEvent ev : events) {
            state.apply(ev.payload(), ev.version());
        }

        return state.isExists() ? Optional.of(state) : Optional.empty();
    }

    public List<StoredEvent> listEvents(String rawId) {
        String id = normalizeId(rawId);
        return jdbcTemplate.query(
                """
                SELECT global_seq, event_id, aggregate_id, event_type, event_version, version,
                       payload::text AS payload_text, principal, saga_id, trace_id, occurred_at
                FROM event_store
                WHERE aggregate_id = ?
                ORDER BY version ASC
                """,
                this::mapStoredEvent,
                id
        );
    }

    public List<StoredEvent> listAllEventsOrdered() {
        return jdbcTemplate.query(
                """
                SELECT global_seq, event_id, aggregate_id, event_type, event_version, version,
                       payload::text AS payload_text, principal, saga_id, trace_id, occurred_at
                FROM event_store
                WHERE aggregate_type = 'Aircraft'
                ORDER BY global_seq ASC
                """,
                this::mapStoredEvent
        );
    }

    @Transactional
    public StoredEvent append(
            AircraftAggregateState state,
            AircraftDomainEvent event,
            String principal,
            String sagaId,
            String traceId) {

        String id = normalizeId(event.registrationNumber());
        long expectedVersion = state.getVersion();
        long nextVersion = expectedVersion + 1;
        UUID eventId = UUID.randomUUID();
        Instant now = Instant.now();
        String payloadJson = eventSerializer.serialize(event);
        String safePrincipal = (principal == null || principal.isBlank()) ? "system" : principal;

        try {
            Long globalSeq = jdbcTemplate.queryForObject(
                    """
                    INSERT INTO event_store (
                        event_id, aggregate_id, aggregate_type, event_type, event_version,
                        version, payload, principal, saga_id, trace_id, occurred_at
                    ) VALUES (?, ?, 'Aircraft', ?, ?, ?, CAST(? AS jsonb), ?, ?, ?, ?)
                    RETURNING global_seq
                    """,
                    Long.class,
                    eventId, id, event.eventType(), event.eventVersion(),
                    nextVersion, payloadJson, safePrincipal, sagaId, traceId, Timestamp.from(now)
            );

            state.apply(event, nextVersion);

            if (nextVersion % SNAPSHOT_INTERVAL == 0) {
                saveSnapshot(id, nextVersion, state.toSnapshotData(), now);
            }

            log.info("Event appended aggregateId={} eventType={} version={} principal={} sagaId={}",
                    id, event.eventType(), nextVersion, safePrincipal, sagaId);

            return new StoredEvent(
                    globalSeq != null ? globalSeq : -1L,
                    eventId, id, event.eventType(), event.eventVersion(),
                    nextVersion, event, safePrincipal, sagaId, traceId, now
            );
        } catch (DuplicateKeyException e) {
            throw new ConcurrencyConflictException(
                    id, expectedVersion,
                    "Optimistic concurrency conflict on aircraft " + id + " at expected version " + expectedVersion
            );
        } catch (DataIntegrityViolationException e) {
            if (e.getMessage() != null && e.getMessage().contains("uk_event_store_aggregate_version")) {
                throw new ConcurrencyConflictException(
                        id, expectedVersion,
                        "Optimistic concurrency conflict on aircraft " + id + " at expected version " + expectedVersion
                );
            }
            throw e;
        }
    }

    /**
     * Executa uma decisão + append com retentativas limpas em transações REQUIRES_NEW
     * quando ocorre ConcurrencyConflictException (essencial em 2 réplicas concorrentes).
     */
    public StoredEvent appendWithRetry(
            String rawId,
            String principal,
            String sagaId,
            String traceId,
            int maxRetries,
            Function<AircraftAggregateState, AircraftDomainEvent> eventFactory) {

        String id = normalizeId(rawId);
        int attempt = 0;
        while (true) {
            attempt++;
            try {
                return requiresNewTx.execute(status -> {
                    AircraftAggregateState state = loadCurrent(id);
                    AircraftDomainEvent event = eventFactory.apply(state);
                    return append(state, event, principal, sagaId, traceId);
                });
            } catch (ConcurrencyConflictException ex) {
                if (attempt >= maxRetries) {
                    throw ex;
                }
                log.warn("OCC conflict on aircraft {} (attempt {}/{}), retrying...", id, attempt, maxRetries);
            }
        }
    }

    public int countSnapshots(String rawId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM aircraft_snapshots WHERE aggregate_id = ?",
                Integer.class,
                normalizeId(rawId)
        );
        return count != null ? count : 0;
    }

    private void saveSnapshot(
            String aggregateId,
            long version,
            AircraftAggregateState.SnapshotData data,
            Instant eventOccurredAt) {
        String stateJson = eventSerializer.serializeSnapshot(data);
        jdbcTemplate.update(
                """
                INSERT INTO aircraft_snapshots (
                    aggregate_id, version, snapshot_schema_version, state_json, event_occurred_at, created_at
                ) VALUES (?, ?, 1, CAST(? AS jsonb), ?, ?)
                ON CONFLICT (aggregate_id, version) DO NOTHING
                """,
                aggregateId, version, stateJson, Timestamp.from(eventOccurredAt), Timestamp.from(Instant.now())
        );
        log.info("Snapshot saved aggregateId={} version={}", aggregateId, version);
    }

    private StoredEvent mapStoredEvent(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        String eventType = rs.getString("event_type");
        int eventVersion = rs.getInt("event_version");
        String payloadJson = rs.getString("payload_text");
        return new StoredEvent(
                rs.getLong("global_seq"),
                rs.getObject("event_id", UUID.class),
                rs.getString("aggregate_id"),
                eventType,
                eventVersion,
                rs.getLong("version"),
                eventSerializer.deserialize(eventType, eventVersion, payloadJson),
                rs.getString("principal"),
                rs.getString("saga_id"),
                rs.getString("trace_id"),
                rs.getTimestamp("occurred_at").toInstant()
        );
    }

    private record SnapshotRow(long version, String stateJson, Instant eventOccurredAt) {}
}