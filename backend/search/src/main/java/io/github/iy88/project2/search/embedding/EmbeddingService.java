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
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

public final class EmbeddingService {
    private static final ExecutorService TRANSPORT = Executors.newVirtualThreadPerTaskExecutor();
    private final TextEmbeddingModel model;
    private final EmbeddingAdmissionPort admission;
    private final ModelCallRepository calls;
    private final EmbeddingSettings settings;
    private final Clock clock;
    private final ExecutorService transport;

    public EmbeddingService(TextEmbeddingModel model, EmbeddingAdmissionPort admission,
            ModelCallRepository calls, EmbeddingSettings settings, Clock clock) {
        this(model, admission, calls, settings, clock, TRANSPORT);
    }

    EmbeddingService(TextEmbeddingModel model, EmbeddingAdmissionPort admission,
            ModelCallRepository calls, EmbeddingSettings settings, Clock clock, ExecutorService transport) {
        this.transport = Objects.requireNonNull(transport);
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
        return new EmbeddingService(model, admission, calls, target, clock, transport);
    }

    /** Sends one provider request for the whole batch. A retry must use a new call ID. */
    public Result embed(UUID attemptId, UUID callId, UUID retryOfCallId, ModelUsagePort.Purpose purpose,
            TextEmbeddingModel.TextType textType, List<String> texts) {
        return send(attemptId, callId, retryOfCallId, null, purpose, textType, texts);
    }

    /**
     * Sends one index batch that is identified by the key of its content. A batch that is sent again is
     * recorded as the retry of the call that failed or whose result stayed unknown, never of one that
     * succeeded.
     */
    public Result embedBatch(UUID attemptId, ModelUsagePort.Purpose purpose, List<String> texts,
            String requestKey) {
        UUID retryOfCallId = calls.lastSentCall(requestKey)
                .filter(call -> call.outcome() != ModelUsagePort.Outcome.SUCCEEDED)
                .map(ModelCall::callId).orElse(null);
        return send(attemptId, UUID.randomUUID(), retryOfCallId, requestKey, purpose,
                TextEmbeddingModel.TextType.DOCUMENT, texts);
    }

    private Result send(UUID attemptId, UUID callId, UUID retryOfCallId, String requestKey,
            ModelUsagePort.Purpose purpose, TextEmbeddingModel.TextType textType, List<String> texts) {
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
        ProviderTask task = null;
        try {
            if (!startedAt.isBefore(allocated.sendBefore())) {
                throw new EmbeddingUnavailable("EMBEDDING_SEND_WINDOW_EXPIRED", null);
            }
            prepare(callId, retryOfCallId, requestKey, purpose, startedAt, texts.size());
            if (!clock.instant().isBefore(allocated.sendBefore())) {
                calls.notSent(callId, latency(startedAt), "EMBEDDING_SEND_WINDOW_EXPIRED");
                throw new EmbeddingUnavailable("EMBEDDING_SEND_WINDOW_EXPIRED", null);
            }
            var request = new TextEmbeddingModel.Request(texts, textType, settings.model(), settings.dimensions());
            var pending = new ProviderTask(() -> model.embed(request), () -> admission.release(allocated.permitId()));
            Future<TextEmbeddingModel.Result> future;
            try {
                future = transport.submit(pending);
            } catch (java.util.concurrent.RejectedExecutionException rejected) {
                calls.notSent(callId, latency(startedAt), "EMBEDDING_TRANSPORT_REJECTED");
                throw new EmbeddingUnavailable("EMBEDDING_TRANSPORT_REJECTED", rejected);
            }
            task = pending;
            TextEmbeddingModel.Result result = await(future, callId, startedAt);
            List<float[]> vectors = validate(result, texts.size());
            calls.finish(callId, ModelUsagePort.Outcome.SUCCEEDED, clock.instant(), latency(startedAt),
                    settings.dimensions(), result.promptTokens(), null, result.totalTokens(), result.requestId(),
                    null);
            return new Result(result.requestId(), result.promptTokens(), result.totalTokens(), vectors);
        } catch (TextEmbeddingModel.CallFailure failure) {
            long latency = latency(startedAt);
            // A failure the provider confirmed is a failure; a request with no answer stays unknown.
            if (!failure.sent()) {
                calls.notSent(callId, latency, failure.errorCode());
            } else {
                calls.finish(callId, failure.unknownOutcome() ? ModelUsagePort.Outcome.UNKNOWN
                                : ModelUsagePort.Outcome.FAILED, clock.instant(), latency, settings.dimensions(),
                        failure.promptTokens(), null, failure.totalTokens(), failure.providerRequestId(),
                        failure.errorCode());
            }
            throw new EmbeddingUnavailable(failure.errorCode(), failure);
        } catch (EmbeddingDimensionMismatch mismatch) {
            calls.finish(callId, ModelUsagePort.Outcome.FAILED, clock.instant(), latency(startedAt),
                    settings.dimensions(), mismatch.promptTokens(), null, mismatch.totalTokens(),
                    mismatch.requestId(), "EMBEDDING_VECTOR_INVALID");
            throw new EmbeddingUnavailable("EMBEDDING_VECTOR_INVALID", mismatch);
        } finally {
            // The in-flight slot stands for the request to the provider. It is released once the task that
            // sends the request has ended; a task that never ends keeps the slot until the permit expires.
            if (task == null) {
                admission.release(allocated.permitId());
            } else {
                task.callerLeft();
            }
        }
    }

    /** No send is allowed until the one-time PG attempt fact is committed. */
    private void prepare(UUID callId, UUID retryOfCallId, String requestKey, ModelUsagePort.Purpose purpose,
            Instant startedAt, int inputs) {
        try {
            calls.prepare(new ModelCall(callId, settings.provider(), settings.model(),
                    ModelUsagePort.Operation.EMBEDDING, purpose, startedAt, ModelUsagePort.Outcome.PREPARED, null,
                    inputs, null, null, null, null, null, null, retryOfCallId, requestKey));
        } catch (RuntimeException failure) {
            throw new EmbeddingUnavailable("EMBEDDING_PREPARE_FAILED", failure);
        }
    }

    /** Waits for the provider. A request that was sent but has no result is recorded as unknown. */
    private TextEmbeddingModel.Result await(Future<TextEmbeddingModel.Result> future, UUID callId,
            Instant startedAt) {
        long timeout = settings.callTimeoutMillis();
        try {
            return future.get(timeout, TimeUnit.MILLISECONDS);
        } catch (TimeoutException timeoutFailure) {
            future.cancel(true);
            calls.finish(callId, ModelUsagePort.Outcome.UNKNOWN, clock.instant(), latency(startedAt),
                    settings.dimensions(), null, null, null, null, "EMBEDDING_TIMEOUT");
            throw new EmbeddingUnavailable("EMBEDDING_TIMEOUT", timeoutFailure);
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
            // Cancelling interrupts the model task, so a provider call that can be stopped is stopped here.
            future.cancel(true);
            calls.finish(callId, ModelUsagePort.Outcome.UNKNOWN, clock.instant(), latency(startedAt),
                    settings.dimensions(), null, null, null, null, "EMBEDDING_INTERRUPTED");
            throw new EmbeddingUnavailable("EMBEDDING_INTERRUPTED", interrupted);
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

    /**
     * The model call of one request. The in-flight slot is released when this task has ended and the caller
     * has stopped waiting, whichever comes last, because the slot stands for the request to the provider.
     */
    private static final class ProviderTask implements Callable<TextEmbeddingModel.Result> {
        private final Callable<TextEmbeddingModel.Result> request;
        private final Runnable release;
        private final AtomicBoolean released = new AtomicBoolean();
        private volatile boolean callerLeft;
        private volatile boolean ended;

        private ProviderTask(Callable<TextEmbeddingModel.Result> request, Runnable release) {
            this.request = request;
            this.release = release;
        }

        @Override
        public TextEmbeddingModel.Result call() throws Exception {
            try {
                return request.call();
            } finally {
                ended = true;
                releaseWhenBothAreDone();
            }
        }

        private void callerLeft() {
            callerLeft = true;
            releaseWhenBothAreDone();
        }

        private void releaseWhenBothAreDone() {
            if (callerLeft && ended && released.compareAndSet(false, true)) {
                release.run();
            }
        }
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
