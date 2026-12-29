package pt.isep.sidis.aircraftmaintenance.resilience;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.micrometer.tagged.TaggedBulkheadMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedRetryMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedTimeLimiterMetrics;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import io.micrometer.context.ContextSnapshotFactory;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Programmatic resilience, independent of Spring AOP/Boot 3 auto-configuration.
 * Each dependency has its own circuit, retry, time limiter and semaphore.
 */
@Component
public class ExternalCallResilience implements AutoCloseable {

    private final RetryRegistry retries;
    private final CircuitBreakerRegistry breakers;
    private final TimeLimiterRegistry timeLimiters;
    private final BulkheadRegistry bulkheads;
    private final ExecutorService executor;
    private final ContextSnapshotFactory snapshots = ContextSnapshotFactory.builder().build();
    private final Duration timeout;
    private final ObjectProvider<Tracer> tracerProvider;

    public ExternalCallResilience(Environment env, ObjectProvider<MeterRegistry> meterProvider, ObjectProvider<Tracer> tracerProvider) {
        this.tracerProvider = tracerProvider;
        Duration wait = duration(env, "retry", "wait-duration", "200ms");
        double multiplier = env.getProperty(key("retry", "exponential-backoff-multiplier"), Double.class, 2.0);
        double randomFactor = env.getProperty(key("retry", "randomized-wait-factor"), Double.class, 0.5);

        RetryConfig.Builder<Object> retryBuilder = RetryConfig.custom()
                .maxAttempts(env.getProperty(key("retry", "max-attempts"), Integer.class, 2))
                .retryOnException(error -> !isNonRetryable(error));
        boolean exponential = env.getProperty(key("retry", "enable-exponential-backoff"), Boolean.class, true);
        boolean random = env.getProperty(key("retry", "enable-randomized-wait"), Boolean.class, true);
        if (exponential && random) {
            retryBuilder.intervalFunction(IntervalFunction.ofExponentialRandomBackoff(wait.toMillis(), multiplier, randomFactor));
        } else if (exponential) {
            retryBuilder.intervalFunction(IntervalFunction.ofExponentialBackoff(wait.toMillis(), multiplier));
        } else if (random) {
            retryBuilder.intervalFunction(IntervalFunction.ofRandomized(wait.toMillis(), randomFactor));
        } else {
            retryBuilder.waitDuration(wait);
        }
        retries = RetryRegistry.of(retryBuilder.build());

        breakers = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
                .failureRateThreshold(env.getProperty(key("circuitbreaker", "failure-rate-threshold"), Float.class, 60f))
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(env.getProperty(key("circuitbreaker", "sliding-window-size"), Integer.class, 19))
                .minimumNumberOfCalls(env.getProperty(key("circuitbreaker", "minimum-number-of-calls"), Integer.class, 19))
                .waitDurationInOpenState(duration(env, "circuitbreaker", "wait-duration-in-open-state", "10s"))
                .ignoreExceptions(IllegalArgumentException.class, RejectedExecutionException.class)
                .build());

        timeout = duration(env, "timelimiter", "timeout-duration", "850ms");
        timeLimiters = TimeLimiterRegistry.of(TimeLimiterConfig.custom()
                .timeoutDuration(timeout)
                .cancelRunningFuture(true)
                .build());

        int concurrent = env.getProperty(key("bulkhead", "max-concurrent-calls"), Integer.class, 10);
        bulkheads = BulkheadRegistry.of(BulkheadConfig.custom()
                .maxConcurrentCalls(concurrent)
                .maxWaitDuration(duration(env, "bulkhead", "max-wait-duration", "100ms"))
                .build());

        // Bounded workers AND bounded queue: a slow downstream cannot create unlimited threads.
        // Separate pool per application instance; socket timeouts also bound network operations.
        executor = new ThreadPoolExecutor(concurrent, concurrent, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(concurrent), new ThreadPoolExecutor.AbortPolicy());

        meterProvider.ifAvailable(meters -> {
            TaggedRetryMetrics.ofRetryRegistry(retries).bindTo(meters);
            TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(breakers).bindTo(meters);
            TaggedTimeLimiterMetrics.ofTimeLimiterRegistry(timeLimiters).bindTo(meters);
            TaggedBulkheadMetrics.ofBulkheadRegistry(bulkheads).bindTo(meters);
        });
    }

    public Duration timeout() {
        return timeout;
    }

    public <T> T execute(String dependency, Callable<T> action) {
        // Retry counts a total of two attempts (including the first call).
        // Each attempt is independently limited, observed and recorded by its circuit breaker.
        Callable<T> timed = () -> {
            Tracer tracer = tracerProvider.getIfAvailable();
            Span parent = tracer == null ? null : tracer.currentSpan();
            RequestAttributes request = RequestContextHolder.getRequestAttributes();
            SecurityContext security = SecurityContextHolder.getContext();
            Callable<T> inTrace = () -> {
                RequestAttributes previousRequest = RequestContextHolder.getRequestAttributes();
                SecurityContext previousSecurity = SecurityContextHolder.getContext();
                try {
                    RequestContextHolder.setRequestAttributes(request);
                    SecurityContextHolder.setContext(security);
                    if (tracer == null || parent == null) {
                        return action.call();
                    }
                    try (Tracer.SpanInScope scope = tracer.withSpan(parent)) {
                        return action.call();
                    }
                } finally {
                    RequestContextHolder.setRequestAttributes(previousRequest);
                    SecurityContextHolder.setContext(previousSecurity);
                }
            };
            return timeLimiters.timeLimiter(dependency).executeFutureSupplier(
                    () -> executor.submit(snapshots.captureAll().wrap(inTrace)));
        };
        Callable<T> guarded = CircuitBreaker.decorateCallable(breakers.circuitBreaker(dependency), timed);
        Callable<T> bounded = Bulkhead.decorateCallable(bulkheads.bulkhead(dependency), guarded);
        try {
            return Retry.decorateCallable(retries.retry(dependency), bounded).call();
        } catch (RuntimeException error) {
            throw error;
        } catch (Exception error) {
            if (error instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("External call failed: " + dependency, error);
        }
    }

    private static boolean isNonRetryable(Throwable error) {
        return error instanceof IllegalArgumentException
                || error instanceof CallNotPermittedException
                || error instanceof BulkheadFullException
                || error instanceof RejectedExecutionException
                || error instanceof InterruptedException;
    }

    private static String key(String pattern, String property) {
        return "resilience4j." + pattern + ".instances.external." + property;
    }

    private static Duration duration(Environment env, String pattern, String property, String fallback) {
        return DurationStyle.detectAndParse(env.getProperty(key(pattern, property), fallback));
    }

    @PreDestroy
    @Override
    public void close() {
        executor.shutdownNow();
    }
}
