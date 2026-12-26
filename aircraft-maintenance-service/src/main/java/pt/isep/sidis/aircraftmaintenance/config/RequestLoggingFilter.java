package pt.isep.sidis.aircraftmaintenance.config;

import io.micrometer.tracing.Tracer;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

@Component
public class RequestLoggingFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RequestLoggingFilter.class);
    private final ObjectProvider<Tracer> tracerProvider;

    public RequestLoggingFilter(ObjectProvider<Tracer> tracerProvider) {
        this.tracerProvider = tracerProvider;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri.startsWith("/actuator/health") || uri.startsWith("/actuator/prometheus");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        long startTime = System.currentTimeMillis();
        String sagaId = resolveSagaId(request);
        String prevSaga = MDC.get("sagaId");

        if (sagaId != null) {
            MDC.put("sagaId", sagaId);
            response.setHeader("X-Saga-Id", sagaId);
            tagCurrentSpan("saga.id", sagaId);
        }

        String traceId = currentTraceId();
        if (traceId != null) {
            response.setHeader("X-Trace-Id", traceId);
        }

        try {
            filterChain.doFilter(request, response);
        } finally {
            long duration = System.currentTimeMillis() - startTime;
            String query = request.getQueryString() != null ? "?" + request.getQueryString() : "";
            log.info("HTTP request method={} uri={} status={} durationMs={} sagaId={}",
                    request.getMethod(),
                    request.getRequestURI() + query,
                    response.getStatus(),
                    duration,
                    sagaId != null ? sagaId : "");

            if (prevSaga == null) {
                MDC.remove("sagaId");
            } else {
                MDC.put("sagaId", prevSaga);
            }
        }
    }

    private String resolveSagaId(HttpServletRequest request) {
        String header = request.getHeader("X-Saga-Id");
        if (header != null && !header.isBlank()) {
            return header.trim();
        }
        String param = request.getParameter("sagaId");
        return (param != null && !param.isBlank()) ? param.trim() : null;
    }

    private void tagCurrentSpan(String key, String value) {
        Tracer tracer = tracerProvider.getIfAvailable();
        if (tracer != null && tracer.currentSpan() != null) {
            tracer.currentSpan().tag(key, value);
        }
    }

    private String currentTraceId() {
        Tracer tracer = tracerProvider.getIfAvailable();
        if (tracer != null && tracer.currentSpan() != null && tracer.currentSpan().context() != null) {
            return tracer.currentSpan().context().traceId();
        }
        return MDC.get("traceId");
    }
}