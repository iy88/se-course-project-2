package io.github.iy88.project2.feedback;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** A handler's request to hand the case over to an administrator. */
@Entity
@Table(name = "feedback_transfer_request", schema = "public")
class FeedbackTransferRequestEntity {
    @Id
    private UUID requestId;

    @Column(name = "feedback_id")
    private UUID feedbackId;

    @Column(name = "requested_by")
    private UUID requestedById;

    @Column(name = "requested_by_name")
    private String requestedByName;

    @Column(name = "requested_by_role")
    private String requestedByRole;

    @Column(name = "request_reason")
    private String requestReason;

    @Column(name = "requested_at")
    private Instant requestedAt;

    @Column(name = "closed_at")
    private Instant closedAt;

    @Column(name = "closed_by")
    private UUID closedBy;

    @Column(name = "close_outcome")
    private String closeOutcome;

    protected FeedbackTransferRequestEntity() {
    }

    static FeedbackTransferRequestEntity open(UUID feedbackId, FeedbackViews.FeedbackAssignee requester,
            String reason, Instant now) {
        FeedbackTransferRequestEntity request = new FeedbackTransferRequestEntity();
        request.requestId = UUID.randomUUID();
        request.feedbackId = feedbackId;
        request.requestedById = requester.id();
        request.requestedByName = requester.name();
        request.requestedByRole = requester.role();
        request.requestReason = reason;
        request.requestedAt = now;
        return request;
    }

    UUID feedbackId() {
        return feedbackId;
    }

    FeedbackViews.FeedbackPendingTransfer view() {
        return new FeedbackViews.FeedbackPendingTransfer(requestId,
                new FeedbackViews.FeedbackAssignee(requestedById, requestedByName, requestedByRole),
                requestedAt, requestReason);
    }

    void close(UUID actorId, String outcome, Instant now) {
        closedAt = now;
        closedBy = actorId;
        closeOutcome = outcome;
    }

    Instant closedAt() {
        return closedAt;
    }

    UUID closedBy() {
        return closedBy;
    }

    String closeOutcome() {
        return closeOutcome;
    }
}
