package io.github.iy88.project2.search.embedding;

import io.github.iy88.project2.contracts.course.EmbeddingAdmissionPort;
import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.llm.TextEmbeddingModel;
import io.github.iy88.project2.search.index.IndexGeneration;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

public final class EmbeddingService {
    private static final ExecutorService TRANSPORT = Executors.newVirtualThreadPerTaskExecutor();
    private static final ModelBudgetPort NO_BUDGET = new ModelBudgetPort() {
        @Override
        public Decision authorize(AuthorizationRequest request) {
            String pricing = request.pricingVersion() == null || request.pricingVersion().isBlank()
                    ? "unpriced" : request.pricingVersion();
            UUID accountId = request.actor().type() == ActorType.ACCOUNT ? request.actor().accountId() : null;
            return new Authorized(new Authorization(request.attemptId(), BudgetMode.SYSTEM_EXEMPT, true, accountId,
                    pricing, null, 0L, 0L, 0L, null, null, null, null, request.sendBefore()));
        }

        @Override
        public UsageRecord settle(Settlement settlement) {
            return null;
        }

        @Override
        public void release(UUID attemptId, ReleaseBasis basis) {
            // No account budget is configured for repository dispatch doubles.
        }
    };

    private final TextEmbeddingModel model;
    private final EmbeddingAdmissionPort admission;
    private final ModelCallRepository calls;
    private final EmbeddingSettings settings;
    private final Clock clock;
    private final ModelBudgetPort budget;
    private final ExecutorService transport;
    private final QaQueryDedup qaQueries;

    public EmbeddingService(TextEmbeddingModel model, EmbeddingAdmissionPort admission,
            ModelCallRepository calls, EmbeddingSettings settings, Clock clock) {
        this(model, admission, calls, settings, clock, NO_BUDGET, TRANSPORT);
    }

    public EmbeddingService(TextEmbeddingModel model, EmbeddingAdmissionPort admission,
            ModelCallRepository calls, EmbeddingSettings settings, Clock clock, ModelBudgetPort budget) {
        this(model, admission, calls, settings, clock, budget, TRANSPORT);
    }

    EmbeddingService(TextEmbeddingModel model, EmbeddingAdmissionPort admission,
            ModelCallRepository calls, EmbeddingSettings settings, Clock clock, ExecutorService transport) {
        this(model, admission, calls, settings, clock, NO_BUDGET, transport);
    }

    EmbeddingService(TextEmbeddingModel model, EmbeddingAdmissionPort admission,
            ModelCallRepository calls, EmbeddingSettings settings, Clock clock, ModelBudgetPort budget,
            ExecutorService transport) {
        this(model, admission, calls, settings, clock, budget, transport, new QaQueryDedup());
    }

    private EmbeddingService(TextEmbeddingModel model, EmbeddingAdmissionPort admission,
            ModelCallRepository calls, EmbeddingSettings settings, Clock clock, ModelBudgetPort budget,
            ExecutorService transport, QaQueryDedup qaQueries) {
        this.transport = Objects.requireNonNull(transport);
        this.model = Objects.requireNonNull(model);
        this.admission = Objects.requireNonNull(admission);
        this.calls = Objects.requireNonNull(calls);
        this.settings = Objects.requireNonNull(settings);
        this.clock = Objects.requireNonNull(clock);
        this.budget = Objects.requireNonNull(budget);
        this.qaQueries = Objects.requireNonNull(qaQueries);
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
        return new EmbeddingService(model, admission, calls, target, clock, budget, transport, qaQueries);
    }

    /** Sends one provider request for the whole batch. A retry must use a new call ID. */
    public Result embed(UUID attemptId, UUID callId, UUID retryOfCallId, ModelUsagePort.Purpose purpose,
            TextEmbeddingModel.TextType textType, List<String> texts) {
        return embed(attemptId, callId, retryOfCallId, purpose, textType, texts, ModelBudgetPort.Actor.system());
    }

    public Result embed(UUID attemptId, UUID callId, UUID retryOfCallId, ModelUsagePort.Purpose purpose,
            TextEmbeddingModel.TextType textType, List<String> texts, ModelBudgetPort.Actor actor) {
        return send(attemptId, callId, retryOfCallId, null, purpose, textType, texts, actor);
    }

    /**
     * Sends one index batch that is identified by the key of its content. A batch that is sent again is
     * recorded as the retry of the call that failed or whose result stayed unknown, never of one that
     * succeeded or was cancelled before dispatch.
     */
    public Result embedBatch(UUID attemptId, ModelUsagePort.Purpose purpose, List<String> texts,
            String requestKey) {
        return embedBatch(attemptId, purpose, texts, requestKey, ModelBudgetPort.Actor.system());
    }

    public Result embedBatch(UUID attemptId, ModelUsagePort.Purpose purpose, List<String> texts,
            String requestKey, ModelBudgetPort.Actor actor) {
        UUID retryOfCallId = calls.lastSentCall(requestKey)
                .filter(call -> call.outcome() != ModelUsagePort.Outcome.SUCCEEDED)
                .map(ModelCall::callId).orElse(null);
        return send(attemptId, UUID.randomUUID(), retryOfCallId, requestKey, purpose,
                TextEmbeddingModel.TextType.DOCUMENT, texts, actor);
    }

    /**
     * Returns the query vector for one QA answer. It shares provider admission and account budget
     * enforcement with I02 query embeddings, records the QA purpose with its answer association, and
     * reuses a completed or in-flight query for the same answer and text instead of sending twice.
     */
    public float[] queryForQa(String text, UUID actorId, UUID answerVersionId) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("Embedding text must not be blank");
        }
        if (actorId == null) {
            throw new IllegalArgumentException("QA embedding actor is required");
        }
        if (answerVersionId == null) {
            throw new IllegalArgumentException("QA embedding answer version is required");
        }
        QaQueryKey key = new QaQueryKey(settings.provider(), settings.model(), settings.dimensions(), actorId,
                answerVersionId, text);
        float[] cached = qaQueries.cached(key);
        if (cached != null) {
            return cached;
        }
        CompletableFuture<float[]> mine = new CompletableFuture<>();
        CompletableFuture<float[]> running = qaQueries.start(key, mine);
        if (running != null) {
            return awaitQaQuery(running);
        }
        try {
            Result result = send(UUID.randomUUID(), UUID.randomUUID(), null, null,
                    ModelUsagePort.Purpose.QA_QUERY, TextEmbeddingModel.TextType.QUERY, List.of(text),
                    ModelBudgetPort.Actor.account(actorId), answerVersionId);
            float[] vector = result.vectors().getFirst();
            qaQueries.store(key, vector);
            mine.complete(vector.clone());
            return vector.clone();
        } catch (RuntimeException failure) {
            mine.completeExceptionally(failure);
            throw failure;
        } catch (Error failure) {
            mine.completeExceptionally(failure);
            throw failure;
        } finally {
            qaQueries.finish(key, mine);
        }
    }

    private static float[] awaitQaQuery(CompletableFuture<float[]> pending) {
        try {
            return pending.join().clone();
        } catch (CompletionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new EmbeddingUnavailable("EMBEDDING_QA_QUERY_UNAVAILABLE", cause);
        }
    }

    private Result send(UUID attemptId, UUID callId, UUID retryOfCallId, String requestKey,
            ModelUsagePort.Purpose purpose, TextEmbeddingModel.TextType textType, List<String> texts,
            ModelBudgetPort.Actor actor) {
        return send(attemptId, callId, retryOfCallId, requestKey, purpose, textType, texts, actor, null);
    }

    private Result send(UUID attemptId, UUID callId, UUID retryOfCallId, String requestKey,
            ModelUsagePort.Purpose purpose, TextEmbeddingModel.TextType textType, List<String> texts,
            ModelBudgetPort.Actor actor, UUID answerVersionId) {
        if (texts.isEmpty()) {
            throw new IllegalArgumentException("Embedding batch must not be empty");
        }
        if (actor == null) {
            throw new IllegalArgumentException("Embedding budget actor is required");
        }
        long inputUnits = inputUnits(texts);
        var permit = admission.acquire(attemptId, inputUnits);
        if (permit instanceof EmbeddingAdmissionPort.Denied denied) {
            throw new EmbeddingUnavailable("EMBEDDING_ADMISSION_" + denied.reason().name(),
                    null, denied.retryNotBefore());
        }
        var allocated = (EmbeddingAdmissionPort.Allocated) permit;
        AtomicBoolean admissionReleased = new AtomicBoolean();
        Runnable releaseAdmission = () -> {
            if (admissionReleased.compareAndSet(false, true)) {
                admission.release(allocated.permitId());
            }
        };
        Instant startedAt = clock.instant();
        if (!startedAt.isBefore(allocated.sendBefore())) {
            releaseAdmission.run();
            throw new EmbeddingUnavailable("EMBEDDING_SEND_WINDOW_EXPIRED", null);
        }
        var call = new ModelCall(callId, settings.provider(), settings.model(),
                ModelUsagePort.Operation.EMBEDDING, purpose, startedAt, ModelUsagePort.Outcome.PREPARED, null,
                texts.size(), null, null, null, null, null, null, retryOfCallId, requestKey, answerVersionId,
                null, null, null);
        var authorizationRequest = new ModelBudgetPort.AuthorizationRequest(callId, actor, settings.provider(),
                settings.model(), ModelUsagePort.Operation.EMBEDDING, purpose, null, inputUnits, null, null,
                allocated.permitId().toString(), allocated.expiresAt(), allocated.sendBefore());
        ModelBudgetPort.Authorization authorization;
        try {
            authorization = calls.prepareAuthorized(call, authorizationRequest, budget);
        } catch (ModelBudgetDeniedException denied) {
            releaseAdmission.run();
            throw denied;
        } catch (RuntimeException failure) {
            releaseAdmission.run();
            throw new EmbeddingUnavailable("EMBEDDING_PREPARE_FAILED", failure);
        }
        Dispatch dispatch = new Dispatch(callId, startedAt, allocated.sendBefore(), authorization, releaseAdmission);
        if (!clock.instant().isBefore(allocated.sendBefore())) {
            dispatch.cancelBeforeDispatch("EMBEDDING_SEND_WINDOW_EXPIRED", "SEND_WINDOW_EXPIRED",
                    "PRE_SEND_CANCELLED");
            throw new EmbeddingUnavailable("EMBEDDING_SEND_WINDOW_EXPIRED", null);
        }
        var request = new TextEmbeddingModel.Request(texts, textType, settings.model(), settings.dimensions());
        ProviderTask task = new ProviderTask(dispatch, () -> model.embed(request));
        Future<TextEmbeddingModel.Result> future;
        try {
            future = transport.submit(task);
        } catch (RejectedExecutionException rejected) {
            dispatch.cancelBeforeDispatch("EMBEDDING_TRANSPORT_REJECTED", "TRANSPORT_REJECTED",
                    "PRE_SEND_CANCELLED");
            throw new EmbeddingUnavailable("EMBEDDING_TRANSPORT_REJECTED", rejected);
        }
        try {
            TextEmbeddingModel.Result result;
            try {
                result = await(future, dispatch);
            } catch (TextEmbeddingModel.CallFailure failure) {
                handleFailure(dispatch, failure);
                throw new EmbeddingUnavailable(failure.errorCode(), failure);
            }
            List<float[]> vectors;
            try {
                vectors = validate(result, texts.size());
            } catch (EmbeddingDimensionMismatch mismatch) {
                finishOutcome(dispatch, ModelUsagePort.Outcome.FAILED, settings.dimensions(),
                        mismatch.promptTokens(), mismatch.totalTokens(), mismatch.requestId(),
                        "EMBEDDING_VECTOR_INVALID", "VALIDATION_FAILURE_UNKNOWN_USAGE");
                throw new EmbeddingUnavailable("EMBEDDING_VECTOR_INVALID", mismatch);
            }
            finishOutcome(dispatch, ModelUsagePort.Outcome.SUCCEEDED, settings.dimensions(),
                    result.promptTokens(), result.totalTokens(), result.requestId(), null,
                    "MISSING_USAGE_UNKNOWN");
            return new Result(result.requestId(), result.promptTokens(), result.totalTokens(), vectors);
        } finally {
            task.callerLeft();
        }
    }

    /** Waits for the provider. Only a committed dispatch is recorded as sent or unknown. */
    private TextEmbeddingModel.Result await(Future<TextEmbeddingModel.Result> future, Dispatch dispatch) {
        long timeout = settings.callTimeoutMillis();
        try {
            return future.get(timeout, TimeUnit.MILLISECONDS);
        } catch (TimeoutException timeoutFailure) {
            future.cancel(true);
            if (dispatch.cancelBeforeDispatch("EMBEDDING_TIMEOUT", "TIMEOUT_BEFORE_DISPATCH",
                    "PRE_SEND_CANCELLED")) {
                throw new EmbeddingUnavailable(dispatch.preSendCode(), timeoutFailure);
            }
            finishUnknown(dispatch, "EMBEDDING_TIMEOUT", "EMBEDDING_TIMEOUT");
            throw new EmbeddingUnavailable("EMBEDDING_TIMEOUT", timeoutFailure);
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof PreSendCancelled preSend) {
                throw new EmbeddingUnavailable(preSend.code, preSend);
            }
            if (cause instanceof TextEmbeddingModel.CallFailure callFailure) {
                throw callFailure;
            }
            finishUnknown(dispatch, "EMBEDDING_RESULT_UNKNOWN", "EMBEDDING_RESULT_UNKNOWN");
            throw new EmbeddingUnavailable("EMBEDDING_RESULT_UNKNOWN", cause);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            // Cancelling interrupts the model task, so a provider call that can be stopped is stopped here.
            future.cancel(true);
            if (dispatch.cancelBeforeDispatch("EMBEDDING_INTERRUPTED", "INTERRUPTED_BEFORE_DISPATCH",
                    "PRE_SEND_CANCELLED")) {
                throw new EmbeddingUnavailable(dispatch.preSendCode(), interrupted);
            }
            finishUnknown(dispatch, "EMBEDDING_INTERRUPTED", "EMBEDDING_INTERRUPTED");
            throw new EmbeddingUnavailable("EMBEDDING_INTERRUPTED", interrupted);
        }
    }

    private void handleFailure(Dispatch dispatch, TextEmbeddingModel.CallFailure failure) {
        if (!failure.sent()) {
            calls.notSentWithRelease(dispatch.callId, latency(dispatch.startedAt), failure.errorCode(), budget,
                    dispatch.constrained ? new ModelBudgetPort.ReleaseBasis(
                            ModelBudgetPort.ReleaseKind.NO_SEND_OR_NO_CHARGE, "PROVIDER_NOT_SENT",
                            failure.errorCode()) : null);
            return;
        }
        ModelUsagePort.Outcome outcome = failure.unknownOutcome() ? ModelUsagePort.Outcome.UNKNOWN
                : ModelUsagePort.Outcome.FAILED;
        finishOutcome(dispatch, outcome, settings.dimensions(), failure.promptTokens(), failure.totalTokens(),
                failure.providerRequestId(), failure.errorCode(), "PROVIDER_FAILURE_UNKNOWN_USAGE");
    }

    private void finishUnknown(Dispatch dispatch, String errorCode, String reason) {
        finishOutcome(dispatch, ModelUsagePort.Outcome.UNKNOWN, settings.dimensions(), null, null, null,
                errorCode, reason);
    }

    private void finishOutcome(Dispatch dispatch, ModelUsagePort.Outcome outcome, Integer dimensions,
            Long tokensIn, Long totalTokens, String providerRequestId, String errorCode, String releaseReason) {
        if (!dispatch.terminalRecorded.compareAndSet(false, true)) {
            return;
        }
        long latency = latency(dispatch.startedAt);
        ModelBudgetPort.Usage usage = new ModelBudgetPort.Usage(tokensIn, null, totalTokens, null, null, null);
        BigDecimal actualCost = dispatch.authorization.tokenCreditRates().cost(usage);
        ModelBudgetPort.SettlementState state = totalTokens != null ? ModelBudgetPort.SettlementState.ACTUAL
                : tokensIn != null ? ModelBudgetPort.SettlementState.PARTIAL
                        : ModelBudgetPort.SettlementState.UNKNOWN;
        Instant finishedAt = clock.instant();
        if (actualCost != null) {
            ModelBudgetPort.Settlement settlement = dispatch.constrained
                    ? new ModelBudgetPort.Settlement(dispatch.callId, actualCost, usage, state, providerRequestId,
                            outcome) : null;
            calls.finishSettled(dispatch.callId, outcome, finishedAt, latency, dimensions, tokensIn, null,
                    totalTokens, providerRequestId, errorCode, actualCost, budget, settlement);
        } else {
            ModelBudgetPort.ReleaseBasis basis = dispatch.constrained
                    ? new ModelBudgetPort.ReleaseBasis(ModelBudgetPort.ReleaseKind.NO_SEND_OR_NO_CHARGE,
                            "NO_CREDIBLE_USAGE", releaseReason) : null;
            calls.finishReleased(dispatch.callId, outcome, finishedAt, latency, dimensions, tokensIn, null,
                    totalTokens, providerRequestId, errorCode, null, budget, basis);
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

    private enum DispatchResult {
        DISPATCHED,
        EXPIRED,
        STOPPED
    }

    private enum Phase {
        PENDING,
        DISPATCHED,
        CANCELLED,
        EXPIRED
    }

    /** Makes the pre-send cancellation versus committed dispatch boundary deterministic. */
    private final class Dispatch {
        private final UUID callId;
        private final Instant startedAt;
        private final Instant sendBefore;
        private final ModelBudgetPort.Authorization authorization;
        private final boolean constrained;
        private final Runnable releaseAdmission;
        private final AtomicBoolean terminalRecorded = new AtomicBoolean();
        private Phase phase = Phase.PENDING;
        private boolean preSendRecorded;
        private String preSendCode = "EMBEDDING_CANCELLED";

        private Dispatch(UUID callId, Instant startedAt, Instant sendBefore,
                ModelBudgetPort.Authorization authorization, Runnable releaseAdmission) {
            this.callId = callId;
            this.startedAt = startedAt;
            this.sendBefore = sendBefore;
            this.authorization = authorization;
            this.constrained = !authorization.exempt();
            this.releaseAdmission = releaseAdmission;
        }

        private synchronized DispatchResult tryDispatch(Instant now) {
            if (phase != Phase.PENDING) {
                return DispatchResult.STOPPED;
            }
            if (!now.isBefore(sendBefore)) {
                phase = Phase.EXPIRED;
                return DispatchResult.EXPIRED;
            }
            try {
                calls.confirmSent(callId, now);
            } catch (RuntimeException unconfirmed) {
                phase = Phase.EXPIRED;
                return DispatchResult.EXPIRED;
            }
            phase = Phase.DISPATCHED;
            return DispatchResult.DISPATCHED;
        }

        /**
         * Records a pre-send terminal outcome at most once. A completed dispatch is never
         * cancelled by this method and must be resolved as a sent result or unknown.
         */
        private synchronized boolean cancelBeforeDispatch(String code, String proofRef, String reason) {
            if (phase == Phase.DISPATCHED) {
                return false;
            }
            if (phase == Phase.PENDING) {
                phase = Phase.CANCELLED;
            }
            if (!preSendRecorded) {
                preSendCode = code;
                preSendRecorded = true;
                try {
                    Instant endedAt = clock.instant();
                    long latency = Math.max(0, Duration.between(startedAt, endedAt).toMillis());
                    if (constrained) {
                        calls.notSentWithRelease(callId, endedAt, latency, code, budget,
                                new ModelBudgetPort.ReleaseBasis(
                                        ModelBudgetPort.ReleaseKind.NO_SEND_OR_NO_CHARGE, proofRef, reason));
                    } else {
                        calls.notSent(callId, endedAt, latency, code);
                    }
                } finally {
                    releaseAdmission.run();
                }
            }
            return true;
        }

        private synchronized String preSendCode() {
            return preSendCode;
        }
    }

    /**
     * The model call of one request. The in-flight slot is released when this task has ended and the caller
     * has stopped waiting, whichever comes last, because the slot stands for the request to the provider.
     * A task that is cancelled before dispatch releases the slot immediately through {@link Dispatch}.
     */
    private final class ProviderTask implements Callable<TextEmbeddingModel.Result> {
        private final Dispatch dispatch;
        private final Callable<TextEmbeddingModel.Result> request;
        private boolean callerLeft;
        private boolean ended;
        private boolean released;

        private ProviderTask(Dispatch dispatch, Callable<TextEmbeddingModel.Result> request) {
            this.dispatch = dispatch;
            this.request = request;
        }

        @Override
        public TextEmbeddingModel.Result call() throws Exception {
            try {
                DispatchResult result = dispatch.tryDispatch(clock.instant());
                if (result != DispatchResult.DISPATCHED) {
                    String code = result == DispatchResult.EXPIRED
                            ? "EMBEDDING_SEND_WINDOW_EXPIRED" : "EMBEDDING_CANCELLED";
                    dispatch.cancelBeforeDispatch(code, "PRE_SEND_CANCELLED", "PRE_SEND_CANCELLED");
                    throw new PreSendCancelled(dispatch.preSendCode());
                }
                return request.call();
            } finally {
                end();
            }
        }

        private synchronized void callerLeft() {
            callerLeft = true;
            releaseWhenBothAreDone();
        }

        private synchronized void end() {
            ended = true;
            releaseWhenBothAreDone();
        }

        private void releaseWhenBothAreDone() {
            if (callerLeft && ended && !released) {
                released = true;
                dispatch.releaseAdmission.run();
            }
        }
    }

    private static final class PreSendCancelled extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;
        private final String code;

        private PreSendCancelled(String code) {
            super(code);
            this.code = code;
        }

        private String code() {
            return code;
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

    private record QaQueryKey(String provider, String model, int dimensions, UUID actorId, UUID answerVersionId,
            String text) { }

    /** Bounded per-service deduplication for repeated QA queries of the same answer. */
    private static final class QaQueryDedup {
        private static final int MAX_COMPLETED = 512;
        private final Map<QaQueryKey, float[]> completed = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<QaQueryKey, float[]> eldest) {
                return size() > MAX_COMPLETED;
            }
        };
        private final Map<QaQueryKey, CompletableFuture<float[]>> inFlight = new ConcurrentHashMap<>();

        private float[] cached(QaQueryKey key) {
            synchronized (completed) {
                float[] vector = completed.get(key);
                return vector == null ? null : vector.clone();
            }
        }

        private CompletableFuture<float[]> start(QaQueryKey key, CompletableFuture<float[]> mine) {
            return inFlight.putIfAbsent(key, mine);
        }

        private void store(QaQueryKey key, float[] vector) {
            synchronized (completed) {
                completed.put(key, vector.clone());
            }
        }

        private void finish(QaQueryKey key, CompletableFuture<float[]> mine) {
            inFlight.remove(key, mine);
        }
    }
}
