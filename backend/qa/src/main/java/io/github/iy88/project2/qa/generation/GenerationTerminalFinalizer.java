package io.github.iy88.project2.qa.generation;

import io.github.iy88.project2.qa.QaPorts;
import java.time.Instant;
import java.util.Objects;

/** Shared terminal finalization preserving committed stream content on failure. */
public final class GenerationTerminalFinalizer {
    public static final String FAILURE_CODE = "QA_GENERATION_FAILED";
    public static final String TIMEOUT_CODE = "QA_GENERATION_TIMEOUT";
    public static final String COMPLETION_CREDENTIAL_FAILURE = "QA_COMPLETION_CREDENTIAL_INVALID";

    private GenerationTerminalFinalizer() {
    }

    public static void completeInTx(QaGenerationEntity generation, GenerationState state,
            String failureCode, Instant endedAt, GenerationStreamPort stream,
            QaPorts.QaMutationPort mutations) {
        Objects.requireNonNull(generation, "generation");
        if (generation.terminal()) {
            if (generation.state() != state) {
                throw new IllegalStateException("generation terminal state conflicts with the stream");
            }
            return;
        }
        long stageRevision = generation.stageRevision();
        int executionEpoch = generation.executionEpoch();
        try {
            stream.appendTerminalInTx(generation.sessionId(), generation.answerVersionId(), state.name(),
                    failureCode, endedAt);
        } catch (GenerationStreamPort.MissingCompletionCredentialException missing) {
            if (state != GenerationState.COMPLETED) {
                throw missing;
            }
            completeInTx(generation, GenerationState.FAILED, COMPLETION_CREDENTIAL_FAILURE, endedAt,
                    stream, mutations);
            return;
        }
        if (generation.terminal()) {
            if (generation.state() != state) {
                throw new IllegalStateException("generation terminal state conflicts with the stream");
            }
            return;
        }
        mutations.completeInTx(generation.id(), generation.answerVersionId(), state.name(), failureCode,
                endedAt);
        if (!generation.complete(state, endedAt, stageRevision, executionEpoch)) {
            throw new IllegalStateException("generation terminal CAS failed");
        }
    }
}
