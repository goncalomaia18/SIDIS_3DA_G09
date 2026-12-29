package pt.isep.sidis.aircraftmaintenance.saga;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

@Component
public class AircraftSagaConsumer {

    private static final Logger log = LoggerFactory.getLogger(AircraftSagaConsumer.class);

    private final AircraftSagaService sagaService;
    private final ObjectProvider<Tracer> tracerProvider;

    public AircraftSagaConsumer(
            AircraftSagaService sagaService,
            ObjectProvider<Tracer> tracerProvider) {
        this.sagaService = sagaService;
        this.tracerProvider = tracerProvider;
    }

    @RabbitListener(
            queues = "${sidis.rabbitmq.saga.reserve.queue}",
            containerFactory = "sagaRabbitListenerContainerFactory"
    )
    public void onReserveCommand(SagaContracts.ReserveAircraftCommand cmd, Message rawMessage) {
        String actorId = headerOrDefault(rawMessage, "actorId", cmd.actorId());
        String traceId = headerOrDefault(rawMessage, "traceId", currentTraceId());
        String traceparent = AircraftSagaTraceContext.captureTraceparent(
                headerOrDefault(rawMessage, "traceparent", null));
        String sagaId = headerOrDefault(rawMessage, "sagaId", cmd.sagaId());

        String prevSaga = MDC.get("sagaId");
        if (sagaId != null && !sagaId.isBlank()) {
            MDC.put("sagaId", sagaId);
            tagCurrentSpan("saga.id", sagaId);
        }
        try {
            log.info("AMQP reserve command received sagaId={} aircraft={} reservationId={}",
                    sagaId, cmd.registrationNumber(), cmd.reservationId());
            sagaService.handleReserve(cmd, actorId, traceId, traceparent);
        } finally {
            restoreMdc("sagaId", prevSaga);
        }
    }

    @RabbitListener(
            queues = "${sidis.rabbitmq.saga.release.queue}",
            containerFactory = "sagaRabbitListenerContainerFactory"
    )
    public void onReleaseCommand(SagaContracts.ReleaseAircraftReservationCommand cmd, Message rawMessage) {
        String actorId = headerOrDefault(rawMessage, "actorId", cmd.actorId());
        String traceId = headerOrDefault(rawMessage, "traceId", currentTraceId());
        String traceparent = AircraftSagaTraceContext.captureTraceparent(
                headerOrDefault(rawMessage, "traceparent", null));
        String sagaId = headerOrDefault(rawMessage, "sagaId", cmd.sagaId());

        String prevSaga = MDC.get("sagaId");
        if (sagaId != null && !sagaId.isBlank()) {
            MDC.put("sagaId", sagaId);
            tagCurrentSpan("saga.id", sagaId);
        }
        try {
            log.info("AMQP release command received sagaId={} aircraft={} reservationId={}",
                    sagaId, cmd.registrationNumber(), cmd.reservationId());
            sagaService.handleRelease(cmd, actorId, traceId, traceparent);
        } finally {
            restoreMdc("sagaId", prevSaga);
        }
    }

    private void tagCurrentSpan(String key, String value) {
        Tracer tracer = tracerProvider.getIfAvailable();
        if (tracer != null) {
            Span span = tracer.currentSpan();
            if (span != null) {
                span.tag(key, value);
            }
        }
    }

    private String currentTraceId() {
        Tracer tracer = tracerProvider.getIfAvailable();
        if (tracer != null && tracer.currentSpan() != null && tracer.currentSpan().context() != null) {
            return tracer.currentSpan().context().traceId();
        }
        return MDC.get("traceId");
    }

    private String headerOrDefault(Message message, String key, String fallback) {
        if (message == null || message.getMessageProperties() == null) {
            return fallback;
        }
        Object val = message.getMessageProperties().getHeader(key);
        return (val != null && !val.toString().isBlank()) ? val.toString() : fallback;
    }

    private void restoreMdc(String key, String previous) {
        if (previous == null) {
            MDC.remove(key);
        } else {
            MDC.put(key, previous);
        }
    }
}