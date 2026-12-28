package pt.isep.sidis.airportsroutes.domain;

import jakarta.persistence.*;
import org.springframework.util.Assert;

import java.time.Instant;

@Entity
@Table(
        name = "processed_saga_messages",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_processed_saga_action", columnNames = {"saga_id", "action_type"})
        }
)
public class ProcessedSagaMessage {

    @Id
    @Column(name = "message_key", nullable = false, length = 150)
    private String messageKey;

    @Column(name = "saga_id", nullable = false)
    private String sagaId;

    @Column(name = "action_type", nullable = false)
    private String actionType;

    @Column(name = "reply_payload", columnDefinition = "TEXT")
    private String replyPayload;

    @Column(name = "processed_at", nullable = false)
    private Instant processedAt;

    protected ProcessedSagaMessage() {}

    public ProcessedSagaMessage(String messageKey, String sagaId, String actionType, String replyPayload) {
        Assert.hasText(messageKey, "Message key is mandatory.");
        Assert.hasText(sagaId, "Saga ID is mandatory.");
        Assert.hasText(actionType, "Action type is mandatory.");

        this.messageKey = messageKey;
        this.sagaId = sagaId;
        this.actionType = actionType;
        this.replyPayload = replyPayload;
        this.processedAt = Instant.now();
    }

    public String getMessageKey() { return messageKey; }
    public String getSagaId() { return sagaId; }
    public String getActionType() { return actionType; }
    public String getReplyPayload() { return replyPayload; }
    public Instant getProcessedAt() { return processedAt; }
}