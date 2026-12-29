package pt.isep.sidis.flightoperations.saga;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;

import java.util.HashMap;
import java.util.Map;

/**
 * Durable W3C context across the transactional outbox boundary.
 * Only tracing metadata is persisted, never tokens or user credentials.
 */
record SagaTraceContext(String traceParent, String traceState) {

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

    static SagaTraceContext capture() {
        Map<String, String> headers = new HashMap<>();
        W3C.inject(Context.current(), headers, Map::put);
        return new SagaTraceContext(headers.get("traceparent"), headers.get("tracestate"));
    }

    // Prefer a reply's actual span, but only when it belongs to the original trace.
    // Older SAGA rows without context can still be processed normally.
    static SagaTraceContext forSaga(SagaTraceContext original) {
        SpanContext root = Span.fromContext(original.extract()).getSpanContext();
        SpanContext current = Span.current().getSpanContext();

        if (!root.isValid() || (current.isValid()
                && root.getTraceId().equals(current.getTraceId()))) {
            return capture();
        }

        return original;
    }

    Scope restore() {
        Context extracted = extract();
        if (Span.fromContext(extracted).getSpanContext().isValid()) {
            return extracted.makeCurrent();
        }
        return Context.current().makeCurrent();
    }

    Map<String, String> headers() {
        Map<String, String> headers = new HashMap<>();
        if (traceParent != null) {
            headers.put("traceparent", traceParent);
        }
        if (traceState != null) {
            headers.put("tracestate", traceState);
        }
        return headers;
    }

    private Context extract() {
        return W3C.extract(Context.root(), headers(), GETTER);
    }
}
