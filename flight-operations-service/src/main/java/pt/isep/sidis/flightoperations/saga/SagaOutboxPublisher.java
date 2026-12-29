package pt.isep.sidis.flightoperations.saga;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.context.Scope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import pt.isep.sidis.flightoperations.messaging.RabbitMQConfig;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
public class SagaOutboxPublisher {

    private static final Logger logger =
            LoggerFactory.getLogger(SagaOutboxPublisher.class);

    private final SagaOutboxRepository repository;
    private final RabbitTemplate rabbitTemplate;

    @Value("${sidis.saga.outbox-confirm-timeout-ms:5000}")
    private long confirmTimeoutMs = 5000;

    @Value("${sidis.rabbitmq.aircraft-saga.exchange:saga.t3.exchange}")
    private String aircraftSagaExchange = "saga.t3.exchange";

    public SagaOutboxPublisher(
            SagaOutboxRepository repository,
            RabbitTemplate rabbitTemplate) {

        this.repository = repository;
        this.rabbitTemplate = rabbitTemplate;
    }

    @Scheduled(
            fixedDelayString =
                    "${sidis.saga.outbox-publish-delay-ms:1000}")
    @Transactional
    public void publishPending() {

        for (SagaOutbox entry :
                repository.findTop10ByStatusOrderByIdAsc(
                        SagaOutbox.OutboxStatus.PENDING)) {

            try (Scope ignored = entry.traceContext().restore()) {

                Message message = MessageBuilder
                        .withBody(entry.getPayload()
                                .getBytes(StandardCharsets.UTF_8))
                        .setContentType(
                                MessageProperties.CONTENT_TYPE_JSON)
                        .setDeliveryMode(
                                MessageDeliveryMode.PERSISTENT)
                        .setMessageId(
                                SagaMessages.commandId(entry.getSagaUuid(),
                                        entry.getRoutingKey()).toString())
                        .build();

                // Observation on RabbitTemplate will create a producer span
                // under the restored context and propagate its headers.
                message.getMessageProperties().setHeader("sagaId", entry.getSagaUuid().toString());
                SagaTraceContext.capture().headers().forEach(
                        message.getMessageProperties()::setHeader);
                SpanContext context = Span.current().getSpanContext();
                if (context.isValid()) {
                    message.getMessageProperties().setHeader("traceId", context.getTraceId());
                }

                CorrelationData correlationData =
                        new CorrelationData(
                                UUID.randomUUID().toString());

                rabbitTemplate.send(
                        SagaMessages.T3_RESERVE.equals(entry.getRoutingKey())
                                ? aircraftSagaExchange : RabbitMQConfig.SAGA_EXCHANGE_NAME,
                        entry.getRoutingKey(),
                        message,
                        correlationData);

                CorrelationData.Confirm confirm =
                        correlationData.getFuture().get(
                                confirmTimeoutMs,
                                TimeUnit.MILLISECONDS);

                // Verify that RabbitMQ accepted the publication.
                if (!confirm.ack()) {

                    entry.failed(
                            "RabbitMQ NACK: " + confirm.reason());

                    logger.warn(
                            "Saga {}: RabbitMQ rejected Outbox entry {}",
                            entry.getSagaUuid(),
                            entry.getId());

                    continue;
                }

                // Verify that RabbitMQ routed the message.
                if (correlationData.getReturned() != null) {

                    entry.failed(
                            "Message returned: " +
                                    correlationData.getReturned()
                                            .getReplyText());

                    logger.warn(
                            "Saga {}: Outbox entry {} was returned",
                            entry.getSagaUuid(),
                            entry.getId());

                    continue;
                }

                // Only mark as published after broker confirmation.
                entry.published();

                logger.info(
                        "Saga {}: Outbox entry {} published successfully",
                        entry.getSagaUuid(),
                        entry.getId());

            } catch (InterruptedException exception) {

                entry.failed("Publishing interrupted");

                Thread.currentThread().interrupt();

                return;

            } catch (Exception exception) {

                entry.failed(exception.getMessage());

                logger.error(
                        "Saga {}: Failed to publish Outbox entry {}",
                        entry.getSagaUuid(),
                        entry.getId(),
                        exception);
            }
        }
    }
}