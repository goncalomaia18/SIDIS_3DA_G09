package pt.isep.sidis.aircraftmaintenance.saga;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;

import java.util.HashMap;
import java.util.Map;

/**
 * Propagates traceparent across the asynchronous aircraft reply outbox.
 * Existing outbox rows without a valid traceparent remain publishable.
 */
final class AircraftSagaTraceContext {

    private static final W3CTraceContextPropagator W3C =
            W3CTraceContextPropagator.getInstance();

    private static final TextMapGetter<Map<String, String>> GETTER =
            new TextMapGetter<>() {
                @Override
                public Iterable<String> keys(Map<String, String> carrier) {
                    return carrier.keySet();
                }

                @Override
                public String get(Map<String, String> carrier, String key) {
                    return carrier == null ? null : carrier.get(key);
                }
            };

    private AircraftSagaTraceContext() {
    }

    static String captureTraceparent(String fallback) {
        Map<String, String> headers = new HashMap<>();
        W3C.inject(Context.current(), headers, Map::put);
        // Prefer the active consumer span, so the reply is its descendant.
        return headers.getOrDefault("traceparent", fallback);
    }

    static Scope restore(String traceparent) {
        if (traceparent == null || traceparent.isBlank()) {
            return Context.current().makeCurrent();
        }

        Context parent = W3C.extract(
                Context.root(), Map.of("traceparent", traceparent), GETTER);

        if (!Span.fromContext(parent).getSpanContext().isValid()) {
            return Context.current().makeCurrent();
        }

        return parent.makeCurrent();
    }
}
