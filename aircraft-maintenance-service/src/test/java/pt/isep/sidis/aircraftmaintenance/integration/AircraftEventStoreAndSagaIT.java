package pt.isep.sidis.aircraftmaintenance.integration;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import pt.isep.sidis.aircraftmaintenance.domain.AircraftStatus;
import pt.isep.sidis.aircraftmaintenance.eventsourcing.*;
import pt.isep.sidis.aircraftmaintenance.saga.AircraftSagaService;
import pt.isep.sidis.aircraftmaintenance.saga.SagaContracts;
import pt.isep.sidis.aircraftmaintenance.saga.SagaT3Metrics;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Execução (com PostgreSQL 17 ativo via docker compose up -d postgres):
 *   RUN_PG_IT=true mvn test -Dtest=AircraftEventStoreAndSagaIT
 * Opcionalmente definir IT_DB_URL, IT_DB_USER, IT_DB_PASS.
 */
@EnabledIfEnvironmentVariable(named = "RUN_PG_IT", matches = "true")
class AircraftEventStoreAndSagaIT {

    private static JdbcTemplate jdbc;
    private static AircraftEventStoreService eventStore;
    private static AircraftSagaService sagaService;

    @BeforeAll
    static void setUpDatabase() {
        String url = System.getenv().getOrDefault("IT_DB_URL", "jdbc:postgresql://localhost:5432/aircraft_db");
        String user = System.getenv().getOrDefault("IT_DB_USER", "aircraft");
        String pass = System.getenv().getOrDefault("IT_DB_PASS", "aircraft");

        DriverManagerDataSource ds = new DriverManagerDataSource(url, user, pass);
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").baselineOnMigrate(true).load().migrate();

        jdbc = new JdbcTemplate(ds);
        DataSourceTransactionManager txManager = new DataSourceTransactionManager(ds);
        JsonMapper jsonMapper = JsonMapper.builder().build();
        EventSerializer serializer = new EventSerializer(jsonMapper);
        SagaT3Metrics metrics = new SagaT3Metrics(new SimpleMeterRegistry());

        eventStore = new AircraftEventStoreService(jdbc, serializer, txManager);
        sagaService = new AircraftSagaService(eventStore, jdbc, jsonMapper, txManager, metrics, "saga.t3.exchange");
    }

    private String uniqueReg() {
        return "CS-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    }

    private StoredEvent register(String reg, String principal) {
        AircraftAggregateState empty = eventStore.loadCurrent(reg);
        return eventStore.append(
                empty,
                new AircraftDomainEvent.AircraftRegistered(
                        reg, "A320neo", LocalDate.of(2023, 6, 1), 180,
                        "https://img/a320.png", "Wi-Fi", "PW1100G"
                ),
                principal, null, "trace-reg"
        );
    }

    @Test
    void eventStoreIsAppendOnlyAndBlocksUpdateAndDelete() {
        String reg = uniqueReg();
        StoredEvent ev = register(reg, "admin-it");

        assertThrows(DataAccessException.class, () ->
                jdbc.update("UPDATE event_store SET principal = 'tampered' WHERE event_id = ?", ev.eventId()));
        assertThrows(DataAccessException.class, () ->
                jdbc.update("DELETE FROM event_store WHERE event_id = ?", ev.eventId()));
    }

    @Test
    void createsSnapshotEvery7EventsAndMatchesFullReplay() {
        String reg = uniqueReg();
        register(reg, "bootstrapper");
        assertEquals(0, eventStore.countSnapshots(reg));

        // 1 registo + 13 alternâncias ground/return = 14 eventos (snapshots em v7 e v14)
        for (int i = 2; i <= 14; i++) {
            final int idx = i;
            eventStore.appendWithRetry(reg, "engineer-it", null, "trace-" + idx, 5, s ->
                    (idx % 2 == 0)
                            ? new AircraftDomainEvent.AircraftGrounded(reg, "CHECK-" + idx)
                            : new AircraftDomainEvent.AircraftReturnedToService(reg, "OK-" + idx)
            );
            if (idx == 6) {
                assertEquals(0, eventStore.countSnapshots(reg));
            } else if (idx == 7) {
                assertEquals(1, eventStore.countSnapshots(reg));
            }
        }

        assertEquals(2, eventStore.countSnapshots(reg));

        AircraftAggregateState fromSnapshot = eventStore.loadCurrent(reg);
        AircraftAggregateState fullReplay = AircraftAggregateState.empty(reg);
        for (StoredEvent ev : eventStore.listEvents(reg)) {
            fullReplay.apply(ev.payload(), ev.version());
        }

        assertEquals(14L, fromSnapshot.getVersion());
        assertEquals(fullReplay.getVersion(), fromSnapshot.getVersion());
        assertEquals(fullReplay.getStatus(), fromSnapshot.getStatus());
    }

    @Test
    void temporalQueryLoadAtReconstructsPastStateAccurately() throws Exception {
        String reg = uniqueReg();
        Instant beforeReg = Instant.now().minusSeconds(5);
        StoredEvent e1 = register(reg, "planner-1");
        Thread.sleep(30);

        StoredEvent e2 = eventStore.append(
                eventStore.loadCurrent(reg),
                new AircraftDomainEvent.AircraftGrounded(reg, "UNSCHEDULED"),
                "engineer-1", null, "trace-g"
        );
        Thread.sleep(30);

        StoredEvent e3 = eventStore.append(
                eventStore.loadCurrent(reg),
                new AircraftDomainEvent.AircraftReturnedToService(reg, "FIXED"),
                "engineer-1", null, "trace-r"
        );

        assertTrue(eventStore.loadAt(reg, beforeReg).isEmpty());

        AircraftAggregateState atE1 = eventStore.loadAt(reg, e1.occurredAt()).orElseThrow();
        assertEquals(AircraftStatus.ACTIVE, atE1.getStatus());
        assertEquals(1L, atE1.getVersion());

        AircraftAggregateState atE2 = eventStore.loadAt(reg, e2.occurredAt()).orElseThrow();
        assertEquals(AircraftStatus.GROUNDED, atE2.getStatus());
        assertEquals(2L, atE2.getVersion());

        AircraftAggregateState atE3 = eventStore.loadAt(reg, e3.occurredAt()).orElseThrow();
        assertEquals(AircraftStatus.ACTIVE, atE3.getStatus());
        assertEquals(3L, atE3.getVersion());
    }

    @Test
    void optimisticConcurrencyRejectsStaleVersionAppend() {
        String reg = uniqueReg();
        register(reg, "admin-it");

        AircraftAggregateState readerA = eventStore.loadCurrent(reg);
        AircraftAggregateState readerB = eventStore.loadCurrent(reg);

        eventStore.append(readerA, new AircraftDomainEvent.AircraftGrounded(reg, "A"), "user-a", null, "t-a");

        assertThrows(ConcurrencyConflictException.class, () ->
                eventStore.append(readerB, new AircraftDomainEvent.AircraftGrounded(reg, "B"), "user-b", null, "t-b"));
    }

    @Test
    void twoConcurrentSagasForSameAircraftProduceExactlyOneReservedAndOneRejected() throws Exception {
        String reg = uniqueReg();
        register(reg, "admin-it");

        Instant start = Instant.parse("2026-12-28T10:00:00Z");
        Instant end = Instant.parse("2026-12-28T12:00:00Z");

        SagaContracts.ReserveAircraftCommand cmd1 = new SagaContracts.ReserveAircraftCommand(
                UUID.randomUUID(), "saga-c1-" + reg, "res-c1-" + reg, "TP1", reg, start, end, "planner-1");
        SagaContracts.ReserveAircraftCommand cmd2 = new SagaContracts.ReserveAircraftCommand(
                UUID.randomUUID(), "saga-c2-" + reg, "res-c2-" + reg, "TP2", reg, start, end, "planner-2");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch gate = new CountDownLatch(1);
        try {
            Future<SagaContracts.SagaReplyMessage> f1 = pool.submit(() -> {
                gate.await();
                return sagaService.handleReserve(cmd1, "planner-1", "trace-1", null);
            });
            Future<SagaContracts.SagaReplyMessage> f2 = pool.submit(() -> {
                gate.await();
                return sagaService.handleReserve(cmd2, "planner-2", "trace-2", null);
            });

            gate.countDown();
            List<String> statuses = List.of(f1.get(15, TimeUnit.SECONDS).status(), f2.get(15, TimeUnit.SECONDS).status());

            assertEquals(1, statuses.stream().filter("RESERVED"::equals).count());
            assertEquals(1, statuses.stream().filter("REJECTED"::equals).count());

            AircraftAggregateState finalState = eventStore.loadCurrent(reg);
            assertEquals(1, finalState.getReservations().size());
            assertEquals(2L, finalState.getVersion()); // 1 AircraftRegistered + 1 AircraftReserved
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void duplicateCommandIsIdempotentAndTurnaround38Vs39IsEnforcedViaSagaService() {
        String reg = uniqueReg();
        register(reg, "admin-it");

        UUID msgId = UUID.randomUUID();
        SagaContracts.ReserveAircraftCommand cmd = new SagaContracts.ReserveAircraftCommand(
                msgId, "saga-dup-" + reg, "res-dup-" + reg, "TP300", reg,
                Instant.parse("2026-12-28T10:00:00Z"),
                Instant.parse("2026-12-28T12:00:00Z"),
                "planner-1"
        );

        SagaContracts.SagaReplyMessage first = sagaService.handleReserve(cmd, "planner-1", "t1", null);
        SagaContracts.SagaReplyMessage second = sagaService.handleReserve(cmd, "planner-1", "t1", null);
        assertEquals("RESERVED", first.status());
        assertEquals("DUPLICATE_IGNORED", second.status());
        assertEquals(2L, eventStore.loadCurrent(reg).getVersion());

        // Turnaround 38 min -> REJECTED
        SagaContracts.SagaReplyMessage r38 = sagaService.handleReserve(
                new SagaContracts.ReserveAircraftCommand(
                        UUID.randomUUID(), "saga-38-" + reg, "res-38-" + reg, "TP301", reg,
                        Instant.parse("2026-12-28T12:38:00Z"),
                        Instant.parse("2026-12-28T14:00:00Z"),
                        "planner-1"
                ), "planner-1", "t2", null);
        assertEquals("REJECTED", r38.status());
        assertEquals("INSUFFICIENT_TURNAROUND", r38.reasonCode());

        // Turnaround 39 min -> RESERVED
        SagaContracts.SagaReplyMessage r39 = sagaService.handleReserve(
                new SagaContracts.ReserveAircraftCommand(
                        UUID.randomUUID(), "saga-39-" + reg, "res-39-" + reg, "TP302", reg,
                        Instant.parse("2026-12-28T12:39:00Z"),
                        Instant.parse("2026-12-28T14:00:00Z"),
                        "planner-1"
                ), "planner-1", "t3", null);
        assertEquals("RESERVED", r39.status());

        // Compensação + idempotência na segunda libertação
        SagaContracts.SagaReplyMessage rel1 = sagaService.handleRelease(
                new SagaContracts.ReleaseAircraftReservationCommand(
                        UUID.randomUUID(), "saga-39-" + reg, "res-39-" + reg, reg, "FLIGHT_CANCELLED", "planner-1"
                ), "planner-1", "t4", null);
        assertEquals("RELEASED", rel1.status());
        assertNull(rel1.reasonCode());

        SagaContracts.SagaReplyMessage rel2 = sagaService.handleRelease(
                new SagaContracts.ReleaseAircraftReservationCommand(
                        UUID.randomUUID(), "saga-39-" + reg, "res-39-" + reg, reg, "RETRY_RELEASE", "planner-1"
                ), "planner-1", "t5", null);
        assertEquals("RELEASED", rel2.status());
        assertEquals("ALREADY_RELEASED", rel2.reasonCode());
    }
}