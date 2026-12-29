package pt.isep.sidis.aircraftmaintenance.saga;

import io.opentelemetry.context.Scope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

@Component
public class OutboxPublisherScheduler {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisherScheduler.class);

    private final JdbcTemplate jdbcTemplate;
    private final RabbitTemplate rabbitTemplate;

    public OutboxPublisherScheduler(JdbcTemplate jdbcTemplate, RabbitTemplate rabbitTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.rabbitTemplate = rabbitTemplate;
    }

    @Scheduled(fixedDelayString = "${sidis.outbox.poll-ms:500}")
    @Transactional
    public void publishPending() {
        List<OutboxRow> rows = jdbcTemplate.query(
                """
                SELECT id, message_id, exchange_name, routing_key, saga_id, trace_id, traceparent, actor_id,
                       payload::text AS payload_text
                FROM outbox_messages
                WHERE published_at IS NULL
                ORDER BY id ASC
                LIMIT 20
                FOR UPDATE SKIP LOCKED
                """,
                (rs, rowNum) -> new OutboxRow(
                        rs.getLong("id"),
                        rs.getString("message_id"),
                        rs.getString("exchange_name"),
                        rs.getString("routing_key"),
                        rs.getString("saga_id"),
                        rs.getString("trace_id"),
                        rs.getString("traceparent"),
                        rs.getString("actor_id"),
                        rs.getString("payload_text")
                )
        );

        for (OutboxRow row : rows) {
            try (Scope ignored = AircraftSagaTraceContext.restore(row.traceparent())) {
                MessageProperties props = new MessageProperties();
                props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
                props.setMessageId(row.messageId());
                if (row.sagaId() != null) props.setHeader("sagaId", row.sagaId());
                if (row.traceId() != null) props.setHeader("traceId", row.traceId());
                if (row.traceparent() != null) props.setHeader("traceparent", row.traceparent());
                if (row.actorId() != null) props.setHeader("actorId", row.actorId());

                Message msg = new Message(row.payload().getBytes(StandardCharsets.UTF_8), props);
                rabbitTemplate.send(row.exchangeName(), row.routingKey(), msg);

                jdbcTemplate.update(
                        "UPDATE outbox_messages SET published_at = ? WHERE id = ?",
                        Timestamp.from(Instant.now()), row.id()
                );
                log.info("Outbox message published id={} routingKey={} sagaId={}",
                        row.id(), row.routingKey(), row.sagaId());
            } catch (Exception ex) {
                jdbcTemplate.update(
                        "UPDATE outbox_messages SET attempts = attempts + 1 WHERE id = ?",
                        row.id()
                );
                log.error("Failed to publish outbox message id={} routingKey={}", row.id(), row.routingKey(), ex);
            }
        }
    }

    private record OutboxRow(
            long id,
            String messageId,
            String exchangeName,
            String routingKey,
            String sagaId,
            String traceId,
            String traceparent,
            String actorId,
            String payload
    ) {}
}