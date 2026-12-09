package io.github.iy88.project2.account.kernel;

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
    private java.time.Instant executionDeadline;

    @Column(name = "completed_at")
    private java.time.Instant completedAt;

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
}
