package pt.isep.sidis.flightoperations.saga;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SagaTraceContextTest {
    private static final String ORIGINAL_TRACE = "11111111111111111111111111111111";
    private static final String OTHER_TRACE = "22222222222222222222222222222222";

    private Context context(String traceId, String spanId) {
        SpanContext span = SpanContext.create(traceId, spanId,
                TraceFlags.getSampled(),
                TraceState.builder().put("vendor", "value").build());
        return Context.root().with(Span.wrap(span));
    }

    @Test
    void restoresOriginalContextAndClosesScope() {
        SagaTraceContext saved;
        try (Scope ignored = context(ORIGINAL_TRACE, "1111111111111111").makeCurrent()) {
            saved = SagaTraceContext.capture();
        }
        try (Scope other = context(OTHER_TRACE, "2222222222222222").makeCurrent()) {
            assertEquals(saved, SagaTraceContext.forSaga(saved));
            try (Scope restored = saved.restore()) {
                assertEquals(ORIGINAL_TRACE, Span.current().getSpanContext().getTraceId());
                assertEquals("1111111111111111", Span.current().getSpanContext().getSpanId());
                assertEquals("value", Span.current().getSpanContext().getTraceState().get("vendor"));
            }
            assertEquals(OTHER_TRACE, Span.current().getSpanContext().getTraceId());
        }
    }

    @Test
    void usesReplySpanWhenItBelongsToTheOriginalTrace() {
        SagaTraceContext saved;
        try (Scope ignored = context(ORIGINAL_TRACE, "1111111111111111").makeCurrent()) {
            saved = SagaTraceContext.capture();
        }
        try (Scope ignored = context(ORIGINAL_TRACE, "3333333333333333").makeCurrent()) {
            assertEquals(SagaTraceContext.capture(), SagaTraceContext.forSaga(saved));
        }
    }

    @Test
    void missingLegacyContextDoesNotBreakPublishing() {
        try (Scope ignored = Context.root().makeCurrent();
             Scope restored = new SagaTraceContext(null, null).restore()) {
            assertFalse(Span.current().getSpanContext().isValid());
        }
    }
}
