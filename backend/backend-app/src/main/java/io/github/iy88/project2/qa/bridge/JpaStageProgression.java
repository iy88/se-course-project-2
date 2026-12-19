package io.github.iy88.project2.qa.bridge;

import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.generation.GenerationStage;
import io.github.iy88.project2.qa.generation.GenerationState;
import io.github.iy88.project2.qa.generation.GenerationWorkContext;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import io.github.iy88.project2.qa.generation.QaGenerationEntity;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import java.util.Objects;

/** CAS stage advancement using the shared session-then-generation lock order. */
public final class JpaStageProgression implements QaStageProgression {
    public static final String STALE_GENERATION = "QA_STALE_GENERATION";
    private final TransactionRunner transactions;
    private final QaGenerationRepository generations;
    private final QaPorts.QaMutationPort mutations;

    public JpaStageProgression(TransactionRunner transactions, QaGenerationRepository generations,
            QaPorts.QaMutationPort mutations) {
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.generations = Objects.requireNonNull(generations, "generations");
        this.mutations = Objects.requireNonNull(mutations, "mutations");
    }

    @Override
    public void enter(GenerationWorkContext context, GenerationStage stage) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(stage, "stage");
        if (stage == GenerationStage.TERMINAL) {
            throw new IllegalArgumentException("terminal stage is owned by the generation worker");
        }
        transactions.inTransaction(() -> {
            QaPorts.LockedQa locked = mutations.lockForGeneration(context.sessionId(),
                    context.generationId(), context.answerVersionId());
            if (locked == null) {
                throw new GenerationWorkFailure(STALE_GENERATION, false);
            }
            QaGenerationEntity generation = generations.findLocked(context.generationId(),
                    context.sessionId()).orElseThrow(() -> new GenerationWorkFailure(STALE_GENERATION, false));
            if (generation.state() != GenerationState.RUNNING
                    || generation.executionEpoch() != context.executionEpoch()) {
                throw new GenerationWorkFailure(STALE_GENERATION, false);
            }
            if (generation.stage().ordinal() >= stage.ordinal()) {
                return null;
            }
            if (!generation.advanceStage(stage, generation.activeModelTaskId(),
                    generation.stageRevision(), generation.activeModelTaskId())) {
                throw new GenerationWorkFailure(STALE_GENERATION, false);
            }
            return null;
        });
    }
}
