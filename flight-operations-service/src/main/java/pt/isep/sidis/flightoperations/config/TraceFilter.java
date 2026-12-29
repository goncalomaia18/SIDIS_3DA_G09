package pt.isep.sidis.flightoperations.config;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

@Component
@Order(1)
public class TraceFilter extends OncePerRequestFilter {

    private static final Logger logger =
            LoggerFactory.getLogger(TraceFilter.class);

    private final ObjectProvider<Tracer> tracerProvider;

    public TraceFilter(ObjectProvider<Tracer> tracerProvider) {
        this.tracerProvider = tracerProvider;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain)
            throws ServletException, IOException {

        long start = System.currentTimeMillis();

        Tracer tracer = tracerProvider.getIfAvailable();
        Span span = tracer != null ? tracer.currentSpan() : null;

        String previousSagaId = MDC.get("sagaId");
        String sagaId = request.getHeader("X-Saga-Id");

        if (span != null) {
            response.setHeader(
                    "X-Trace-Id",
                    span.context().traceId()
            );
        }

        if (sagaId != null && !sagaId.isBlank()) {
            MDC.put("sagaId", sagaId);

            if (span != null) {
                span.tag("saga.id", sagaId);
            }
        }

        try {
            filterChain.doFilter(request, response);
        } finally {

            if (request.getRequestURI().startsWith("/api/")) {
                logger.info(
                        "HTTP method={} uri={} status={} durationMs={}",
                        request.getMethod(),
                        request.getRequestURI(),
                        response.getStatus(),
                        System.currentTimeMillis() - start
                );
            }

            if (previousSagaId == null) {
                MDC.remove("sagaId");
            } else {
                MDC.put("sagaId", previousSagaId);
            }
        }
    }
}