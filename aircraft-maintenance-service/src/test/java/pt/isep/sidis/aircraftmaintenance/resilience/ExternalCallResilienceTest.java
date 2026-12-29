package pt.isep.sidis.aircraftmaintenance.resilience;

import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ExternalCallResilienceTest {
    private static final String RETRY = "resilience4j.retry.instances.external.";
    private static final String TIMEOUT = "resilience4j.timelimiter.instances.external.";
    private static final String BULKHEAD = "resilience4j.bulkhead.instances.external.";

    private ExternalCallResilience create(MockEnvironment env, SimpleMeterRegistry meters) {
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        beans.registerSingleton("meters", meters);
        return new ExternalCallResilience(env, beans.getBeanProvider(io.micrometer.core.instrument.MeterRegistry.class),
                beans.getBeanProvider(Tracer.class));
    }

    private MockEnvironment fastRetry() {
        return new MockEnvironment()
                .withProperty(RETRY + "wait-duration", "1ms")
                .withProperty(RETRY + "enable-exponential-backoff", "false")
                .withProperty(RETRY + "enable-randomized-wait", "false");
    }

    @Test
    void retriesOnlyOnceThenSucceeds() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        try (ExternalCallResilience resilience = create(fastRetry(), meters)) {
            AtomicInteger attempts = new AtomicInteger();
            assertEquals("ok", resilience.execute("aircraft-maintenance", () -> {
                if (attempts.incrementAndGet() == 1) {
                    throw new IllegalStateException("temporary unavailable");
                }
                return "ok";
            }));
            assertEquals(2, attempts.get());
            assertEquals(Duration.ofMillis(850), resilience.timeout());
        }
    }

    @Test
    void failureDoesNotExceedTwoAttemptsAndNotFoundIsNotRetried() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        try (ExternalCallResilience resilience = create(fastRetry(), meters)) {
            AtomicInteger attempts = new AtomicInteger();
            assertThrows(IllegalStateException.class, () -> resilience.execute("aircraft-maintenance", () -> {
                attempts.incrementAndGet();
                throw new IllegalStateException("unavailable");
            }));
            assertEquals(2, attempts.get());
            attempts.set(0);
            assertThrows(IllegalArgumentException.class, () -> resilience.execute("airports-routes", () -> {
                attempts.incrementAndGet();
                throw new IllegalArgumentException("not found");
            }));
            assertEquals(1, attempts.get());
        }
    }

    @Test
    void breakerOpensAfterNineteenCallsWithSixtyPercentFailureThreshold() {
        MockEnvironment env = fastRetry().withProperty(RETRY + "max-attempts", "1");
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        try (ExternalCallResilience resilience = create(env, meters)) {
            for (int i = 0; i < 7; i++) {
                assertEquals("ok", resilience.execute("aircraft-maintenance", () -> "ok"));
            }
            for (int i = 0; i < 12; i++) {
                assertThrows(IllegalStateException.class,
                        () -> resilience.execute("aircraft-maintenance", () -> {
                            throw new IllegalStateException("unavailable");
                        }));
            }
            assertThrows(CallNotPermittedException.class, () ->
                    resilience.execute("aircraft-maintenance", () -> fail("Open circuit executed a remote call")));
            // Independent dependency is still available.
            assertEquals("ok", resilience.execute("airports-routes", () -> "ok"));
        }
    }

    @Test
    void timeoutCancelsSlowCall() {
        MockEnvironment env = fastRetry()
                .withProperty(RETRY + "max-attempts", "1")
                .withProperty(TIMEOUT + "timeout-duration", "250ms");
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        try (ExternalCallResilience resilience = create(env, meters)) {
            CountDownLatch cancelled = new CountDownLatch(1);
            IllegalStateException error = assertThrows(IllegalStateException.class, () ->
                    resilience.execute("aircraft-maintenance", () -> {
                        try {
                            Thread.sleep(5000);
                            return "too late";
                        } catch (InterruptedException interrupted) {
                            cancelled.countDown();
                            throw interrupted;
                        }
                    }));
            assertInstanceOf(TimeoutException.class, error.getCause());
            // Cancellation is requested on the worker; the caller does not wait 5 seconds.
            try {
                assertTrue(cancelled.await(2, TimeUnit.SECONDS));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                fail(interrupted);
            }
        }
    }

    @Test
    void bulkheadRejectsConcurrentCallsBeyondConfiguredLimit() throws Exception {
        MockEnvironment env = fastRetry()
                .withProperty(BULKHEAD + "max-concurrent-calls", "1")
                .withProperty(BULKHEAD + "max-wait-duration", "10ms")
                .withProperty(TIMEOUT + "timeout-duration", "5s");

        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        try (ExternalCallResilience resilience = create(env, meters)) {
            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            var caller = Executors.newSingleThreadExecutor();
            try {
                var first = caller.submit(() -> resilience.execute("aircraft-maintenance", () -> {
                    started.countDown();
                    release.await();
                    return "ok";
                }));
                assertTrue(started.await(2, TimeUnit.SECONDS));
                assertThrows(BulkheadFullException.class, () ->
                        resilience.execute("aircraft-maintenance", () -> fail("Bulkhead did not reject")));
                release.countDown();
                assertEquals("ok", first.get(2, TimeUnit.SECONDS));
            } finally {
                release.countDown();
                caller.shutdownNow();
            }
        }
    }
}
