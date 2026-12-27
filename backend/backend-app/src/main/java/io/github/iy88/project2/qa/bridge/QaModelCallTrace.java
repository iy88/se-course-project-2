package io.github.iy88.project2.qa.bridge;

import io.github.iy88.project2.contracts.course.ModelDispatchTiming;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.model.QaModelCalls;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.call.QaLlmTrace;
import io.github.iy88.project2.qa.call.QaLlmTraceMessages;
import io.github.iy88.project2.qa.generation.GenerationWorkContext;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import io.github.iy88.project2.qa.rag.RagMessage;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Persists one-time call trace facts in separately committed transactions. */
final class QaModelCallTrace {
    private static final String TRACE_FAILED = "QA_CALL_TRACE_FAILED";

    private final QaLlmTrace trace;
    private final TransactionRunner transactions;
    private final Clock clock;
    private final String pricingVersion;

    QaModelCallTrace(QaLlmTrace trace, TransactionRunner transactions, Clock clock,
            String pricingVersion) {
        this.trace = trace;
        if (trace == null) {
            this.transactions = transactions;
            this.clock = clock == null ? Clock.systemUTC() : clock;
        } else {
            this.transactions = Objects.requireNonNull(transactions, "transactions");
            this.clock = Objects.requireNonNull(clock, "clock");
        }
        this.pricingVersion = pricingVersion;
    }

    boolean enabled() {
        return trace != null;
    }

    UUID retryOfCallId(GenerationWorkContext context, String stage) {
        if (!enabled()) {
            return null;
        }
        return transactions.inTransaction(() ->
                trace.findRetryOfCallId(context.generationId(), stage).orElse(null));
    }

    List<QaPorts.LlmMessage> inputs(GenerationWorkContext context, List<RagMessage> messages) {
        return enabled() ? QaLlmTraceMessages.build(context, messages) : List.of();
    }

    void prepare(QaModelCalls.ProviderInvocation invocation, UUID fallbackAnswerId,
            ModelUsagePort.Purpose purpose, String stage, List<QaPorts.LlmMessage> inputs) {
        UUID callId = invocation.callId();
        UUID answerVersionId = invocation.answerVersionId() != null
                ? invocation.answerVersionId() : fallbackAnswerId;
        QaPorts.LlmCall traceCall = new QaPorts.LlmCall(callId, answerVersionId,
                invocation.taskId(), invocation.itemId(), purpose.name(), stage,
                invocation.provider(), invocation.model(), pricingVersion,
                QaPorts.CallStatus.OUTBOUND_AUTHORIZED, null, QaPorts.OutputStatus.NONE,
                clock.instant(), null, null, null);
        invocation.timing().measure(ModelDispatchTiming.Stage.TRACE, () -> transactions.inTransaction(() -> {
            trace.recordCallInTx(traceCall);
            if (inputs != null && !inputs.isEmpty()) {
                trace.recordInputsInTx(callId, inputs);
            }
            return null;
        }));
    }

    void recordSent(UUID callId) {
        transactions.inTransaction(() -> {
            trace.recordSentInTx(callId, clock.instant());
            return null;
        });
    }

    void recordOutcome(UUID callId, QaPorts.CallStatus status, Instant endedAt,
            String failureCode) {
        transactions.inTransaction(() -> {
            trace.recordOutcomeInTx(callId, status, endedAt, failureCode);
            return null;
        });
    }

    void recordOutput(UUID callId, UUID outputMessageId, QaPorts.OutputStatus outputStatus) {
        Instant now = clock.instant();
        transactions.inTransaction(() -> {
            trace.recordOutputInTx(new QaPorts.CallOutputBinding(callId, outputMessageId,
                    outputStatus, now));
            return null;
        });
    }

    UUID recordAuxiliaryOutput(String stage, UUID callId, String content, String thinking,
            QaPorts.OutputStatus outputStatus) {
        UUID outputMessageId = UUID.randomUUID();
        Instant now = clock.instant();
        transactions.inTransaction(() -> {
            trace.recordAuxiliaryOutputMessageInTx(stage, outputMessageId, content, thinking, outputStatus, now);
            trace.recordOutputInTx(new QaPorts.CallOutputBinding(callId, outputMessageId,
                    outputStatus, now));
            return null;
        });
        return outputMessageId;
    }

    void partialAuxiliaryOutput(String stage, UUID callId, StringBuilder content, StringBuilder thinking,
            AtomicReference<RuntimeException> traceFailureRef) {
        if (!enabled()) {
            return;
        }
        String partial = content.toString();
        String thought = thinking.length() == 0 ? null : thinking.toString();
        if (partial.isEmpty() && thought == null) {
            return;
        }
        try {
            recordAuxiliaryOutput(stage, callId, partial, thought, QaPorts.OutputStatus.PARTIAL);
        } catch (RuntimeException failure) {
            traceFailureRef.compareAndSet(null, failure);
        }
    }

    void partialGenerationOutput(AtomicReference<UUID> callId, UUID answerVersionId,
            AtomicBoolean outputObserved, AtomicReference<RuntimeException> traceFailureRef) {
        if (!enabled() || callId.get() == null || !outputObserved.get()) {
            return;
        }
        try {
            recordOutput(callId.get(), answerVersionId, QaPorts.OutputStatus.PARTIAL);
        } catch (RuntimeException failure) {
            traceFailureRef.compareAndSet(null, failure);
        }
    }

    void recordOutcomeIfPrepared(AtomicReference<UUID> actualCallId,
            AtomicBoolean tracePrepared, AtomicBoolean sentRecorded,
            AtomicReference<RuntimeException> abortRef, QaModelCalls.CallResult result,
            String fallbackCode) {
        if (!enabled() || !tracePrepared.get() || actualCallId.get() == null) {
            return;
        }
        Outcome outcome = resolveOutcome(abortRef.get(), sentRecorded.get(), result, fallbackCode);
        try {
            recordOutcome(actualCallId.get(), outcome.status(), clock.instant(), outcome.code());
        } catch (RuntimeException failure) {
            throw traceFailure(failure);
        }
    }

    private static Outcome resolveOutcome(RuntimeException abort, boolean sent,
            QaModelCalls.CallResult result, String fallbackCode) {
        if (abort != null) {
            return new Outcome(sent ? QaPorts.CallStatus.UNKNOWN : QaPorts.CallStatus.FAILED,
                    failureCode(abort, fallbackCode));
        }
        if (result != null && result.succeeded()) {
            return new Outcome(QaPorts.CallStatus.SUCCEEDED, null);
        }
        if (isUnknown(result)) {
            String code = result.errorCode() == null || result.errorCode().isBlank()
                    ? fallbackCode : result.errorCode();
            return new Outcome(QaPorts.CallStatus.UNKNOWN, code);
        }
        boolean hasCode = result != null && result.errorCode() != null
                && !result.errorCode().isBlank();
        String code = hasCode ? result.errorCode() : failureCode(abort, fallbackCode);
        return new Outcome(QaPorts.CallStatus.FAILED, code);
    }

    private static boolean isUnknown(QaModelCalls.CallResult result) {
        return result != null && (result.state() == QaModelCalls.CallState.UNKNOWN
                || result.outcome() == ModelUsagePort.Outcome.UNKNOWN);
    }

    static String failureCode(RuntimeException failure, String fallback) {
        if (failure instanceof GenerationWorkFailure work && work.failureCode() != null
                && !work.failureCode().isBlank()) {
            return work.failureCode();
        }
        if (failure != null) {
            String message = failure.getMessage();
            if (message != null && message.matches("[A-Z][A-Z0-9_]{2,63}")) {
                return message;
            }
        }
        return fallback;
    }

    static GenerationWorkFailure traceFailure(RuntimeException cause) {
        return new GenerationWorkFailure(TRACE_FAILED, false, cause);
    }

    static boolean isTraceFailure(RuntimeException failure) {
        return failure instanceof GenerationWorkFailure work
                && TRACE_FAILED.equals(work.failureCode());
    }

    static void attachSuppressed(RuntimeException primary, RuntimeException suppressed) {
        if (primary != null && suppressed != null && suppressed != primary) {
            primary.addSuppressed(suppressed);
        }
    }

    private record Outcome(QaPorts.CallStatus status, String code) {
    }
}
