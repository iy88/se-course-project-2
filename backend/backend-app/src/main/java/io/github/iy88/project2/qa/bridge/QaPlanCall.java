package io.github.iy88.project2.qa.bridge;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.model.QaModelCalls;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.generation.GenerationWorkContext;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Runs one bounded QA_PLAN provider call with trace ordering and abort handling. */
final class QaPlanCall {
    private final GenerationProvider provider;
    private final QaModelCallTrace trace;
    private final GenerationWorkContext context;
    private final GenerationProvider.GenerationRequest request;
    private final List<QaPorts.LlmMessage> traceInputs;
    private final Runnable beforeProvider;
    private final AtomicReference<String> textRef = new AtomicReference<>();
    private final AtomicReference<RuntimeException> abortRef = new AtomicReference<>();
    private final AtomicReference<RuntimeException> traceFailureRef = new AtomicReference<>();
    private final AtomicReference<UUID> actualCallId = new AtomicReference<>();
    private final AtomicBoolean tracePrepared = new AtomicBoolean();
    private final AtomicBoolean sentRecorded = new AtomicBoolean();
    private final StringBuilder collected = new StringBuilder();
    private final StringBuilder collectedThinking = new StringBuilder();

    QaPlanCall(GenerationProvider provider, QaModelCallTrace trace, GenerationWorkContext context,
            GenerationProvider.GenerationRequest request, List<QaPorts.LlmMessage> traceInputs,
            Runnable beforeProvider) {
        this.provider = provider;
        this.trace = trace;
        this.context = context;
        this.request = request;
        this.traceInputs = traceInputs;
        this.beforeProvider = beforeProvider;
    }

    String execute(QaModelCalls calls, QaModelCalls.QaCall call) {
        QaModelCalls.CallResult result = calls.call(call, this::invoke);
        trace.recordOutcomeIfPrepared(actualCallId, tracePrepared, sentRecorded, abortRef, result,
                "PLAN_FAILED");
        RuntimeException abort = abortRef.get();
        if (abort != null) {
            QaModelCallTrace.attachSuppressed(abort, traceFailureRef.get());
            throw abort;
        }
        QaModelCallGateway.requireSuccess(result, "PLAN_FAILED", traceFailureRef.get());
        String text = textRef.get();
        if (text == null) {
            throw new GenerationWorkFailure("PLAN_RESPONSE_INVALID", false);
        }
        return text;
    }

    private QaModelCalls.ProviderReply invoke(QaModelCalls.ProviderInvocation invocation) {
        UUID callId = invocation.callId();
        actualCallId.set(callId);
        try {
            prepare(invocation);
            authorize(invocation);
            recordSent(callId);
            return providerReply(callId);
        } catch (QaModelCallAbort aborted) {
            throw aborted;
        } catch (GenerationProvider.CallFailure failure) {
            partialOutput(callId);
            return QaModelCallGateway.failureReply(failure);
        } catch (RuntimeException failure) {
            if (failure.getCause() instanceof QaModelCallAbort aborted) {
                throw aborted;
            }
            partialOutput(callId);
            return QaModelCalls.ProviderReply.unknown("PLAN_RESULT_UNKNOWN");
        }
    }

    private void prepare(QaModelCalls.ProviderInvocation invocation) {
        if (!trace.enabled()) {
            return;
        }
        try {
            trace.prepare(invocation, context, ModelUsagePort.Purpose.QA_PLAN, "PLAN", traceInputs);
            tracePrepared.set(true);
        } catch (RuntimeException failure) {
            throw abort(QaModelCallTrace.traceFailure(failure));
        }
    }

    private void authorize(QaModelCalls.ProviderInvocation invocation) {
        try {
            beforeProvider.run();
            invocation.verifySendWindow();
        } catch (RuntimeException failure) {
            throw abort(failure);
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

    private QaModelCalls.ProviderReply providerReply(UUID callId) {
        GenerationProvider.GenerationResult reply = provider.stream(request, this::collect);
        if (reply == null) {
            partialOutput(callId);
            return QaModelCalls.ProviderReply.failure("PLAN_RESPONSE_INVALID", false);
        }
        String text = reply.text().isBlank() ? collected.toString() : reply.text();
        String thought = planThinking(reply, collectedThinking);
        textRef.set(text);
        recordCompleteOutput(callId, text, thought);
        return QaModelCalls.ProviderReply.success(reply.providerRequestId(),
                reply.usage().toBudgetUsage());
    }

    private void collect(GenerationProvider.GenerationDelta delta) {
        if (delta.kind().isContent()) {
            collected.append(delta.text());
        } else if (delta.kind().isThinking()) {
            collectedThinking.append(delta.text());
        }
    }

    private void recordCompleteOutput(UUID callId, String text, String thought) {
        if (!trace.enabled() || !tracePrepared.get()) {
            return;
        }
        if (text.isEmpty() && thought == null) {
            return;
        }
        try {
            trace.recordPlanOutput(callId, text, thought, QaPorts.OutputStatus.COMPLETE);
        } catch (RuntimeException failure) {
            throw abort(QaModelCallTrace.traceFailure(failure));
        }
    }

    private void partialOutput(UUID callId) {
        if (!trace.enabled() || !tracePrepared.get()) {
            return;
        }
        trace.partialPlanOutput(callId, collected, collectedThinking, traceFailureRef);
    }

    private QaModelCallAbort abort(RuntimeException failure) {
        abortRef.compareAndSet(null, failure);
        return new QaModelCallAbort(failure);
    }

    private static String planThinking(GenerationProvider.GenerationResult reply,
            StringBuilder collectedThinking) {
        if (reply != null) {
            String thinking = reply.thinking();
            if (thinking != null && !thinking.isEmpty()) {
                return thinking;
            }
        }
        return collectedThinking.length() == 0 ? null : collectedThinking.toString();
    }
}
