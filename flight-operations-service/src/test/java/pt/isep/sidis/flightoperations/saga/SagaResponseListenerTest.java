package pt.isep.sidis.flightoperations.saga;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SagaResponseListenerTest {

    private final ScheduleFlightSagaOrchestrator orchestrator = mock(ScheduleFlightSagaOrchestrator.class);
    private final SagaResponseListener listener = new SagaResponseListener(orchestrator, new ObjectMapper());

    @Test
    void decodesActualT2ReserveReply() {
        UUID saga = UUID.randomUUID();
        UUID flight = UUID.randomUUID();
        listener.handle(message(SagaMessages.T2_REPLY, """
                {"messageId":"reply-1","sagaId":"%s","flightId":"%s",
                 "status":"RESERVED","success":true,"estimatedFlightTime":45}
                """.formatted(saga, flight)));
        var captor = ArgumentCaptor.forClass(SagaMessages.TransactionResponse.class);
        verify(orchestrator).handleT2(captor.capture());
        assertEquals(saga, captor.getValue().sagaId());
        assertEquals(flight, captor.getValue().flightId());
        assertEquals(45, captor.getValue().estimatedFlightTime());
        assertTrue(captor.getValue().accepted());
    }

    @Test
    void decodesSlotReleaseReply() {
        listener.handle(message(SagaMessages.T2_REPLY, """
                {"messageId":"reply-2","sagaId":"%s","flightId":"%s",
                 "status":"RELEASED","success":true}
                """.formatted(UUID.randomUUID(), UUID.randomUUID())));
        verify(orchestrator).handleT2Release(argThat(reply -> reply.accepted()));
        verifyNoMoreInteractions(orchestrator);
    }

    @Test
    void decodesActualT3RejectReply() {
        UUID saga = UUID.randomUUID();
        listener.handle(message(SagaMessages.T3_REJECTED, """
                {"messageId":"reply-3","sagaId":"%s","reservationId":"%s",
                 "registrationNumber":"CS-TPA","status":"REJECTED","reason":"Aircraft unavailable"}
                """.formatted(saga, saga)));
        var captor = ArgumentCaptor.forClass(SagaMessages.TransactionResponse.class);
        verify(orchestrator).handleT3(captor.capture());
        assertFalse(captor.getValue().accepted());
        assertEquals("Aircraft unavailable", captor.getValue().reason());
        assertEquals(saga.toString(), captor.getValue().reservationId());
    }

    @Test
    void rejectsMalformedReplyRatherThanLooping() {
        assertThrows(AmqpRejectAndDontRequeueException.class, () -> listener.handle(
                message(SagaMessages.T2_REPLY, """
                        {"status":"RESERVED"}
                        """)));
        verifyNoInteractions(orchestrator);
    }

    private Message message(String key, String body) {
        MessageProperties properties = new MessageProperties();
        properties.setReceivedRoutingKey(key);
        return new Message(body.getBytes(StandardCharsets.UTF_8), properties);
    }
}
