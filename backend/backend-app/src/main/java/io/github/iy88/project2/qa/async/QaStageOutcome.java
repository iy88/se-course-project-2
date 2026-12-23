package io.github.iy88.project2.qa.async;

import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity.TaskState;
import java.time.Instant;

record QaStageOutcome(TaskState state, String fingerprint, String resultRef, String payload,
        String failureCode, boolean retryable, Instant retryAt) {
    static QaStageOutcome succeeded(String fingerprint, String resultRef, String payload) {
        return new QaStageOutcome(TaskState.SUCCEEDED, fingerprint, resultRef, payload, null, false,
                null);
    }

    static QaStageOutcome failed(String failureCode, boolean retryable) {
        return failed(failureCode, retryable, null);
    }

    static QaStageOutcome failed(String failureCode, boolean retryable, Instant retryAt) {
        return new QaStageOutcome(TaskState.FAILED, null, failureCode, null, failureCode, retryable,
                retryable ? retryAt : null);
    }
}
