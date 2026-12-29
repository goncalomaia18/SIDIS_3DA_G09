package pt.isep.sidis.flightoperations.saga;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SagaInstanceTest {
    @Test
    void t2_then_t3_success_transition() {
        SagaInstance saga = new SagaInstance(
                UUID.randomUUID(), "OPO-LIS", "CS-TAA",
                LocalDateTime.now().plusDays(1));
        saga.waitingT2();
        saga.t2Accepted();
        assertEquals(SagaStatus.WAITING_T3, saga.getStatus());
        saga.t3Accepted();
        assertEquals(SagaStatus.COMPLETED, saga.getStatus());
    }

    @Test
    void duplicate_message_is_not_processed_twice() {
        SagaInstance saga = new SagaInstance(
                UUID.randomUUID(), "OPO-LIS", "CS-TAA",
                LocalDateTime.now().plusDays(1));
        saga.waitingT2();
        assertTrue(saga.markProcessed("response-t2-1"));
        assertFalse(saga.markProcessed("response-t2-1"));
    }

    @Test
    void out_of_order_t3_before_t2_is_rejected() {
        SagaInstance saga = new SagaInstance(
                UUID.randomUUID(), "OPO-LIS", "CS-TAA",
                LocalDateTime.now().plusDays(1));
        saga.waitingT2();
        assertThrows(IllegalStateException.class, saga::t3Accepted);
    }

    @Test
    void t2_rejection_compensates_saga() {
        SagaInstance saga = new SagaInstance(
                UUID.randomUUID(), "OPO-LIS", "CS-TAA",
                LocalDateTime.now().plusDays(1));
        saga.waitingT2();
        saga.t2Rejected();
        saga.compensated();
        assertEquals(SagaStatus.COMPENSATED, saga.getStatus());
    }

    @Test
    void t3_rejection_compensates_saga() {

        SagaInstance saga = new SagaInstance(
                UUID.randomUUID(),
                "RT-OPOLIS",
                "CS-TPA",
                LocalDateTime.now().plusDays(1));

        saga.waitingT2();
        saga.t2Accepted();
        saga.t3Rejected();

        assertEquals(
                SagaStatus.COMPENSATING_T2,
                saga.getStatus());

        // Compensation cannot finish before releasing the slot.
        assertThrows(
                IllegalStateException.class,
                saga::compensated);

        // Simulate confirmation from Airports & Routes.
        saga.t2Released();

        assertEquals(
                SagaStatus.COMPENSATING_T1,
                saga.getStatus());

        saga.compensated();

        assertEquals(
                SagaStatus.COMPENSATED,
                saga.getStatus());

        assertFalse(saga.isT2Reserved());
        assertFalse(saga.isT3Reserved());
    }
}
