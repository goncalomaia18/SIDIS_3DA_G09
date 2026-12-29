package pt.isep.sidis.flightoperations.contract;

import au.com.dius.pact.consumer.MessagePactBuilder;
import au.com.dius.pact.consumer.dsl.PactDslJsonBody;
import au.com.dius.pact.consumer.junit5.PactConsumerTestExt;
import au.com.dius.pact.consumer.junit5.PactTestFor;
import au.com.dius.pact.consumer.junit5.ProviderType;
import au.com.dius.pact.core.model.PactSpecVersion;
import au.com.dius.pact.core.model.annotations.Pact;
import au.com.dius.pact.core.model.annotations.PactDirectory;
import au.com.dius.pact.core.model.messaging.Message;
import au.com.dius.pact.core.model.messaging.MessagePact;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.MessageProperties;
import pt.isep.sidis.flightoperations.saga.SagaMessages;
import pt.isep.sidis.flightoperations.saga.SagaResponseListener;
import pt.isep.sidis.flightoperations.saga.ScheduleFlightSagaOrchestrator;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/** Contrato de mensagens da variante D1: respostas T2 do Airports & Routes. */
@ExtendWith(PactConsumerTestExt.class)
@PactTestFor(providerName = "airports-routes-service-t2", providerType = ProviderType.ASYNCH,
        pactVersion = PactSpecVersion.V3)
@PactDirectory("../contracts")
class T2ReplyContractTest {

    private static PactDslJsonBody reply(String status, boolean success) {
        PactDslJsonBody body = new PactDslJsonBody();
        body.uuid("messageId");
        body.uuid("sagaId");
        body.uuid("flightId");
        body.stringValue("status", status);
        body.booleanValue("success", success);
        return body;
    }

    @Pact(consumer = "flight-operations-service")
    MessagePact reserved(MessagePactBuilder builder) {
        PactDslJsonBody body = reply("RESERVED", true);
        body.integerType("estimatedFlightTime", 55);
        return builder.expectsToReceive("T2 slot reserved").withContent(body).toPact();
    }

    @Pact(consumer = "flight-operations-service")
    MessagePact rejected(MessagePactBuilder builder) {
        PactDslJsonBody body = reply("REJECTED", false);
        body.stringType("failureReason", "NIGHT_CURFEW_VIOLATION");
        return builder.expectsToReceive("T2 slot rejected").withContent(body).toPact();
    }

    @Pact(consumer = "flight-operations-service")
    MessagePact released(MessagePactBuilder builder) {
        return builder.expectsToReceive("T2 slot released").withContent(reply("RELEASED", true)).toPact();
    }

    @Test
    @PactTestFor(pactMethod = "reserved")
    void acceptsReserved(List<Message> messages) {
        ArgumentCaptor<SagaMessages.TransactionResponse> response = captor();
        verify(deliver(messages)).handleT2(response.capture());
        assertTrue(response.getValue().accepted());
        assertEquals(55, response.getValue().estimatedFlightTime());
    }

    @Test
    @PactTestFor(pactMethod = "rejected")
    void acceptsRejected(List<Message> messages) {
        ArgumentCaptor<SagaMessages.TransactionResponse> response = captor();
        verify(deliver(messages)).handleT2(response.capture());
        assertFalse(response.getValue().accepted());
    }

    @Test
    @PactTestFor(pactMethod = "released")
    void acceptsReleased(List<Message> messages) {
        ArgumentCaptor<SagaMessages.TransactionResponse> response = captor();
        verify(deliver(messages)).handleT2Release(response.capture());
        assertTrue(response.getValue().accepted());
    }

    private static ArgumentCaptor<SagaMessages.TransactionResponse> captor() {
        return ArgumentCaptor.forClass(SagaMessages.TransactionResponse.class);
    }

    private static ScheduleFlightSagaOrchestrator deliver(List<Message> messages) {
        ScheduleFlightSagaOrchestrator orchestrator = mock(ScheduleFlightSagaOrchestrator.class);
        MessageProperties properties = new MessageProperties();
        properties.setReceivedRoutingKey("saga.t2.reply");
        new SagaResponseListener(orchestrator, new ObjectMapper()).handle(
                new org.springframework.amqp.core.Message(messages.get(0).contentsAsBytes(), properties));
        return orchestrator;
    }
}