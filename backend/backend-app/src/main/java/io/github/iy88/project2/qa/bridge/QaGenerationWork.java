package io.github.iy88.project2.qa.bridge;

import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.generation.GenerationStage;
import io.github.iy88.project2.qa.generation.GenerationWork;
import io.github.iy88.project2.qa.generation.GenerationWorkContext;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import io.github.iy88.project2.qa.generation.GenerationWorkResult;
import io.github.iy88.project2.qa.rag.PathContextMeter;
import io.github.iy88.project2.qa.rag.RagException;
import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.stream.StreamBatchPolicy;
import io.github.iy88.project2.qa.stream.StreamException;
import io.github.iy88.project2.qa.stream.StreamWriter;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Real QA generation orchestration. It reads the frozen path, probes and revalidates source
 * dependencies in the shared lock order, chains query embedding, retrieval, rerank, media
 * preparation and streaming generation, and persists sources/delta batches through the stream
 * slice without holding a database transaction across model or media I/O.
 */
public final class QaGenerationWork implements GenerationWork {
    /** Shared with the current-path projection so final dispatch counts the same prompt. */
    public static final String SYSTEM_PROMPT = PathContextMeter.SYSTEM_PROMPT;

    public static final String PATH_INVALID = "QA_PATH_INVALID";
    public static final String PATH_UNAVAILABLE = "QA_PATH_UNAVAILABLE";
    public static final String STALE_GENERATION = "QA_STALE_GENERATION";
    public static final String DEPENDENCY_INVALID = "QA_DEPENDENCY_INVALID";
    public static final String DEPENDENCY_UNAVAILABLE = "QA_DEPENDENCY_UNAVAILABLE";
    public static final String GENERATION_TIMEOUT = "QA_GENERATION_TIMEOUT";
    public static final String STREAM_WRITE_FAILED = "QA_STREAM_WRITE_FAILED";
    public static final String GENERATION_FAILED = "QA_GENERATION_FAILED";

    private final RagPipeline ragPipeline;
    private final QaPorts.QaReadPort reads;
    private final QaPorts.DependencyAccess dependencies;
    private final QaPorts.QaMutationPort mutations;
    private final QaModelCallGateway modelGateway;
    private final QaQueryEmbedding queryEmbedding;
    private final StreamWriter streams;
    private final StreamBatchPolicy batchPolicy;
    private final QaStageProgression stages;
    private final TransactionRunner transactions;
    private final QaGenerationBridgeSettings settings;
    private final Clock clock;

    public QaGenerationWork(RagPipeline ragPipeline, QaPorts.QaReadPort reads,
            QaPorts.DependencyAccess dependencies, QaPorts.QaMutationPort mutations,
            QaModelCallGateway modelGateway, QaQueryEmbedding queryEmbedding, StreamWriter streams,
            StreamBatchPolicy batchPolicy, QaStageProgression stages, TransactionRunner transactions,
            QaGenerationBridgeSettings settings, Clock clock) {
        this.ragPipeline = Objects.requireNonNull(ragPipeline, "ragPipeline");
        this.reads = Objects.requireNonNull(reads, "reads");
        this.dependencies = Objects.requireNonNull(dependencies, "dependencies");
        this.mutations = Objects.requireNonNull(mutations, "mutations");
        this.modelGateway = Objects.requireNonNull(modelGateway, "modelGateway");
        this.queryEmbedding = Objects.requireNonNull(queryEmbedding, "queryEmbedding");
        this.streams = Objects.requireNonNull(streams, "streams");
        this.batchPolicy = Objects.requireNonNull(batchPolicy, "batchPolicy");
        this.stages = Objects.requireNonNull(stages, "stages");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public GenerationWorkResult execute(GenerationWorkContext context) {
        Objects.requireNonNull(context, "context");
        try {
            return run(context);
        } catch (GenerationWorkFailure failure) {
            throw failure;
        } catch (RagException failure) {
            throw mapRagFailure(failure);
        } catch (StreamException failure) {
            throw new GenerationWorkFailure(STREAM_WRITE_FAILED, false, failure);
        } catch (RuntimeException failure) {
            throw new GenerationWorkFailure(GENERATION_FAILED, false, failure);
        }
    }

    private GenerationWorkResult run(GenerationWorkContext context) {
        Instant deadline = deadline(context);
        checkDeadline(deadline);
        QaPorts.FrozenPath path = readPath(context);
        if (path == null || path.ownerId() == null || !path.ownerId().equals(context.actorId())) {
            throw new GenerationWorkFailure(PATH_INVALID, false);
        }
        stages.enter(context, GenerationStage.PLAN);
        Set<UUID> attachmentIds = path.attachmentIds() == null ? Set.of() : path.attachmentIds();
        QaPorts.DependencySet dependencySet = new QaPorts.DependencySet(context.actorId(),
                context.sessionId(), context.orderedContext(), attachmentIds);
        QaPorts.ProbeStamp stamp = probeDependencies(dependencySet);
        QaGenerationStreamPublisher publisher = new QaGenerationStreamPublisher(streams,
                context.generationId(), context.sessionId(), context.answerVersionId(),
                context.streamAttemptId(), context.streamProducerExecutionEpoch(),
                context.committedBatchNo(), deadline, batchPolicy, clock);

        RagPipeline.Request request = new RagPipeline.Request(context.sessionId(), SYSTEM_PROMPT,
                settings.limits());
        RagPipeline.Outcome outcome = ragPipeline.prepare(path, request, query -> {
            checkDeadline(deadline);
            stages.enter(context, GenerationStage.QUERY_EMBEDDING);
            lockAndValidateDependencies(context, dependencySet, stamp);
            checkDeadline(deadline);
            float[] vector;
            try {
                vector = queryEmbedding.embed(query, context.actorId(), context.answerVersionId());
            } catch (GenerationWorkFailure failure) {
                throw failure;
            } catch (RuntimeException failure) {
                throw new GenerationWorkFailure(RagException.QUERY_VECTOR_INVALID, false, failure);
            }
            stages.enter(context, GenerationStage.RETRIEVAL);
            return vector;
        }, (query, candidates) -> {
            checkDeadline(deadline);
            return modelGateway.rerank(context, query, candidates, deadline);
        }, evidence -> {
            checkDeadline(deadline);
            stages.enter(context, GenerationStage.RERANK);
            lockAndValidateDependencies(context, dependencySet, stamp, evidence);
            checkDeadline(deadline);
        });

        checkDeadline(deadline);
        stages.enter(context, GenerationStage.PREPARE);
        if (outcome.contextUsage() == null || outcome.contextUsage().usedInputTokens() == null) {
            throw new GenerationWorkFailure(RagException.CONTEXT_COUNT_UNAVAILABLE, false);
        }
        publisher.noteEvidenceBasis(!outcome.evidence().isEmpty());
        stages.enter(context, GenerationStage.GENERATE);
        lockAndValidateDependencies(context, dependencySet, stamp,
                ragPipeline.generationRevalidation(path, outcome.evidence()));
        checkDeadline(deadline);
        AtomicBoolean textDeltaSeen = new AtomicBoolean();
        boolean publishSources = context.committedBatchNo() == 0;
        modelGateway.generate(context,
                outcome.messages(), outcome.contextUsage().usedInputTokens(), deadline, () -> {
                    checkDeadline(deadline);
                    if (publishSources) {
                        publisher.publishSources(outcome.evidence());
                    }
                }, delta -> {
                    if (delta.kind() == GenerationProvider.DeltaKind.TEXT) {
                        textDeltaSeen.set(true);
                    }
                    publisher.accept(delta);
                }, reply -> {
                    if (!reply.text().isEmpty() && !textDeltaSeen.get()) {
                        publisher.accept(new GenerationProvider.GenerationDelta(
                                GenerationProvider.DeltaKind.TEXT, reply.text()));
                    }
                    publisher.flush();
                    return publisher.committedBatchNo();
                });
        return GenerationWorkResult.completed();
    }

    private QaPorts.FrozenPath readPath(GenerationWorkContext context) {
        try {
            return reads.readFrozenPath(context.generationId(), context.sessionId(),
                    context.orderedContext());
        } catch (RuntimeException failure) {
            throw new GenerationWorkFailure(PATH_UNAVAILABLE, true, failure);
        }
    }

    private QaPorts.ProbeStamp probeDependencies(QaPorts.DependencySet dependencySet) {
        try {
            return dependencies.probe(dependencySet);
        } catch (RuntimeException failure) {
            throw new GenerationWorkFailure(DEPENDENCY_UNAVAILABLE, true, failure);
        }
    }

    private void lockAndValidateDependencies(GenerationWorkContext context,
            QaPorts.DependencySet dependencySet, QaPorts.ProbeStamp stamp) {
        lockAndValidateDependencies(context, dependencySet, stamp, null);
    }

    private void lockAndValidateDependencies(GenerationWorkContext context,
            QaPorts.DependencySet dependencySet, QaPorts.ProbeStamp stamp,
            EvidenceSearchPort.Revalidation evidence) {
        boolean hasEvidence = evidence != null && !evidence.evidence().isEmpty();
        try {
            transactions.inTransaction(() -> {
                try {
                    dependencies.lockSourcesInTx(dependencySet);
                } catch (GenerationWorkFailure failure) {
                    throw failure;
                } catch (RuntimeException failure) {
                    throw new GenerationWorkFailure(DEPENDENCY_UNAVAILABLE, true, failure);
                }
                if (hasEvidence) {
                    checkEvidence(lockEvidence(evidence));
                }
                QaPorts.LockedQa locked;
                try {
                    locked = mutations.lockForGeneration(context.sessionId(), context.generationId(),
                            context.answerVersionId());
                    if (locked == null) {
                        throw new GenerationWorkFailure(STALE_GENERATION, false);
                    }
                    mutations.validateOwnerAndPath(context.sessionId(), context.generationId(),
                            context.answerVersionId());
                } catch (GenerationWorkFailure failure) {
                    throw failure;
                } catch (RuntimeException failure) {
                    throw new GenerationWorkFailure(STALE_GENERATION, false, failure);
                }
                QaPorts.DependencyResult result;
                try {
                    result = dependencies.validateLockedDependenciesInTx(dependencySet, stamp);
                } catch (GenerationWorkFailure failure) {
                    throw failure;
                } catch (RuntimeException failure) {
                    throw new GenerationWorkFailure(DEPENDENCY_UNAVAILABLE, true, failure);
                }
                if (result == null || result.state() == QaPorts.DependencyState.UNAVAILABLE) {
                    throw new GenerationWorkFailure(DEPENDENCY_UNAVAILABLE, true);
                }
                if (result.state() == QaPorts.DependencyState.INVALID) {
                    throw new GenerationWorkFailure(DEPENDENCY_INVALID, false);
                }
                if (result.state() != QaPorts.DependencyState.VALID) {
                    throw new GenerationWorkFailure(DEPENDENCY_UNAVAILABLE, true);
                }
                if (hasEvidence) {
                    checkEvidence(validateLockedEvidence(evidence));
                }
                return null;
            });
        } catch (GenerationWorkFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new GenerationWorkFailure(DEPENDENCY_UNAVAILABLE, true, failure);
        }
    }

    private EvidenceSearchPort.ValidationResult lockEvidence(
            EvidenceSearchPort.Revalidation evidence) {
        try {
            return ragPipeline.lockEvidenceInTx(evidence);
        } catch (GenerationWorkFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new GenerationWorkFailure(DEPENDENCY_UNAVAILABLE, true, failure);
        }
    }

    private EvidenceSearchPort.ValidationResult validateLockedEvidence(
            EvidenceSearchPort.Revalidation evidence) {
        try {
            return ragPipeline.validateLockedEvidenceInTx(evidence);
        } catch (GenerationWorkFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new GenerationWorkFailure(DEPENDENCY_UNAVAILABLE, true, failure);
        }
    }

    private static void checkEvidence(EvidenceSearchPort.ValidationResult result) {
        if (result == null) {
            throw new GenerationWorkFailure(DEPENDENCY_UNAVAILABLE, true);
        }
        switch (result.state()) {
            case VALID -> {
            }
            case INVALID -> throw new GenerationWorkFailure(DEPENDENCY_INVALID, false);
            case UNAVAILABLE -> throw new GenerationWorkFailure(DEPENDENCY_UNAVAILABLE, true);
        }
    }

    private void checkDeadline(Instant deadline) {
        if (!clock.instant().isBefore(deadline)) {
            throw new GenerationWorkFailure(GENERATION_TIMEOUT, false);
        }
    }

    private static Instant deadline(GenerationWorkContext context) {
        return context.executionDeadline().isBefore(context.generationDeadline())
                ? context.executionDeadline() : context.generationDeadline();
    }

    private static GenerationWorkFailure mapRagFailure(RagException failure) {
        Throwable nested = failure;
        while (nested != null) {
            if (nested instanceof GenerationWorkFailure workFailure) {
                return workFailure;
            }
            nested = nested.getCause();
        }
        boolean retryable = RagException.SEARCH_UNAVAILABLE.equals(failure.code())
                || RagException.MEDIA_UNAVAILABLE.equals(failure.code())
                || RagException.RERANK_UNAVAILABLE.equals(failure.code())
                || RagException.CONTEXT_COUNT_UNAVAILABLE.equals(failure.code());
        return new GenerationWorkFailure(failure.code() == null ? GENERATION_FAILED : failure.code(),
                retryable, failure);
    }

}
