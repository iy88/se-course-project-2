package io.github.iy88.project2.qa.async;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import io.github.iy88.project2.qa.generation.QaGenerationEntity;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity.TaskState;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageRepository;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import io.github.iy88.project2.qa.rag.RagPipeline;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/** Shared path, dependency and current-round evidence revalidation guard for model stages. */
final class QaStageGuard {
    private final TransactionRunner transactions;
    private final QaGenerationRepository generations;
    private final QaGenerationModelStageRepository stageStore;
    private final QaPorts.QaMutationPort mutations;
    private final QaPorts.QaReadPort reads;
    private final QaPorts.DependencyAccess dependencies;
    private final RagPipeline ragPipeline;
    private final Clock clock;

    QaStageGuard(TransactionRunner transactions, QaGenerationRepository generations,
            QaGenerationModelStageRepository stageStore, QaPorts.QaMutationPort mutations,
            QaPorts.QaReadPort reads, QaPorts.DependencyAccess dependencies,
            RagPipeline ragPipeline, Clock clock) {
        this.transactions = Objects.requireNonNull(transactions);
        this.generations = Objects.requireNonNull(generations);
        this.stageStore = Objects.requireNonNull(stageStore);
        this.mutations = Objects.requireNonNull(mutations);
        this.reads = Objects.requireNonNull(reads);
        this.dependencies = Objects.requireNonNull(dependencies);
        this.ragPipeline = Objects.requireNonNull(ragPipeline);
        this.clock = Objects.requireNonNull(clock);
    }

    QaPorts.FrozenPath readPath(QaStageClaim claim) {
        try {
            QaPorts.FrozenPath path = reads.readFrozenPath(claim.generationId(), claim.sessionId(),
                    claim.orderedContext());
            if (path == null) {
                throw new GenerationWorkFailure("QA_PATH_INVALID", false);
            }
            var options = claim.generationOptions();
            return new QaPorts.FrozenPath(path.ownerId(), path.origin(), path.historyRevision(),
                    path.orderedMessages(), path.attachmentIds(), path.orderedRefs(),
                    options.requested().queryRewriteEnabled(), options.effective().queryRewriteEnabled());
        } catch (GenerationWorkFailure failure) {
            throw failure;
        } catch (io.github.iy88.project2.qa.QaFailure failure) {
            throw new GenerationWorkFailure("QA_PATH_INVALID", false, failure);
        } catch (RuntimeException failure) {
            throw new GenerationWorkFailure("QA_PATH_UNAVAILABLE", true, failure);
        }
    }

    QaPorts.ProbeStamp probe(QaPorts.DependencySet dependencySet) {
        try {
            return dependencies.probe(dependencySet);
        } catch (RuntimeException failure) {
            throw new GenerationWorkFailure("QA_DEPENDENCY_UNAVAILABLE", true, failure);
        }
    }

    void lockAndValidate(QaStageClaim claim, QaPorts.DependencySet dependencySet,
            QaPorts.ProbeStamp stamp) {
        lockAndValidate(claim, dependencySet, stamp, null);
    }

    void refreshAndValidate(QaStageClaim claim, QaPorts.DependencySet dependencySet,
            EvidenceSearchPort.Revalidation evidence) {
        lockAndValidate(claim, dependencySet, probe(dependencySet), evidence);
    }

    void lockAndValidate(QaStageClaim claim, QaPorts.DependencySet dependencySet,
            QaPorts.ProbeStamp stamp, EvidenceSearchPort.Revalidation evidence) {
        try {
            transactions.inTransaction(() -> {
                lockAndValidateInTx(claim, dependencySet, stamp, evidence);
                return null;
            });
        } catch (GenerationWorkFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new GenerationWorkFailure("QA_DEPENDENCY_UNAVAILABLE", true, failure);
        }
    }

    private void lockAndValidateInTx(QaStageClaim claim, QaPorts.DependencySet dependencySet,
            QaPorts.ProbeStamp stamp, EvidenceSearchPort.Revalidation evidence) {
        lockSources(dependencySet, evidence);
        boolean hasEvidence = evidence != null && (!evidence.evidence().isEmpty() || !evidence.sections().isEmpty());
        if (hasEvidence) {
            checkEvidence(lockEvidence(evidence));
        }
        lockAndValidateGeneration(claim);
        // Check current and replayed publications together, after all material locks and before admission commits.
        validateDependencies(hasEvidence ? dependencySet.withCurrentSections(evidence.sections()) : dependencySet,
                stamp);
        if (hasEvidence) {
            checkEvidence(validateLockedEvidence(evidence));
        }
    }

    private void lockSources(QaPorts.DependencySet dependencySet, EvidenceSearchPort.Revalidation evidence) {
        try {
            dependencies.lockSourcesInTx(dependencySet, evidence == null ? List.of()
                    : evidence.evidence().stream().map(EvidenceSearchPort.Evidence::materialId).distinct().toList());
        } catch (GenerationWorkFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new GenerationWorkFailure("QA_DEPENDENCY_UNAVAILABLE", true, failure);
        }
    }

    private void lockAndValidateGeneration(QaStageClaim claim) {
        try {
            QaPorts.LockedQa locked = mutations.lockForGeneration(claim.sessionId(),
                    claim.generationId(), claim.answerVersionId());
            QaGenerationEntity generation = generations.findLocked(claim.generationId(),
                    claim.sessionId()).orElse(null);
            QaGenerationModelStageEntity stage = stageStore.findLockedByTaskId(claim.taskId()).orElse(null);
            if (locked == null || generation == null || stage == null
                    || !QaStageSupport.generationMatches(generation, stage)
                    || stage.taskState() != TaskState.RUNNING) {
                throw new GenerationWorkFailure(QaModelStageWorker.STALE_GENERATION, false);
            }
            mutations.validateOwnerAndPath(claim.sessionId(), claim.generationId(),
                    claim.answerVersionId());
        } catch (GenerationWorkFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new GenerationWorkFailure(QaModelStageWorker.STALE_GENERATION, false, failure);
        }
    }

    private void validateDependencies(QaPorts.DependencySet dependencySet, QaPorts.ProbeStamp stamp) {
        QaPorts.DependencyResult result;
        try {
            result = dependencies.validateLockedDependenciesInTx(dependencySet, stamp);
        } catch (GenerationWorkFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new GenerationWorkFailure("QA_DEPENDENCY_UNAVAILABLE", true, failure);
        }
        if (result == null || result.state() == QaPorts.DependencyState.UNAVAILABLE) {
            throw new GenerationWorkFailure("QA_DEPENDENCY_UNAVAILABLE", true);
        }
        if (result.state() == QaPorts.DependencyState.INVALID) {
            throw new GenerationWorkFailure("QA_DEPENDENCY_INVALID", false);
        }
        if (result.state() != QaPorts.DependencyState.VALID) {
            throw new GenerationWorkFailure("QA_DEPENDENCY_UNAVAILABLE", true);
        }
    }

    private EvidenceSearchPort.ValidationResult lockEvidence(EvidenceSearchPort.Revalidation evidence) {
        try {
            return ragPipeline.lockEvidenceInTx(evidence);
        } catch (GenerationWorkFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new GenerationWorkFailure("QA_DEPENDENCY_UNAVAILABLE", true, failure);
        }
    }

    private EvidenceSearchPort.ValidationResult validateLockedEvidence(
            EvidenceSearchPort.Revalidation evidence) {
        try {
            return ragPipeline.validateLockedEvidenceInTx(evidence);
        } catch (GenerationWorkFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new GenerationWorkFailure("QA_DEPENDENCY_UNAVAILABLE", true, failure);
        }
    }

    private static void checkEvidence(EvidenceSearchPort.ValidationResult result) {
        if (result == null) {
            throw new GenerationWorkFailure("QA_DEPENDENCY_UNAVAILABLE", true);
        }
        switch (result.state()) {
            case VALID -> {
            }
            case INVALID -> throw new GenerationWorkFailure("QA_DEPENDENCY_INVALID", false);
            case UNAVAILABLE -> throw new GenerationWorkFailure("QA_DEPENDENCY_UNAVAILABLE", true);
        }
    }

    void checkDeadline(Instant deadline) {
        if (!clock.instant().isBefore(deadline)) {
            throw new GenerationWorkFailure(QaModelStageWorker.GENERATION_TIMEOUT, false);
        }
    }
}
