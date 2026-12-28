package pt.isep.sidis.aircraftmaintenance.saga;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionTemplate;
import pt.isep.sidis.aircraftmaintenance.eventsourcing.AircraftAggregateState;
import pt.isep.sidis.aircraftmaintenance.eventsourcing.AircraftDomainEvent;
import pt.isep.sidis.aircraftmaintenance.eventsourcing.AircraftEventStoreService;
import pt.isep.sidis.aircraftmaintenance.eventsourcing.ConcurrencyConflictException;
import pt.isep.sidis.aircraftmaintenance.eventsourcing.DomainRuleViolationException;
import pt.isep.sidis.aircraftmaintenance.eventsourcing.StoredEvent;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

@Service
public class AircraftSagaService {

    private static final Logger log = LoggerFactory.getLogger(AircraftSagaService.class);
    private static final int MAX_OCC_RETRIES = 5;

    private final AircraftEventStoreService eventStoreService;
    private final JdbcTemplate jdbcTemplate;
    private final JsonMapper jsonMapper;
    private final TransactionTemplate requiresNewTx;
    private final String sagaExchange;
    private final SagaT3Metrics metrics;

    public AircraftSagaService(
            AircraftEventStoreService eventStoreService,
            JdbcTemplate jdbcTemplate,
            JsonMapper jsonMapper,
            PlatformTransactionManager txManager,
            SagaT3Metrics metrics,
            @Value("${sidis.rabbitmq.saga.exchange}") String sagaExchange) {
        this.eventStoreService = eventStoreService;
        this.jdbcTemplate = jdbcTemplate;
        this.jsonMapper = jsonMapper;
        this.metrics = metrics;
        this.sagaExchange = sagaExchange;
        this.requiresNewTx = new TransactionTemplate(txManager);
        this.requiresNewTx.setPropagationBehavior(Propagation.REQUIRES_NEW.value());
    }

    public SagaContracts.SagaReplyMessage handleReserve(
            SagaContracts.ReserveAircraftCommand cmd,
            String actorId,
            String traceId,
            String traceparent) {

        long startNanos = System.nanoTime();
        String messageId = (cmd.messageId() != null ? cmd.messageId() : UUID.randomUUID()).toString();
        String regNum = AircraftEventStoreService.normalizeId(cmd.registrationNumber());
        String principal = (actorId != null && !actorId.isBlank()) ? actorId : "saga-t3";

        String prevSaga = MDC.get("sagaId");
        MDC.put("sagaId", cmd.sagaId() != null ? cmd.sagaId() : "");
        try {
            int attempt = 0;
            while (true) {
                attempt++;
                try {
                    SagaContracts.SagaReplyMessage reply = requiresNewTx.execute(status -> {
                        if (!tryClaimMessage(messageId, "saga-reserve", cmd.sagaId())) {
                            log.info("Duplicate reserve command ignored messageId={} sagaId={}", messageId, cmd.sagaId());
                            return new SagaContracts.SagaReplyMessage(
                                    UUID.fromString(messageId), cmd.sagaId(), cmd.reservationId(), regNum,
                                    "DUPLICATE_IGNORED", "DUPLICATE", "Message already processed", null, Instant.now()
                            );
                        }

                        AircraftAggregateState state = eventStoreService.loadCurrent(regNum);
                        try {
                            state.validateCanReserve(cmd.reservationId(), cmd.startTime(), cmd.endTime());
                        } catch (DomainRuleViolationException violation) {
                            SagaContracts.SagaReplyMessage rejected = new SagaContracts.SagaReplyMessage(
                                    UUID.randomUUID(), cmd.sagaId(), cmd.reservationId(), regNum,
                                    "REJECTED", violation.getCode(), violation.getMessage(),
                                    state.getVersion(), Instant.now()
                            );
                            finalizeInboxAndOutbox(
                                    messageId, rejected, AircraftSagaRabbitMQConfig.RK_REPLY_REJECTED,
                                    traceId, traceparent, principal
                            );
                            log.warn("Saga reservation rejected sagaId={} aircraft={} code={} reason={}",
                                    cmd.sagaId(), regNum, violation.getCode(), violation.getMessage());
                            return rejected;
                        }

                        StoredEvent stored = eventStoreService.append(
                                state,
                                new AircraftDomainEvent.AircraftReserved(
                                        regNum, cmd.reservationId(), cmd.sagaId(),
                                        cmd.flightId(), cmd.startTime(), cmd.endTime()
                                ),
                                principal, cmd.sagaId(), traceId
                        );

                        SagaContracts.SagaReplyMessage reserved = new SagaContracts.SagaReplyMessage(
                                UUID.randomUUID(), cmd.sagaId(), cmd.reservationId(), regNum,
                                "RESERVED", null, null, stored.version(), Instant.now()
                        );
                        finalizeInboxAndOutbox(
                                messageId, reserved, AircraftSagaRabbitMQConfig.RK_REPLY_RESERVED,
                                traceId, traceparent, principal
                        );
                        log.info("Saga reservation confirmed sagaId={} aircraft={} version={}",
                                cmd.sagaId(), regNum, stored.version());
                        return reserved;
                    });

                    if (reply != null) {
                        metrics.recordOutcome("reserve", reply.status(), reply.reasonCode(), System.nanoTime() - startNanos);
                    }
                    return reply;
                } catch (ConcurrencyConflictException ex) {
                    if (attempt >= MAX_OCC_RETRIES) {
                        metrics.recordOutcome("reserve", "ERROR", "OCC_EXHAUSTED", System.nanoTime() - startNanos);
                        throw ex;
                    }
                    log.warn("Concurrent Saga OCC conflict on aircraft={} sagaId={} (attempt {}/{}) — retrying",
                            regNum, cmd.sagaId(), attempt, MAX_OCC_RETRIES);
                }
            }
        } finally {
            restoreMdc("sagaId", prevSaga);
        }
    }

    public SagaContracts.SagaReplyMessage handleRelease(
            SagaContracts.ReleaseAircraftReservationCommand cmd,
            String actorId,
            String traceId,
            String traceparent) {

        long startNanos = System.nanoTime();
        String messageId = (cmd.messageId() != null ? cmd.messageId() : UUID.randomUUID()).toString();
        String regNum = AircraftEventStoreService.normalizeId(cmd.registrationNumber());
        String principal = (actorId != null && !actorId.isBlank()) ? actorId : "saga-t3";

        String prevSaga = MDC.get("sagaId");
        MDC.put("sagaId", cmd.sagaId() != null ? cmd.sagaId() : "");
        try {
            int attempt = 0;
            while (true) {
                attempt++;
                try {
                    SagaContracts.SagaReplyMessage reply = requiresNewTx.execute(status -> {
                        if (!tryClaimMessage(messageId, "saga-release", cmd.sagaId())) {
                            log.info("Duplicate release command ignored messageId={} sagaId={}", messageId, cmd.sagaId());
                            return new SagaContracts.SagaReplyMessage(
                                    UUID.fromString(messageId), cmd.sagaId(), cmd.reservationId(), regNum,
                                    "DUPLICATE_IGNORED", "DUPLICATE", "Message already processed", null, Instant.now()
                            );
                        }

                        AircraftAggregateState state = eventStoreService.loadCurrent(regNum);
                        if (!state.isExists()) {
                            SagaContracts.SagaReplyMessage rejected = new SagaContracts.SagaReplyMessage(
                                    UUID.randomUUID(), cmd.sagaId(), cmd.reservationId(), regNum,
                                    "REJECTED", "AIRCRAFT_NOT_FOUND", "Aircraft not found: " + regNum,
                                    0L, Instant.now()
                            );
                            finalizeInboxAndOutbox(
                                    messageId, rejected, AircraftSagaRabbitMQConfig.RK_REPLY_REJECTED,
                                    traceId, traceparent, principal
                            );
                            return rejected;
                        }

                        if (!state.hasReservation(cmd.reservationId())) {
                            // Compensação idempotente: se já foi libertada ou nunca existiu, responde RELEASED
                            SagaContracts.SagaReplyMessage alreadyReleased = new SagaContracts.SagaReplyMessage(
                                    UUID.randomUUID(), cmd.sagaId(), cmd.reservationId(), regNum,
                                    "RELEASED", "ALREADY_RELEASED",
                                    "Reservation already absent/released: " + cmd.reservationId(),
                                    state.getVersion(), Instant.now()
                            );
                            finalizeInboxAndOutbox(
                                    messageId, alreadyReleased, AircraftSagaRabbitMQConfig.RK_REPLY_RELEASED,
                                    traceId, traceparent, principal
                            );
                            return alreadyReleased;
                        }

                        StoredEvent stored = eventStoreService.append(
                                state,
                                new AircraftDomainEvent.ReservationReleased(
                                        regNum, cmd.reservationId(), cmd.sagaId(),
                                        cmd.reason() != null ? cmd.reason() : "SAGA_COMPENSATION"
                                ),
                                principal, cmd.sagaId(), traceId
                        );

                        SagaContracts.SagaReplyMessage released = new SagaContracts.SagaReplyMessage(
                                UUID.randomUUID(), cmd.sagaId(), cmd.reservationId(), regNum,
                                "RELEASED", null, cmd.reason(), stored.version(), Instant.now()
                        );
                        finalizeInboxAndOutbox(
                                messageId, released, AircraftSagaRabbitMQConfig.RK_REPLY_RELEASED,
                                traceId, traceparent, principal
                        );
                        log.info("Saga compensation executed (ReservationReleased) sagaId={} aircraft={} version={}",
                                cmd.sagaId(), regNum, stored.version());
                        return released;
                    });

                    if (reply != null) {
                        metrics.recordOutcome("release", reply.status(), reply.reasonCode(), System.nanoTime() - startNanos);
                    }
                    return reply;
                } catch (ConcurrencyConflictException ex) {
                    if (attempt >= MAX_OCC_RETRIES) {
                        metrics.recordOutcome("release", "ERROR", "OCC_EXHAUSTED", System.nanoTime() - startNanos);
                        throw ex;
                    }
                    log.warn("Concurrent release OCC conflict on aircraft={} sagaId={} (attempt {}/{}) — retrying",
                            regNum, cmd.sagaId(), attempt, MAX_OCC_RETRIES);
                }
            }
        } finally {
            restoreMdc("sagaId", prevSaga);
        }
    }

    private boolean tryClaimMessage(String messageId, String consumerName, String sagaId) {
        int inserted = jdbcTemplate.update(
                """
                INSERT INTO processed_messages (message_id, consumer_name, saga_id, result_status, processed_at)
                VALUES (?, ?, ?, 'PROCESSING', ?)
                ON CONFLICT (message_id) DO NOTHING
                """,
                messageId, consumerName, sagaId, Timestamp.from(Instant.now())
        );
        return inserted == 1;
    }

    private void finalizeInboxAndOutbox(
            String inboxMessageId,
            SagaContracts.SagaReplyMessage reply,
            String routingKey,
            String traceId,
            String traceparent,
            String actorId) {

        String json = jsonMapper.writeValueAsString(reply);

        jdbcTemplate.update(
                """
                UPDATE processed_messages
                SET result_status = ?, result_payload = CAST(? AS jsonb)
                WHERE message_id = ?
                """,
                reply.status(), json, inboxMessageId
        );

        jdbcTemplate.update(
                """
                INSERT INTO outbox_messages (
                    message_id, exchange_name, routing_key, saga_id, trace_id, traceparent, actor_id, payload, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?)
                """,
                reply.messageId().toString(), sagaExchange, routingKey,
                reply.sagaId(), traceId, traceparent, actorId, json, Timestamp.from(Instant.now())
        );
    }

    private void restoreMdc(String key, String previous) {
        if (previous == null) {
            MDC.remove(key);
        } else {
            MDC.put(key, previous);
        }
    }
}