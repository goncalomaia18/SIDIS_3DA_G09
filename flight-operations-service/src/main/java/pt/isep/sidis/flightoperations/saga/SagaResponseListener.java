package pt.isep.sidis.flightoperations.saga;

import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.rabbit.annotation.RabbitListener;

import org.springframework.stereotype.Component;

import pt.isep.sidis.flightoperations.messaging.RabbitMQConfig;

import java.util.Map;
import java.util.UUID;

@Component
public class SagaResponseListener {

    private final ScheduleFlightSagaOrchestrator orchestrator;

    public SagaResponseListener(
            ScheduleFlightSagaOrchestrator orchestrator) {

        this.orchestrator = orchestrator;
    }

    @RabbitListener(queues = RabbitMQConfig.SAGA_RESPONSE_QUEUE)
    public void handle(Map<String, Object> payload) {

        SagaMessages.TransactionResponse response;

        try {

            String accepted = requiredField(
                    payload, "accepted");

            if (!"true".equalsIgnoreCase(accepted) &&
                    !"false".equalsIgnoreCase(accepted)) {

                throw new IllegalArgumentException(
                        "Invalid accepted value");
            }

            response = new SagaMessages.TransactionResponse(

                    UUID.fromString(
                            requiredField(payload, "sagaId")),

                    requiredField(payload, "messageId"),

                    requiredField(payload, "transaction"),

                    Boolean.parseBoolean(accepted),

                    payload.get("reason") != null
                            ? payload.get("reason").toString()
                            : null
            );

        } catch (IllegalArgumentException exception) {

            throw new AmqpRejectAndDontRequeueException(
                    "Invalid saga response",
                    exception);
        }

        if ("T2".equalsIgnoreCase(response.transaction())) {

            orchestrator.handleT2(response);

        } else if ("T3".equalsIgnoreCase(response.transaction())) {

            orchestrator.handleT3(response);

        } else if ("T2_RELEASE".equalsIgnoreCase(
                response.transaction())) {

            orchestrator.handleT2Release(response);

        } else {

            throw new AmqpRejectAndDontRequeueException(
                    "Unknown saga transaction: " +
                            response.transaction());
        }
    }

    private String requiredField(
            Map<String, Object> payload,
            String field) {

        if (payload == null ||
                payload.get(field) == null ||
                payload.get(field).toString().isBlank()) {

            throw new IllegalArgumentException(
                    "Missing saga response field: " + field);
        }

        return payload.get(field).toString();
    }
}