package pt.isep.sidis.airportsroutes.contract;

import au.com.dius.pact.provider.junit5.HttpTestTarget;
import au.com.dius.pact.provider.junit5.PactVerificationContext;
import au.com.dius.pact.provider.junit5.PactVerificationInvocationContextProvider;
import au.com.dius.pact.provider.junitsupport.Provider;
import au.com.dius.pact.provider.junitsupport.State;
import au.com.dius.pact.provider.junitsupport.loader.PactFolder;
import org.apache.hc.core5.http.HttpRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestTemplate;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import pt.isep.sidis.airportsroutes.application.queries.RouteQueryHandler;
import pt.isep.sidis.airportsroutes.readmodel.RouteReadModel;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** O Airports & Routes cumpre o contrato HTTP pedido pelo Flight Operations. */
@Provider("airports-routes-service")
@PactFolder("../contracts")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class FlightHttpContractTest {

    @LocalServerPort
    private int port;

    @MockitoBean
    private RouteQueryHandler queries;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @BeforeEach
    void target(PactVerificationContext context) {
        context.setTarget(new HttpTestTarget("localhost", port));
        when(jwtDecoder.decode(anyString())).thenReturn(Jwt.withTokenValue("contract")
                .header("alg", "none")
                .subject("flight-operations-service")
                .claim("realm_access", Map.of("roles", List.of("ADMIN")))
                .build());
    }

    @TestTemplate
    @ExtendWith(PactVerificationInvocationContextProvider.class)
    void verify(PactVerificationContext context, HttpRequest request) {
        request.setHeader("Authorization", "Bearer contract");
        context.verifyInteraction();
    }

    @State("route RT-OPOLIS exists")
    void routeExists() {
        RouteReadModel route = mock(RouteReadModel.class);
        when(route.getRouteId()).thenReturn("RT-OPOLIS");
        when(route.getOriginIata()).thenReturn("OPO");
        when(route.getDestinationIata()).thenReturn("LIS");
        when(route.getStatus()).thenReturn("ACTIVE");
        when(route.getMinimumCapacity()).thenReturn(100);
        when(route.getMinimumRange()).thenReturn(300.0);
        when(queries.handleGetRouteById("RT-OPOLIS")).thenReturn(route);
    }
}