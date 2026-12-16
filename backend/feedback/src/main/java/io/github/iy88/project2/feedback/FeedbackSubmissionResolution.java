package io.github.iy88.project2.feedback;

import java.util.Map;
import java.util.Objects;

/** Resolves an existing submission seen by a replay, race check, or unique-conflict recovery. */
final class FeedbackSubmissionResolution {
    private FeedbackSubmissionResolution() {
    }

    static FeedbackViews.FeedbackSubmitResult resolve(FeedbackEntity existing, String idempotencyKey,
            String payloadHash) {
        if (!idempotencyKey.equals(existing.submissionIdempotencyKey())) {
            throw FeedbackFailure.alreadySubmitted(existing.id(), existing.stage().wireValue());
        }
        if (!Objects.equals(existing.submissionPayloadHash(), payloadHash)) {
            throw new FeedbackFailure(409, "IDEMPOTENCY_KEY_REUSED", "该幂等键已用于其他反馈内容。",
                    Map.of("existingFeedbackId", existing.id()));
        }
        return existing.submissionReceipt();
    }
}
