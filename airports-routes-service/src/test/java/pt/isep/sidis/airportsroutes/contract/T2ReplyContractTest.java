package pt.isep.sidis.airportsroutes.contract;

import au.com.dius.pact.provider.PactVerifyProvider;
import au.com.dius.pact.provider.junit5.MessageTestTarget;
import au.com.dius.pact.provider.junit5.PactVerificationContext;
import au.com.dius.pact.provider.junit5.PactVerificationInvocationContextProvider;
import au.com.dius.pact.provider.junitsupport.Provider;
import au.com.dius.pact.provider.junitsupport.loader.PactFolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestTemplate;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import pt.isep.sidis.airportsroutes.application.SlotReservationSagaService;
import pt.isep.sidis.airportsroutes.domain.*;
import pt.isep.sidis.airportsroutes.messaging.saga.ReleaseSlotCommand;
import pt.isep.sidis.airportsroutes.messaging.saga.ReserveRouteAndSlotCommand;
import pt.isep.sidis.airportsroutes.messaging.saga.RouteAndSlotReply;
import pt.isep.sidis.airportsroutes.repositories.*;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Variante D1: as respostas T2 reais cumprem o contrato esperado pelo orquestrador. */
@Provider("airports-routes-service-t2")
@PactFolder("../contracts")
class T2ReplyContractTest {

    private final RouteRepository routes = mock(RouteRepository.class);
    private final AirportRepository airports = mock(AirportRepository.class);
    private final SlotReservationSagaService service = new SlotReservationSagaService(
            routes, airports, mock(AirportSlotReservationRepository.class),
            mock(ProcessedSagaMessageRepository.class), new ObjectMapper());

    @BeforeEach
    void target(PactVerificationContext context) {
        context.setTarget(new MessageTestTarget(List.of("pt.isep.sidis.airportsroutes.contract")));
    }

    @TestTemplate
    @ExtendWith(PactVerificationInvocationContextProvider.class)
    void verify(PactVerificationContext context) {
        context.verifyInteraction();
    }

    @PactVerifyProvider("T2 slot reserved")
    public String reserved() {
        return reserve(false);
    }

    @PactVerifyProvider("T2 slot rejected")
    public String rejected() {
        return reserve(true);
    }

    @PactVerifyProvider("T2 slot released")
    public String released() {
        return json(service.releaseSlot(new ReleaseSlotCommand(id(), id(), id(), "T3 rejected")));
    }

    private String reserve(boolean curfew) {
        Airport origin = airport("OPO", curfew);
        Airport destination = airport("LIS", false);
        Route route = mock(Route.class);
        when(route.getStatus()).thenReturn(RouteStatus.ACTIVE);
        when(route.getOrigin()).thenReturn(origin);
        when(route.getDestination()).thenReturn(destination);
        when(route.getEstimatedFlightTime()).thenReturn(55);
        when(routes.findByRouteId(any())).thenReturn(Optional.of(route));
        when(airports.findByIataCodeStringWithLock("OPO")).thenReturn(Optional.of(origin));
        when(airports.findByIataCodeString("LIS")).thenReturn(Optional.of(destination));

        return json(service.reserveRouteAndSlot(new ReserveRouteAndSlotCommand(
                id(), id(), id(), "RT-OPOLIS", "CAT_C", Instant.parse("2090-02-10T10:00:00Z"))));
    }

    private static Airport airport(String code, boolean curfew) {
        Airport airport = mock(Airport.class);
        when(airport.getIataCode()).thenReturn(new IATACode(code));
        when(airport.getStatus()).thenReturn(AirportStatus.OPERATIONAL);
        when(airport.isCertifiedFor(any())).thenReturn(true);
        when(airport.getTimezone()).thenReturn("Europe/Lisbon");
        when(airport.isWithinCurfew(any())).thenReturn(curfew);
        when(airport.getHourlySlotCapacity()).thenReturn(4);
        return airport;
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }

    // Serializa com o mesmo conversor que o RabbitTemplate usa em produção.
    private static String json(RouteAndSlotReply reply) {
        return new String(new JacksonJsonMessageConverter()
                .toMessage(reply, new MessageProperties()).getBody(), StandardCharsets.UTF_8);
    }
}