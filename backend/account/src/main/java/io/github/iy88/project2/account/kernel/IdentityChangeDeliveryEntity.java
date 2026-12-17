package io.github.iy88.project2.account.kernel;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

@Entity
@Table(name = "identity_change_delivery", schema = "public")
public class IdentityChangeDeliveryEntity {
    @EmbeddedId
    private IdentityChangeDeliveryKey id;

    @Column(name = "delivery_status")
    private String deliveryStatus;

    @Column(name = "dispatch_no")
    private int dispatchNo;

    @Column(name = "execution_epoch")
    private int executionEpoch;

    @Column(name = "execution_attempt_id")
    private UUID executionAttemptId;

    @Column(name = "attempts")
    private int attempts;

    @Column(name = "execution_deadline")
    private Instant executionDeadline;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "last_error_code")
    private String lastErrorCode;

    protected IdentityChangeDeliveryEntity() {
    }

    public IdentityChangeDeliveryEntity(UUID changeId, String consumer) {
        this.id = new IdentityChangeDeliveryKey(changeId, consumer);
        this.deliveryStatus = "PENDING";
        this.dispatchNo = 1;
        this.executionEpoch = 0;
        this.attempts = 0;
    }

    public IdentityChangeDeliveryKey id() {
        return id;
    }

    public UUID changeId() {
        return id.changeId();
    }

    public String consumer() {
        return id.consumer();
    }

    public String deliveryStatus() {
        return deliveryStatus;
    }

    public int dispatchNo() {
        return dispatchNo;
    }

    public int executionEpoch() {
        return executionEpoch;
    }

    public UUID executionAttemptId() {
        return executionAttemptId;
    }

    public int attempts() {
        return attempts;
    }

    public Instant executionDeadline() {
        return executionDeadline;
    }

    public Instant completedAt() {
        return completedAt;
    }

    public String lastErrorCode() {
        return lastErrorCode;
    }

    public DeliveryExecutionContext claim(int expectedDispatchNo, Instant now, Instant deadline) {
        if (!"PENDING".equals(deliveryStatus) && !"RUNNING".equals(deliveryStatus)) {
            return null;
        }
        if (dispatchNo != expectedDispatchNo) {
            return null;
        }
        dispatchNo = expectedDispatchNo;
        deliveryStatus = "RUNNING";
        executionEpoch++;
        executionAttemptId = UUID.randomUUID();
        attempts++;
        executionDeadline = deadline;
        completedAt = null;
        lastErrorCode = null;
        return new DeliveryExecutionContext(changeId(), consumer(), dispatchNo, executionEpoch,
                executionAttemptId, now);
    }

    public boolean complete(int expectedDispatchNo, int expectedEpoch, UUID expectedAttemptId, Instant now) {
        if (!"RUNNING".equals(deliveryStatus) || dispatchNo != expectedDispatchNo
                || executionEpoch != expectedEpoch || !expectedAttemptId.equals(executionAttemptId)) {
            return false;
        }
        deliveryStatus = "COMPLETED";
        completedAt = now;
        lastErrorCode = null;
        return true;
    }

    public boolean recordFailure(int expectedDispatchNo, int expectedEpoch, UUID expectedAttemptId,
            String errorCode) {
        if (!"RUNNING".equals(deliveryStatus) || dispatchNo != expectedDispatchNo
                || executionEpoch != expectedEpoch || !expectedAttemptId.equals(executionAttemptId)) {
            return false;
        }
        lastErrorCode = errorCode;
        return true;
    }

    public record DeliveryExecutionContext(UUID changeId, String consumer, int dispatchNo, int executionEpoch,
            UUID executionAttemptId, Instant claimedAt) { }
}
