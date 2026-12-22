package io.github.iy88.project2.generation;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.qa.generation.GenerationCompletionReceipt;
import io.github.iy88.project2.qa.generation.GenerationStreamPort;
import io.github.iy88.project2.qa.generation.QaGenerationContextEntity;
import io.github.iy88.project2.qa.generation.QaGenerationContextRepository;
import io.github.iy88.project2.qa.generation.QaGenerationEntity;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import io.github.iy88.project2.qa.generation.QaGenerationRepository.CommittedStreamTerminal;
import io.github.iy88.project2.qa.stream.StreamBatchCredentials;
import io.github.iy88.project2.qa.stream.StreamEvents;
import io.github.iy88.project2.qa.stream.StreamException;
import io.github.iy88.project2.qa.stream.StreamTerminalCredential;
import io.github.iy88.project2.qa.stream.StreamWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Real terminal bridge from generation to the stream slice. Successful terminals require the
 * immutable model completion receipt; the final batch number is read from that receipt and is
 * never inferred from the current generation watermark.
 */
public final class StreamWriterTerminalAdapter implements GenerationStreamPort {
    private static final String DEFAULT_FAILURE_CODE = "QA_GENERATION_FAILED";

    private final StreamWriter writer;
    private final GenerationCompletionReceipt.Reader receipts;
    private final QaGenerationRepository generations;
    private final QaPorts.QaMutationPort mutations;
    private final QaPorts.ContentReader content;
    private final QaPorts.UsageProjection usage;
    private final QaPorts.ContextMeter contextMeter;
    private final QaGenerationContextRepository contexts;
    private final QaPorts.LlmTracePort trace;

    public StreamWriterTerminalAdapter(StreamWriter writer, QaGenerationRepository generations,
            QaPorts.QaMutationPort mutations, QaPorts.ContentReader content,
            QaPorts.UsageProjection usage, GenerationCompletionReceipt.Reader receipts,
            QaPorts.ContextMeter contextMeter, QaGenerationContextRepository contexts,
            QaPorts.LlmTracePort trace) {
        this.writer = Objects.requireNonNull(writer, "writer");
        this.receipts = Objects.requireNonNull(receipts);
        this.generations = Objects.requireNonNull(generations, "generations");
        this.mutations = Objects.requireNonNull(mutations, "mutations");
        this.content = content;
        this.usage = usage;
        this.contextMeter = contextMeter;
        this.contexts = contexts;
        this.trace = trace;
    }

    @Override
    public void appendTerminalInTx(UUID sessionId, UUID answerVersionId, String terminalState,
            String failureCode, Instant endedAt) {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(answerVersionId, "answerVersionId");
        Objects.requireNonNull(endedAt, "endedAt");
        validateTerminalState(terminalState);
        LockedGeneration locked = lockGeneration(sessionId, answerVersionId);
        QaGenerationEntity generation = locked.generation();
        if (generation.terminal()) {
            requireMatchingTerminal(generation, terminalState);
            return;
        }
        prepareTerminalState(generation, terminalState);
        writeTerminal(generation, locked.lockedQa(), sessionId, answerVersionId,
                terminalState, failureCode);
    }

    private static void validateTerminalState(String terminalState) {
        if (!"COMPLETED".equals(terminalState) && !"FAILED".equals(terminalState)) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST,
                    "terminal state must be COMPLETED or FAILED");
        }
    }

    private LockedGeneration lockGeneration(UUID sessionId, UUID answerVersionId) {
        QaGenerationEntity probe = generations.findByAnswerVersionId(answerVersionId)
                .orElseThrow(() -> stale("generation does not exist for answer"));
        if (!probe.sessionId().equals(sessionId)) {
            throw stale("generation lock identity does not match");
        }
        QaPorts.LockedQa lockedQa = mutations.lockForGeneration(sessionId, probe.id(), answerVersionId);
        if (lockedQa == null) {
            throw stale("generation is no longer writable");
        }
        QaGenerationEntity generation = generations.findLocked(probe.id(), sessionId)
                .orElseThrow(() -> stale("generation does not exist"));
        if (!generation.answerVersionId().equals(answerVersionId)) {
            throw stale("generation answer identity does not match");
        }
        return new LockedGeneration(lockedQa, generation);
    }

    private static void requireMatchingTerminal(QaGenerationEntity generation, String terminalState) {
        if (!generation.state().name().equals(terminalState)) {
            throw new StreamException(StreamException.Code.TERMINAL_CONFLICT,
                    "generation already has a different terminal state");
        }
    }

    private static void prepareTerminalState(QaGenerationEntity generation, String terminalState) {
        if ("FAILED".equals(terminalState)) {
            if (!generation.prepareTerminalFailure()) {
                throw stale("generation cannot accept a failure terminal");
            }
        } else if (!"RUNNING".equals(generation.state().name())
                || generation.streamAttemptId() == null
                || generation.streamProducerExecutionEpoch() == null) {
            throw new MissingCompletionCredentialException(
                    "generation has no running stream attempt for completion");
        }
        if (generation.streamAttemptId() == null || generation.streamProducerExecutionEpoch() == null
                || generation.streamProducerExecutionEpoch() < 1) {
            throw stale("generation has no bound stream attempt");
        }
    }

    private void writeTerminal(QaGenerationEntity generation, QaPorts.LockedQa lockedQa,
            UUID sessionId, UUID answerVersionId, String terminalState, String failureCode) {
        GenerationCompletionReceipt receipt = "COMPLETED".equals(terminalState)
                ? resolveReceipt(generation) : null;
        int producerExecutionEpoch = generation.streamProducerExecutionEpoch();
        UUID attemptId = generation.streamAttemptId();
        StreamEvents.Terminal terminal = terminal(generation, lockedQa, terminalState, failureCode);
        long batchNo = Math.max(1L, generation.committedBatchNo() + 1L);
        StreamBatchCredentials credentials = new StreamBatchCredentials(generation.id(), sessionId,
                answerVersionId, attemptId, producerExecutionEpoch, batchNo,
                hash(terminalState + ":" + answerVersionId + ":" + failureCode));
        StreamTerminalCredential finalCredential = finalCredential(generation, answerVersionId,
                attemptId, producerExecutionEpoch, receipt);
        writer.terminal(credentials, terminal, finalCredential);
        if ("COMPLETED".equals(terminalState) && trace != null) {
            trace.promoteGenerationOutputInTx(answerVersionId);
        }
    }

    private static StreamTerminalCredential finalCredential(QaGenerationEntity generation,
            UUID answerVersionId, UUID attemptId, int producerExecutionEpoch,
            GenerationCompletionReceipt receipt) {
        StreamTerminalCredential finalCredential;
        if (receipt != null) {
            finalCredential = new StreamTerminalCredential(generation.id(), answerVersionId,
                    receipt.taskId(), receipt.attemptId(), receipt.producerExecutionEpoch(),
                    receipt.finalBatchNo());
        } else {
            UUID taskId = generation.activeModelTaskId() != null ? generation.activeModelTaskId()
                    : UUID.nameUUIDFromBytes(("qa-terminal:" + generation.id() + ":" + answerVersionId)
                            .getBytes(StandardCharsets.UTF_8));
            finalCredential = new StreamTerminalCredential(generation.id(), answerVersionId, taskId,
                    attemptId, producerExecutionEpoch, generation.committedBatchNo());
        }
        return finalCredential;
    }

    @Override
    public Optional<CommittedTerminal> committedTerminalInTx(UUID generationId, UUID answerVersionId) {
        QaGenerationEntity generation = generations.findById(generationId).orElse(null);
        if (generation == null || !generation.answerVersionId().equals(answerVersionId)) {
            return Optional.empty();
        }
        Optional<CommittedStreamTerminal> committed =
                generations.findTerminalStreamEvent(generation.sessionId(), answerVersionId);
        if (committed == null || committed.isEmpty()) {
            return Optional.empty();
        }
        CommittedStreamTerminal value = committed.get();
        String code = "FAILED".equals(value.terminalState())
                ? (value.failureCode() == null || value.failureCode().isBlank()
                        ? DEFAULT_FAILURE_CODE : value.failureCode())
                : value.failureCode();
        return Optional.of(new CommittedTerminal(value.terminalState(), code, value.endedAt()));
    }

    @Override
    public boolean canCompleteFromReceiptInTx(UUID generationId, UUID answerVersionId) {
        QaGenerationEntity generation = generations.findById(generationId).orElse(null);
        if (generation == null || generation.terminal()
                || !generation.answerVersionId().equals(answerVersionId)
                || !"RUNNING".equals(generation.state().name())) {
            return false;
        }
        try {
            resolveReceipt(generation);
            return true;
        } catch (MissingCompletionCredentialException missing) {
            return false;
        }
    }

    private GenerationCompletionReceipt resolveReceipt(QaGenerationEntity generation) {
        Optional<GenerationCompletionReceipt> found = generation.activeModelTaskId() != null
                ? receipts.findCompletionReceiptByTaskId(generation.activeModelTaskId())
                : receipts.findLatestCompletionReceipt(generation.id());
        if (found == null || found.isEmpty()) {
            throw new MissingCompletionCredentialException(
                    "immutable model completion receipt is missing");
        }
        GenerationCompletionReceipt receipt = found.get();
        if (!receipt.generationId().equals(generation.id())
                || generation.activeModelTaskId() != null
                        && !receipt.taskId().equals(generation.activeModelTaskId())
                || generation.streamAttemptId() == null
                || !receipt.attemptId().equals(generation.streamAttemptId())
                || generation.streamProducerExecutionEpoch() == null
                || receipt.producerExecutionEpoch() != generation.streamProducerExecutionEpoch()
                || receipt.finalBatchNo() != generation.committedBatchNo()) {
            throw new MissingCompletionCredentialException(
                    "immutable model completion receipt does not match the active attempt");
        }
        return receipt;
    }

    private StreamEvents.Terminal terminal(QaGenerationEntity generation, QaPorts.LockedQa lockedQa,
            String terminalState, String failureCode) {
        String historyRevision = Long.toString(lockedQa.historyRevision());
        List<QaViews.CitationView> citations = content == null ? List.of()
                : content.citationsByAnswer(generation.answerVersionId()).stream()
                        .map(QaPorts.CitationRecord::view).toList();
        QaViews.QueryTokenUsage tokenUsage = usage == null ? null
                : usage.readAnswerUsage(generation.answerVersionId());
        if (tokenUsage == null) {
            tokenUsage = QaViews.QueryTokenUsage.unknown();
        }
        QaViews.ContextUsage contextUsage = contextUsage(generation, terminalState);
        if ("COMPLETED".equals(terminalState)) {
            return StreamEvents.Terminal.completed(generation.answerVersionId(), historyRevision,
                    citations, tokenUsage, contextUsage);
        }
        String code = failureCode == null || failureCode.isBlank() ? DEFAULT_FAILURE_CODE : failureCode;
        return StreamEvents.Terminal.failed(generation.answerVersionId(), historyRevision,
                citations, tokenUsage, contextUsage, code, "生成失败", false);
    }

    private QaViews.ContextUsage contextUsage(QaGenerationEntity generation, String terminalState) {
        if (contextMeter == null || contexts == null) {
            return QaViews.ContextUsage.unavailable();
        }
        try {
            List<QaPorts.MessageRef> refs = new java.util.ArrayList<>();
            List<QaGenerationContextEntity> rows =
                    contexts.findByIdGenerationIdOrderByIdOrdinalAsc(generation.id());
            if (rows != null) {
                for (QaGenerationContextEntity row : rows) {
                    if (row == null) {
                        continue;
                    }
                    if (row.questionVersionId() != null) {
                        refs.add(QaPorts.MessageRef.user(row.questionVersionId()));
                    } else if (row.answerVersionId() != null) {
                        refs.add(QaPorts.MessageRef.assistant(row.answerVersionId()));
                    }
                }
            }
            if (refs.isEmpty() && generation.questionVersionId() != null) {
                refs.add(QaPorts.MessageRef.user(generation.questionVersionId()));
            }
            // Only a completed answer enters the default next-turn context; failure fragments do not.
            if ("COMPLETED".equals(terminalState)) {
                refs.add(QaPorts.MessageRef.assistant(generation.answerVersionId()));
            }
            QaViews.ContextUsage measured = contextMeter.measure(generation.sessionId(),
                    List.copyOf(refs), null, List.of());
            return measured == null ? QaViews.ContextUsage.unavailable() : measured;
        } catch (RuntimeException unavailable) {
            return QaViews.ContextUsage.unavailable();
        }
    }

    private static StreamException stale(String message) {
        return new StreamException(StreamException.Code.STALE_GENERATION, message);
    }

    private static String hash(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte item : digest) {
                hex.append(Character.forDigit((item >> 4) & 0xf, 16));
                hex.append(Character.forDigit(item & 0xf, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private record LockedGeneration(QaPorts.LockedQa lockedQa, QaGenerationEntity generation) {}
}
