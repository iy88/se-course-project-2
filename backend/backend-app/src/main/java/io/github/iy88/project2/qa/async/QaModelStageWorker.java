package io.github.iy88.project2.qa.async;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.bridge.QaGenerationBridgeSettings;
import io.github.iy88.project2.qa.bridge.QaModelCallGateway;
import io.github.iy88.project2.qa.bridge.QaQueryEmbedding;
import io.github.iy88.project2.qa.generation.GenerationOutbox;
import io.github.iy88.project2.qa.generation.GenerationPayloads;
import io.github.iy88.project2.qa.generation.GenerationStreamPort;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import io.github.iy88.project2.qa.generation.ModelStageHandler;
import io.github.iy88.project2.qa.generation.QaGenerationContextRepository;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageRepository;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import io.github.iy88.project2.qa.rag.RagException;
import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.stream.QaAnswerBasisReader;
import io.github.iy88.project2.qa.stream.StreamBatchPolicy;
import io.github.iy88.project2.qa.stream.StreamException;
import io.github.iy88.project2.qa.stream.StreamWriter;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;

/**
 * Executes exactly one persisted model stage per delivery outside database transactions. Query
 * vectors and rerank scores are persisted in PostgreSQL and revalidated by fingerprint before
 * reuse; current-round evidence is revalidated before rerank, generation outbound and citations;
 * completion receipts drive the next stage and duplicates are no-ops.
 */
public final class QaModelStageWorker implements ModelStageHandler {
    public static final String FINGERPRINT_MISMATCH = "QA_MODEL_STAGE_FINGERPRINT_MISMATCH";
    public static final String RESULT_MISSING = "QA_MODEL_STAGE_RESULT_MISSING";
    public static final String STALE_GENERATION = "QA_STALE_GENERATION";
    public static final String GENERATION_FAILED = "QA_GENERATION_FAILED";
    public static final String STREAM_WRITE_FAILED = "QA_STREAM_WRITE_FAILED";
    public static final String GENERATION_TIMEOUT = "QA_GENERATION_TIMEOUT";

    private final QaStagePersistence persistence;
    private final QaStageExecution execution;

    public QaModelStageWorker(TransactionRunner transactions, QaGenerationRepository generations,
            QaGenerationContextRepository contexts, QaGenerationModelStageRepository stageStore,
            QaPorts.QaMutationPort mutations, QaPorts.QaReadPort reads,
            QaPorts.DependencyAccess dependencies, EvidenceSearchPort search,
            RagPipeline ragPipeline, QaQueryEmbedding queryEmbedding, QaModelCallGateway modelGateway,
            StreamWriter streams, StreamBatchPolicy batchPolicy, GenerationStreamPort stream,
            GenerationOutbox outbox, QaGenerationBridgeSettings settings, Clock clock) {
        this(transactions, generations, contexts, stageStore, mutations, reads, dependencies, search,
                ragPipeline, queryEmbedding, modelGateway, streams, batchPolicy, stream, outbox,
                settings, clock, 3, Duration.ofSeconds(1));
    }

    public QaModelStageWorker(TransactionRunner transactions, QaGenerationRepository generations,
            QaGenerationContextRepository contexts, QaGenerationModelStageRepository stageStore,
            QaPorts.QaMutationPort mutations, QaPorts.QaReadPort reads,
            QaPorts.DependencyAccess dependencies, EvidenceSearchPort search,
            RagPipeline ragPipeline, QaQueryEmbedding queryEmbedding, QaModelCallGateway modelGateway,
            StreamWriter streams, StreamBatchPolicy batchPolicy, GenerationStreamPort stream,
            GenerationOutbox outbox, QaGenerationBridgeSettings settings, Clock clock,
            int maxAttempts, Duration retryDelay) {
        this(transactions, generations, contexts, stageStore, mutations, reads, dependencies, search,
                ragPipeline, queryEmbedding, modelGateway, streams, batchPolicy, stream, outbox,
                settings, clock, maxAttempts, retryDelay, answerVersionId -> java.util.List.of());
    }

    public QaModelStageWorker(TransactionRunner transactions, QaGenerationRepository generations,
            QaGenerationContextRepository contexts, QaGenerationModelStageRepository stageStore,
            QaPorts.QaMutationPort mutations, QaPorts.QaReadPort reads,
            QaPorts.DependencyAccess dependencies, EvidenceSearchPort search,
            RagPipeline ragPipeline, QaQueryEmbedding queryEmbedding, QaModelCallGateway modelGateway,
            StreamWriter streams, StreamBatchPolicy batchPolicy, GenerationStreamPort stream,
            GenerationOutbox outbox, QaGenerationBridgeSettings settings, Clock clock,
            int maxAttempts, Duration retryDelay, QaAnswerBasisReader basisReader) {
        Objects.requireNonNull(search);
        Objects.requireNonNull(ragPipeline);
        Objects.requireNonNull(queryEmbedding);
        Objects.requireNonNull(modelGateway);
        Objects.requireNonNull(streams);
        Objects.requireNonNull(batchPolicy);
        Objects.requireNonNull(settings);
        Objects.requireNonNull(clock);
        this.persistence = new QaStagePersistence(transactions, generations, contexts, stageStore,
                mutations, stream, outbox, clock, maxAttempts, retryDelay);
        QaStageGuard guard = new QaStageGuard(transactions, generations, stageStore, mutations, reads,
                dependencies, ragPipeline, clock);
        this.execution = new QaStageExecution(guard, new QaStageResults(stageStore), search, ragPipeline,
                queryEmbedding, modelGateway, streams, batchPolicy, settings, clock, basisReader);
    }

    @Override
    public void processModel(String route, GenerationPayloads.ModelTask task) {
        Objects.requireNonNull(route, "route");
        Objects.requireNonNull(task, "task");
        if (!QaGenerationTopology.MODEL_TASK_ROUTES.contains(route)) {
            return;
        }
        QaStageClaim claim = persistence.begin(route, task);
        if (claim == null) {
            return;
        }
        QaStageOutcome outcome;
        try {
            outcome = execution.execute(claim);
        } catch (GenerationWorkFailure failure) {
            outcome = QaStageOutcome.failed(failure.failureCode(), failure.retryable());
        } catch (RagException failure) {
            outcome = ragFailure(failure);
        } catch (StreamException failure) {
            outcome = QaStageOutcome.failed(STREAM_WRITE_FAILED, false);
        } catch (RuntimeException failure) {
            outcome = QaStageOutcome.failed(GENERATION_FAILED, false);
        }
        persistence.finish(claim, outcome);
    }

    private static QaStageOutcome ragFailure(RagException failure) {
        Throwable nested = failure;
        while (nested != null) {
            if (nested instanceof GenerationWorkFailure workFailure) {
                return QaStageOutcome.failed(workFailure.failureCode(), workFailure.retryable());
            }
            nested = nested.getCause();
        }
        String code = failure.code() == null ? GENERATION_FAILED : failure.code();
        return QaStageOutcome.failed(code, isRetryableRagCode(failure.code()));
    }

    private static boolean isRetryableRagCode(String code) {
        return RagException.SEARCH_UNAVAILABLE.equals(code)
                || RagException.MEDIA_UNAVAILABLE.equals(code)
                || RagException.RERANK_UNAVAILABLE.equals(code)
                || RagException.CONTEXT_COUNT_UNAVAILABLE.equals(code);
    }

    @Override
    public void processCompleted(GenerationPayloads.ModelCompleted completed) {
        Objects.requireNonNull(completed, "completed");
        persistence.applyCompletion(completed);
    }
}
