package io.github.iy88.project2.feedback;

import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads submission receipts in their own transaction so race recovery never reuses a failed one. */
@Service
public class FeedbackSubmissionStore {
    private final FeedbackRepository feedbacks;

    public FeedbackSubmissionStore(FeedbackRepository feedbacks) {
        this.feedbacks = feedbacks;
    }

    @Transactional(readOnly = true)
    public Optional<FeedbackEntity> findSubmission(UUID submitterId, String idempotencyKey) {
        return feedbacks.findSubmission(submitterId, idempotencyKey);
    }

    @Transactional(readOnly = true)
    public Optional<FeedbackEntity> findByBusinessKey(UUID submitterId, String evidenceFingerprint,
            FeedbackType type) {
        return feedbacks.findByBusinessKey(submitterId, evidenceFingerprint, type);
    }
}
