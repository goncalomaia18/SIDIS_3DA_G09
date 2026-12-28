package pt.isep.sidis.airportsroutes.saga;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Pageable;
import org.springframework.test.context.ActiveProfiles;
import pt.isep.sidis.airportsroutes.application.SlotReservationSagaService;
import pt.isep.sidis.airportsroutes.domain.Airport;
import pt.isep.sidis.airportsroutes.domain.AirportType;
import pt.isep.sidis.airportsroutes.domain.Coordinates;
import pt.isep.sidis.airportsroutes.domain.IATACode;
import pt.isep.sidis.airportsroutes.domain.Route;
import pt.isep.sidis.airportsroutes.domain.RouteId;
import pt.isep.sidis.airportsroutes.messaging.saga.ReleaseSlotCommand;
import pt.isep.sidis.airportsroutes.messaging.saga.ReserveRouteAndSlotCommand;
import pt.isep.sidis.airportsroutes.messaging.saga.RouteAndSlotReply;
import pt.isep.sidis.airportsroutes.readmodel.AirportReadModel;
import pt.isep.sidis.airportsroutes.repositories.AirportReadRepository;
import pt.isep.sidis.airportsroutes.repositories.AirportRepository;
import pt.isep.sidis.airportsroutes.repositories.RouteRepository;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class SlotReservationSagaTest {

    @Autowired
    private SlotReservationSagaService sagaService;

    @Autowired
    private RouteRepository routeRepository;

    @Autowired
    private AirportRepository airportRepository;

    @Autowired
    private AirportReadRepository airportReadRepository;

    private String testRouteId;

    @BeforeEach
    void setUpRoute() {
        Airport opo = airportRepository.findByIataCodeString("OPO").orElseGet(() ->
                new Airport(
                        new IATACode("OPO"),
                        "Francisco Sá Carneiro Airport",
                        "Porto",
                        "Portugal",
                        "Europe/Lisbon",
                        AirportType.INTERNATIONAL,
                        new Coordinates(41.2481, -8.6814)
                )
        );
        opo.updateHourlySlotCapacity(2);
        opo.addCertifiedCategory("CAT_C");
        opo.configureNightCurfew(LocalTime.of(23, 0), LocalTime.of(6, 0));
        opo = airportRepository.saveAndFlush(opo);

        Airport lis = airportRepository.findByIataCodeString("LIS").orElseGet(() ->
                new Airport(
                        new IATACode("LIS"),
                        "Humberto Delgado Airport",
                        "Lisbon",
                        "Portugal",
                        "Europe/Lisbon",
                        AirportType.INTERNATIONAL,
                        new Coordinates(38.7742, -9.1342)
                )
        );
        lis.updateHourlySlotCapacity(4);
        lis.addCertifiedCategory("CAT_C");
        lis.configureNightCurfew(LocalTime.of(23, 30), LocalTime.of(6, 0));
        lis = airportRepository.saveAndFlush(lis);

        if (airportReadRepository.findById("OPO").isEmpty()) {
            airportReadRepository.saveAndFlush(new AirportReadModel(
                    "OPO", "Francisco Sá Carneiro Airport", "Porto", "Portugal", "OPERATIONAL"
            ));
        }
        if (airportReadRepository.findById("LIS").isEmpty()) {
            airportReadRepository.saveAndFlush(new AirportReadModel(
                    "LIS", "Humberto Delgado Airport", "Lisbon", "Portugal", "OPERATIONAL"
            ));
        }

        testRouteId = "RT-TEST-" + UUID.randomUUID().toString().substring(0, 8);
        Route route = new Route(
                new RouteId(testRouteId),
                opo,
                lis,
                55,
                300.0,
                100
        );
        routeRepository.saveAndFlush(route);
    }

    @Test
    void testNightCurfewRejection_CrossingMidnight() {
        // OPO tem curfew configurado das 23:00 às 06:00 (Europe/Lisbon)
        // Partida às 23:30 hora local -> deve ser REJEITADA (R0)
        Instant departureDuringCurfew = ZonedDateTime.of(
                2026, 12, 20, 23, 30, 0, 0, ZoneId.of("Europe/Lisbon")
        ).toInstant();

        ReserveRouteAndSlotCommand cmd = new ReserveRouteAndSlotCommand(
                UUID.randomUUID().toString(),
                "SAGA-CURFEW-1",
                "FL-101",
                testRouteId,
                "CAT_C",
                departureDuringCurfew
        );

        RouteAndSlotReply reply = sagaService.reserveRouteAndSlot(cmd);
        assertFalse(reply.success());
        assertEquals("REJECTED", reply.status());
        assertTrue(reply.failureReason().contains("NIGHT_CURFEW_VIOLATION"));
    }

    @Test
    void testIdempotency_DuplicateMessageDoesNotConsumeExtraSlot() {
        Instant validDeparture = ZonedDateTime.of(
                2026, 12, 21, 10, 0, 0, 0, ZoneId.of("Europe/Lisbon")
        ).toInstant();

        String msgId = UUID.randomUUID().toString();
        String sagaId = "SAGA-IDEMP-" + UUID.randomUUID();

        ReserveRouteAndSlotCommand cmd = new ReserveRouteAndSlotCommand(
                msgId, sagaId, "FL-202", testRouteId, "CAT_C", validDeparture
        );

        RouteAndSlotReply first = sagaService.reserveRouteAndSlot(cmd);
        RouteAndSlotReply duplicate = sagaService.reserveRouteAndSlot(cmd);

        assertTrue(first.success());
        assertEquals(first.messageId(), duplicate.messageId());
        assertEquals("RESERVED", duplicate.status());

        // Compensação (libertação do slot)
        RouteAndSlotReply released = sagaService.releaseSlot(
                new ReleaseSlotCommand(UUID.randomUUID().toString(), sagaId, "FL-202", "T3 failed")
        );
        assertTrue(released.success());
        assertEquals("RELEASED", released.status());
    }

    @Test
    void testConcurrency_NeverExceedsHourlySlotCapacity() throws InterruptedException {
        // OPO tem capacidade de 2 slots/hora. Lançamos 5 pedidos concorrentes para a mesma hora!
        Instant concurrentHour = ZonedDateTime.of(
                2026, 12, 22, 14, 15, 0, 0, ZoneId.of("Europe/Lisbon")
        ).toInstant();

        int threads = 5;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        List<Callable<RouteAndSlotReply>> tasks = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            final int idx = i;
            tasks.add(() -> sagaService.reserveRouteAndSlot(
                    new ReserveRouteAndSlotCommand(
                            UUID.randomUUID().toString(),
                            "SAGA-CONC-" + idx + "-" + UUID.randomUUID(),
                            "FL-CONC-" + idx,
                            testRouteId,
                            "CAT_C",
                            concurrentHour
                    )
            ));
        }

        List<Future<RouteAndSlotReply>> futures = executor.invokeAll(tasks);
        executor.shutdown();

        long approved = futures.stream().map(f -> {
            try { return f.get(); } catch (Exception e) { throw new RuntimeException(e); }
        }).filter(RouteAndSlotReply::success).count();

        assertEquals(2L, approved, "Apenas 2 reservas podem ter sucesso (capacidade máxima de OPO = 2)");
    }
}