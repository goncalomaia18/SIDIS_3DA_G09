package pt.isep.sidis.flightoperations.saga;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import pt.isep.sidis.flightoperations.messaging.RabbitMQConfig;

import java.util.UUID;

@Component
public class SagaResponseListener {

    private final ScheduleFlightSagaOrchestrator orchestrator;
    private final ObjectMapper objectMapper;

    public SagaResponseListener(ScheduleFlightSagaOrchestrator orchestrator,
                                ObjectMapper objectMapper) {
        this.orchestrator = orchestrator;
        this.objectMapper = objectMapper;
    }

    // Consume raw JSON so the sender's Java class/type headers are not required locally.
    @RabbitListener(
            queues = RabbitMQConfig.SAGA_RESPONSE_QUEUE,
            messageConverter = "sagaRawMessageConverter"
    )
    public void handle(Message message) {
        SagaMessages.TransactionResponse response;
        try {
            response = decode(message.getMessageProperties().getReceivedRoutingKey(),
                    objectMapper.readTree(message.getBody()));
        } catch (Exception exception) {
            throw new AmqpRejectAndDontRequeueException("Invalid saga response", exception);
        }

        // Do not catch transient database failures here: broker redelivery is needed.
        try {
            switch (response.transaction()) {
                case "T2" -> orchestrator.handleT2(response);
                case "T3" -> orchestrator.handleT3(response);
                case "T2_RELEASE" -> orchestrator.handleT2Release(response);
                default -> throw new AmqpRejectAndDontRequeueException("Unknown saga transaction");
            }
        } catch (IllegalArgumentException exception) {
            // Invalid correlation is permanent, not a transient database failure.
            throw new AmqpRejectAndDontRequeueException("Invalid saga correlation", exception);
        }
    }

    private SagaMessages.TransactionResponse decode(String routingKey, JsonNode payload) {
        UUID sagaId = UUID.fromString(required(payload, "sagaId"));
        String messageId = required(payload, "messageId");
        String status = required(payload, "status");

        if (SagaMessages.T2_REPLY.equals(routingKey)) {
            JsonNode success = payload.get("success");
            if (success == null || !success.isBoolean()) {
                throw new IllegalArgumentException("Invalid T2 success field");
            }
            boolean accepted = success.asBoolean();
            String transaction;
            if ("RELEASED".equals(status) && accepted) {
                transaction = "T2_RELEASE";
            } else if (("RESERVED".equals(status) && accepted)
                    || (("REJECTED".equals(status) || "ALREADY_RELEASED".equals(status)) && !accepted)) {
                transaction = "T2";
            } else {
                throw new IllegalArgumentException("Unexpected T2 response status");
            }
            JsonNode duration = payload.get("estimatedFlightTime");
            Integer minutes = duration != null && duration.isIntegralNumber()
                    && duration.canConvertToInt() ? duration.asInt() : null;

            return new SagaMessages.TransactionResponse(sagaId, messageId, transaction,
                    accepted, optional(payload, "failureReason"), minutes,
                    UUID.fromString(required(payload, "flightId")), null, null);
        }

        if ((SagaMessages.T3_RESERVED.equals(routingKey) && "RESERVED".equals(status))
                || (SagaMessages.T3_REJECTED.equals(routingKey) && "REJECTED".equals(status))) {
            return new SagaMessages.TransactionResponse(sagaId, messageId, "T3",
                    "RESERVED".equals(status), optional(payload, "reason"), null, null,
                    required(payload, "reservationId"), required(payload, "registrationNumber"));
        }

        throw new IllegalArgumentException("Unexpected saga reply routing key or status");
    }

    private String required(JsonNode payload, String field) {
        String value = optional(payload, field);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing saga response field: " + field);
        }
        return value;
    }

    private String optional(JsonNode payload, String field) {
        JsonNode node = payload == null ? null : payload.get(field);
        return node != null && node.isTextual() ? node.asText() : null;
    }
}
