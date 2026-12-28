package pt.isep.sidis.airportsroutes.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;
import pt.isep.sidis.airportsroutes.application.SlotReservationSagaService;
import pt.isep.sidis.airportsroutes.messaging.saga.ReleaseSlotCommand;
import pt.isep.sidis.airportsroutes.messaging.saga.ReserveRouteAndSlotCommand;
import pt.isep.sidis.airportsroutes.messaging.saga.RouteAndSlotReply;

@Component
public class SlotReservationSagaConsumer {

    private static final Logger log = LoggerFactory.getLogger(SlotReservationSagaConsumer.class);

    private final SlotReservationSagaService sagaService;
    private final RabbitTemplate rabbitTemplate;

    public SlotReservationSagaConsumer(SlotReservationSagaService sagaService, RabbitTemplate rabbitTemplate) {
        this.sagaService = sagaService;
        this.rabbitTemplate = rabbitTemplate;
    }

    @RabbitListener(queues = RabbitMQConfig.T2_RESERVE_QUEUE)
    public void handleReserveSlotCommand(
            ReserveRouteAndSlotCommand command,
            @Header(name = AmqpHeaders.MESSAGE_ID, required = false) String messageId) {
        try {
            if (command.sagaId() != null) {
                MDC.put("sagaId", command.sagaId());
            }
            log.info("[SAGA-T2] Recebido comando ReserveRouteAndSlotCommand: sagaId={}, routeId={}, departureTime={}",
                    command.sagaId(), command.routeId(), command.departureTime());

            RouteAndSlotReply reply = sagaService.reserveRouteAndSlot(command, messageId);

            rabbitTemplate.convertAndSend(
                    RabbitMQConfig.SAGA_EXCHANGE,
                    RabbitMQConfig.T2_REPLY_ROUTING_KEY,
                    reply
            );
            log.info("[SAGA-T2] Publicada resposta T2: sagaId={}, success={}, status={}",
                    reply.sagaId(), reply.success(), reply.status());
        } finally {
            MDC.remove("sagaId");
        }
    }

    @RabbitListener(queues = RabbitMQConfig.T2_COMPENSATE_QUEUE)
    public void handleReleaseSlotCommand(
            ReleaseSlotCommand command,
            @Header(name = AmqpHeaders.MESSAGE_ID, required = false) String messageId) {
        try {
            if (command.sagaId() != null) {
                MDC.put("sagaId", command.sagaId());
            }
            log.info("[SAGA-T2-COMPENSATE] Recebido comando ReleaseSlotCommand: sagaId={}",
                    command.sagaId());

            RouteAndSlotReply reply = sagaService.releaseSlot(command, messageId);

            rabbitTemplate.convertAndSend(
                    RabbitMQConfig.SAGA_EXCHANGE,
                    RabbitMQConfig.T2_REPLY_ROUTING_KEY,
                    reply
            );
        } finally {
            MDC.remove("sagaId");
        }
    }
}