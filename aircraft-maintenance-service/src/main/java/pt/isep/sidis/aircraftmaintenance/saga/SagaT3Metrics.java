package pt.isep.sidis.aircraftmaintenance.saga;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
public class SagaT3Metrics {

    private final MeterRegistry registry;

    public SagaT3Metrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void recordOutcome(String command, String outcome, String reasonCode, long durationNanos) {
        String safeReason = (reasonCode == null || reasonCode.isBlank()) ? "NONE" : reasonCode;

        Counter.builder("saga.t3.commands")
                .description("Total de comandos Saga T3 processados por resultado")
                .tag("command", command)
                .tag("outcome", outcome)
                .tag("reason", safeReason)
                .register(registry)
                .increment();

        Timer.builder("saga.t3.processing.duration")
                .description("Duração de processamento dos comandos Saga T3")
                .tag("command", command)
                .tag("outcome", outcome)
                .publishPercentileHistogram()
                .register(registry)
                .record(Duration.ofNanos(durationNanos));
    }
}