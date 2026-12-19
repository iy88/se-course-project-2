package io.github.iy88.project2.qa.async;

import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity.TaskState;

record QaStageOutcome(TaskState state, String fingerprint, String resultRef, String payload,
        String failureCode, boolean retryable) {
    QaStageOutcome(TaskState state, String fingerprint, String resultRef, String payload,
            String failureCode) {
        this(state, fingerprint, resultRef, payload, failureCode, false);
    }

    static QaStageOutcome succeeded(String fingerprint, String resultRef, String payload) {
        return new QaStageOutcome(TaskState.SUCCEEDED, fingerprint, resultRef, payload, null, false);
    }

    static QaStageOutcome failed(String failureCode) {
        return failed(failureCode, false);
    }

    static QaStageOutcome failed(String failureCode, boolean retryable) {
        return new QaStageOutcome(TaskState.FAILED, null, failureCode, null, failureCode, retryable);
    }
}
