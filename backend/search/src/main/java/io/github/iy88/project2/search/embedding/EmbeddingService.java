package io.github.iy88.project2.search.embedding;

import io.github.iy88.project2.contracts.course.EmbeddingAdmissionPort;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.llm.TextEmbeddingModel;
import io.github.iy88.project2.search.index.IndexGeneration;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public final class EmbeddingService {
    private static final ExecutorService TRANSPORT = Executors.newVirtualThreadPerTaskExecutor();
    private final TextEmbeddingModel model;
    private final EmbeddingAdmissionPort admission;
    private final ModelCallRepository calls;
    private final EmbeddingSettings settings;
    private final Clock clock;

    public EmbeddingService(TextEmbeddingModel model, EmbeddingAdmissionPort admission,
            ModelCallRepository calls, EmbeddingSettings settings, Clock clock) {
        this.model = Objects.requireNonNull(model);
        this.admission = Objects.requireNonNull(admission);
        this.calls = Objects.requireNonNull(calls);
        this.settings = Objects.requireNonNull(settings);
        this.clock = Objects.requireNonNull(clock);
    }

    public EmbeddingSettings settings() {
        return settings;
    }

    public EmbeddingService forActiveGeneration(IndexGeneration generation) {
        if (!generation.active()) {
            throw new IllegalArgumentException("Embedding requires an active generation");
        }
        return forSettings(new EmbeddingSettings(settings.provider(), generation.model(), generation.dimensions(),
                settings.callTimeoutMillis(), settings.indexPrefix(), generation.generation(), generation.indexName()));
    }

    public EmbeddingService forSettings(EmbeddingSettings target) {
        if (!settings.provider().equals(target.provider()) || !settings.indexPrefix().equals(target.indexPrefix())) {
            throw new IllegalArgumentException("Embedding provider or namespace mismatch");
        }
        return new EmbeddingService(model, admission, calls, target, clock);
    }

    /** Sends one provider request for the whole batch. A retry must use a new call ID. */
    public Result embed(UUID attemptId, UUID callId, UUID retryOfCallId, ModelUsagePort.Purpose purpose,
            TextEmbeddingModel.TextType textType, List<String> texts) {
        if (texts.isEmpty()) {
            throw new IllegalArgumentException("Embedding batch must not be empty");
        }
        long inputUnits = inputUnits(texts);
        var permit = admission.acquire(attemptId, inputUnits);
        if (permit instanceof EmbeddingAdmissionPort.Denied denied) {
            throw new EmbeddingUnavailable("EMBEDDING_ADMISSION_" + denied.reason().name(), null);
        }
        var allocated = (EmbeddingAdmissionPort.Allocated) permit;
        Instant startedAt = clock.instant();
        try {
            if (!startedAt.isBefore(allocated.sendBefore())) {
                throw new EmbeddingUnavailable("EMBEDDING_SEND_WINDOW_EXPIRED", null);
            }
            try {
                calls.prepare(new ModelCall(callId, settings.provider(), settings.model(),
                        ModelUsagePort.Operation.EMBEDDING, purpose, startedAt,
                        ModelUsagePort.Outcome.PREPARED, null, texts.size(), null, null, null, null, null,
                        null, retryOfCallId));
            } catch (RuntimeException failure) {
                // No send is allowed until the one-time PG attempt fact is committed.
                throw new EmbeddingUnavailable("EMBEDDING_PREPARE_FAILED", failure);
            }
            if (!clock.instant().isBefore(allocated.sendBefore())) {
                calls.notSent(callId, latency(startedAt), "EMBEDDING_SEND_WINDOW_EXPIRED");
                throw new EmbeddingUnavailable("EMBEDDING_SEND_WINDOW_EXPIRED", null);
            }
            Future<TextEmbeddingModel.Result> future = TRANSPORT.submit(() -> model.embed(
                    new TextEmbeddingModel.Request(texts, textType, settings.model(), settings.dimensions())));
            TextEmbeddingModel.Result result;
            try {
                result = future.get(settings.callTimeoutMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException timeout) {
                future.cancel(true);
                calls.finish(callId, ModelUsagePort.Outcome.UNKNOWN, clock.instant(), latency(startedAt),
                        settings.dimensions(), null, null, null, null, "EMBEDDING_TIMEOUT");
                throw new EmbeddingUnavailable("EMBEDDING_TIMEOUT", timeout);
            } catch (ExecutionException failed) {
                Throwable cause = failed.getCause();
                if (cause instanceof TextEmbeddingModel.CallFailure callFailure) {
                    throw callFailure;
                }
                calls.finish(callId, ModelUsagePort.Outcome.UNKNOWN, clock.instant(), latency(startedAt),
                        settings.dimensions(), null, null, null, null, "EMBEDDING_RESULT_UNKNOWN");
                throw new EmbeddingUnavailable("EMBEDDING_RESULT_UNKNOWN", cause);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                calls.finish(callId, ModelUsagePort.Outcome.UNKNOWN, clock.instant(), latency(startedAt),
                        settings.dimensions(), null, null, null, null, "EMBEDDING_INTERRUPTED");
                throw new EmbeddingUnavailable("EMBEDDING_INTERRUPTED", interrupted);
            }
            long latency = latency(startedAt);
            List<float[]> vectors = validate(result, texts.size());
            calls.finish(callId, ModelUsagePort.Outcome.SUCCEEDED, clock.instant(), latency,
                    settings.dimensions(), result.promptTokens(), null, result.totalTokens(),
                    result.requestId(), null);
            return new Result(result.requestId(), result.promptTokens(), result.totalTokens(), vectors);
        } catch (TextEmbeddingModel.CallFailure failure) {
            long latency = latency(startedAt);
            if (!failure.sent()) {
                calls.notSent(callId, latency, failure.errorCode());
            } else {
                calls.finish(callId, failure.unknownOutcome() ? ModelUsagePort.Outcome.UNKNOWN
                                : ModelUsagePort.Outcome.FAILED,
                        clock.instant(), latency, settings.dimensions(), failure.promptTokens(), null,
                        failure.totalTokens(), failure.providerRequestId(), failure.errorCode());
            }
            throw new EmbeddingUnavailable(failure.errorCode(), failure);
        } catch (EmbeddingDimensionMismatch mismatch) {
            long latency = latency(startedAt);
            calls.finish(callId, ModelUsagePort.Outcome.FAILED, clock.instant(), latency,
                    settings.dimensions(), mismatch.promptTokens(), null, mismatch.totalTokens(),
                    mismatch.requestId(), "EMBEDDING_VECTOR_INVALID");
            throw new EmbeddingUnavailable("EMBEDDING_VECTOR_INVALID", mismatch);
        } finally {
            admission.release(allocated.permitId());
        }
    }

    private List<float[]> validate(TextEmbeddingModel.Result result, int expected) {
        if (result.items().size() != expected) {
            throw new EmbeddingDimensionMismatch(result.requestId(), result.promptTokens(),
                    result.totalTokens());
        }
        List<TextEmbeddingModel.Item> ordered = new ArrayList<>(result.items());
        ordered.sort(Comparator.comparingInt(TextEmbeddingModel.Item::index));
        boolean[] seen = new boolean[expected];
        List<float[]> vectors = new ArrayList<>(expected);
        for (var item : ordered) {
            if (item.index() < 0 || item.index() >= expected || seen[item.index()]
                    || item.vector().length != settings.dimensions()) {
                throw new EmbeddingDimensionMismatch(result.requestId(), result.promptTokens(),
                        result.totalTokens());
            }
            seen[item.index()] = true;
            vectors.add(item.vector());
        }
        return List.copyOf(vectors);
    }

    private long latency(Instant startedAt) {
        return Math.max(0, Duration.between(startedAt, clock.instant()).toMillis());
    }

    private static long inputUnits(List<String> texts) {
        long units = 0;
        for (String text : texts) {
            if (text == null || text.isBlank()) {
                throw new IllegalArgumentException("Embedding text must not be blank");
            }
            units += text.getBytes(StandardCharsets.UTF_8).length;
        }
        return Math.max(1, units);
    }

    public record Result(String requestId, Long promptTokens, Long totalTokens, List<float[]> vectors) {
        public Result {
            vectors = List.copyOf(vectors);
        }
    }

    private static final class EmbeddingDimensionMismatch extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;
        private final String requestId;
        private final Long promptTokens;
        private final Long totalTokens;

        private EmbeddingDimensionMismatch(String requestId, Long promptTokens, Long totalTokens) {
            this.requestId = requestId;
            this.promptTokens = promptTokens;
            this.totalTokens = totalTokens;
        }

        private String requestId() {
            return requestId;
        }

        private Long promptTokens() {
            return promptTokens;
        }

        private Long totalTokens() {
            return totalTokens;
        }
    }
}
