package io.github.iy88.project2.qa.bridge;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.model.ModelCompletionReceipt;
import io.github.iy88.project2.model.QaModelCalls;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.generation.GenerationWorkContext;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.ToLongFunction;

/** Runs one streaming QA_GENERATION call and seals its immutable completion receipt. */
final class QaGenerationCall {
    private static final String STREAM_FAILED = "QA_STREAM_WRITE_FAILED";
    private static final String GENERATION_FAILED = "QA_GENERATION_FAILED";

    private final GenerationProvider provider;
    private final QaModelCallTrace trace;
    private final GenerationWorkContext context;
    private final QaModelCalls.QaCall call;
    private final GenerationProvider.GenerationRequest request;
    private final List<QaPorts.LlmMessage> traceInputs;
    private final Runnable beforeProvider;
    private final Consumer<GenerationProvider.GenerationDelta> onDelta;
    private final ToLongFunction<GenerationProvider.GenerationResult> sealer;
    private final AtomicReference<GenerationProvider.GenerationResult> resultRef =
            new AtomicReference<>();
    private final AtomicReference<RuntimeException> abortRef = new AtomicReference<>();
    private final AtomicReference<RuntimeException> traceFailureRef = new AtomicReference<>();
    private final AtomicReference<UUID> actualCallId = new AtomicReference<>();
    private final AtomicBoolean tracePrepared = new AtomicBoolean();
    private final AtomicBoolean dispatchConfirmed = new AtomicBoolean();
    private final AtomicBoolean sentRecorded = new AtomicBoolean();
    private final AtomicBoolean contentObserved = new AtomicBoolean();
    private final AtomicBoolean outputObserved = new AtomicBoolean();

    QaGenerationCall(GenerationProvider provider, QaModelCallTrace trace,
            GenerationWorkContext context, QaModelCalls.QaCall call,
            GenerationProvider.GenerationRequest request, List<QaPorts.LlmMessage> traceInputs,
            Runnable beforeProvider, Consumer<GenerationProvider.GenerationDelta> onDelta,
            ToLongFunction<GenerationProvider.GenerationResult> sealer) {
        this.provider = provider;
        this.trace = trace;
        this.context = context;
        this.call = call;
        this.request = request;
        this.traceInputs = traceInputs;
        this.beforeProvider = beforeProvider;
        this.onDelta = onDelta;
        this.sealer = sealer;
    }

    GenerationProvider.GenerationResult execute(QaModelCalls calls) {
        QaModelCalls.CallResult result = calls.callStreamingTask(call, this::invoke);
        String outcomeFallback = sentRecorded.get() ? STREAM_FAILED : GENERATION_FAILED;
        trace.recordOutcomeIfPrepared(actualCallId, tracePrepared, sentRecorded, abortRef, result,
                outcomeFallback);
        RuntimeException abort = abortRef.get();
        if (abort != null) {
            if (QaModelCallTrace.isTraceFailure(abort)
                    || !dispatchConfirmed.get() && abort instanceof GenerationWorkFailure) {
                QaModelCallTrace.attachSuppressed(abort, traceFailureRef.get());
                throw abort;
            }
            GenerationWorkFailure failure = new GenerationWorkFailure(STREAM_FAILED, false, abort);
            QaModelCallTrace.attachSuppressed(failure, traceFailureRef.get());
            throw failure;
        }
        QaModelCallGateway.requireSuccess(result, GENERATION_FAILED, traceFailureRef.get());
        GenerationProvider.GenerationResult reply = resultRef.get();
        if (reply == null) {
            throw new GenerationWorkFailure(GENERATION_FAILED, false);
        }
        return reply;
    }

    private QaModelCalls.ProviderReply invoke(QaModelCalls.ProviderInvocation invocation) {
        UUID callId = invocation.callId();
        actualCallId.set(callId);
        try {
            prepare(invocation);
            authorize(invocation);
            recordSent(callId);
            return providerReply(invocation, callId);
        } catch (QaModelCallAbort aborted) {
            if (trace.enabled() && tracePrepared.get() && sentRecorded.get()) {
                partialOutput();
            }
            throw aborted;
        } catch (GenerationProvider.CallFailure failure) {
            if (trace.enabled() && tracePrepared.get()) {
                partialOutput();
            }
            return QaModelCallGateway.failureReply(failure);
        } catch (RuntimeException failure) {
            if (failure.getCause() instanceof QaModelCallAbort aborted) {
                throw aborted;
            }
            if (trace.enabled() && tracePrepared.get()) {
                partialOutput();
            }
            return QaModelCalls.ProviderReply.unknown("GENERATION_RESULT_UNKNOWN");
        }
    }

    private void prepare(QaModelCalls.ProviderInvocation invocation) {
        if (!trace.enabled()) {
            return;
        }
        try {
            trace.prepare(invocation, context.answerVersionId(), ModelUsagePort.Purpose.QA_GENERATION, "GENERATE",
                    traceInputs);
            tracePrepared.set(true);
        } catch (RuntimeException failure) {
            throw abort(QaModelCallTrace.traceFailure(failure));
        }
    }

    private void authorize(QaModelCalls.ProviderInvocation invocation) {
        try {
            invocation.timing().recheck(beforeProvider);
        } catch (RuntimeException failure) {
            throw abort(failure instanceof GenerationWorkFailure ? failure
                    : new GenerationWorkFailure(GENERATION_FAILED, false, failure));
        }
        try {
            QaModelCallGateway.verifySendWindow(invocation);
            dispatchConfirmed.set(true);
        } catch (RuntimeException failure) {
            throw abort(failure instanceof GenerationWorkFailure ? failure
                    : new GenerationWorkFailure(GENERATION_FAILED, false, failure));
        }
    }

    private void recordSent(UUID callId) {
        if (!trace.enabled()) {
            return;
        }
        try {
            trace.recordSent(callId);
            sentRecorded.set(true);
        } catch (RuntimeException failure) {
            throw abort(QaModelCallTrace.traceFailure(failure));
        }
    }

    private QaModelCalls.ProviderReply providerReply(QaModelCalls.ProviderInvocation invocation,
            UUID callId) {
        GenerationProvider.GenerationResult reply = provider.stream(request, delta -> {
            invocation.progress();
            forward(delta);
        });
        if (reply == null) {
            if (trace.enabled() && tracePrepared.get()) {
                partialOutput();
            }
            return QaModelCalls.ProviderReply.failure("GENERATION_RESPONSE_INVALID", false);
        }
        ModelCompletionReceipt receipt = seal(invocation, reply);
        if (!contentObserved.get() && reply.text().isBlank()) {
            partialOutput();
            return new QaModelCalls.ProviderReply(false, reply.usage().toBudgetUsage(),
                    reply.providerRequestId(), "QA_ANSWER_EMPTY", false, false, null);
        }
        if (trace.enabled() && tracePrepared.get()) {
            recordCompleteOutput(callId);
        }
        resultRef.set(reply);
        return new QaModelCalls.ProviderReply(true, reply.usage().toBudgetUsage(),
                reply.providerRequestId(), null, false, false, receipt);
    }

    private ModelCompletionReceipt seal(QaModelCalls.ProviderInvocation invocation,
            GenerationProvider.GenerationResult reply) {
        try {
            long finalBatchNo = sealer.applyAsLong(reply);
            return new ModelCompletionReceipt(context.generationId(), invocation.taskId(),
                    context.streamAttemptId(), context.streamProducerExecutionEpoch(),
                    finalBatchNo);
        } catch (RuntimeException failure) {
            throw abort(failure);
        }
    }

    private void recordCompleteOutput(UUID callId) {
        try {
            trace.recordOutput(callId, context.answerVersionId(), QaPorts.OutputStatus.PARTIAL);
        } catch (RuntimeException failure) {
            throw abort(QaModelCallTrace.traceFailure(failure));
        }
    }

    private void forward(GenerationProvider.GenerationDelta delta) {
        if (abortRef.get() != null) {
            throw new QaModelCallAbort(abortRef.get());
        }
        try {
            onDelta.accept(delta);
        } catch (RuntimeException failure) {
            abortRef.compareAndSet(null, failure);
            throw new QaModelCallAbort(failure);
        }
        if (delta.kind() == GenerationProvider.DeltaKind.CONTENT && !delta.text().isBlank()) {
            contentObserved.set(true);
        }
        outputObserved.set(true);
    }

    private void partialOutput() {
        if (!trace.enabled() || !tracePrepared.get()) {
            return;
        }
        trace.partialGenerationOutput(actualCallId, context.answerVersionId(), outputObserved,
                traceFailureRef);
    }

    private QaModelCallAbort abort(RuntimeException failure) {
        abortRef.compareAndSet(null, failure);
        return new QaModelCallAbort(failure);
    }
}
