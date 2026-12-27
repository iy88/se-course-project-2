package io.github.iy88.project2.qa.stream;

import io.github.iy88.project2.qa.QaPorts;

import org.springframework.transaction.support.TransactionOperations;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Transactional stream batch writer; generation locking and updates stay behind its callback. */
public final class JpaStreamWriter implements StreamWriter {
    private final QaPorts.QaMutationPort mutation;
    private final GenerationStreamCallback generation;
    private final QaPorts.QaEventPort events;
    private final StreamRepository batches;
    private final TransactionOperations transactions;
    private final Clock clock;
    private final QaPorts.OutputMessageStore output;

    public JpaStreamWriter(QaPorts.QaMutationPort mutation, GenerationStreamCallback generation,
            QaPorts.QaEventPort events, StreamRepository batches, TransactionOperations transactions,
            Clock clock, QaPorts.OutputMessageStore output) {
        this.mutation = Objects.requireNonNull(mutation, "mutation is required");
        this.generation = Objects.requireNonNull(generation, "generation is required");
        this.events = Objects.requireNonNull(events, "events is required");
        this.batches = Objects.requireNonNull(batches, "batches is required");
        this.transactions = Objects.requireNonNull(transactions, "transactions is required");
        this.clock = Objects.requireNonNull(clock, "clock is required");
        this.output = Objects.requireNonNull(output, "output is required");
    }

    @Override
    public WriteResult sources(StreamBatchCredentials credentials, StreamEvents.Sources sources) {
        Objects.requireNonNull(sources, "sources is required");
        requireAnswer(credentials, sources.answerVersionId());
        return writeContent(credentials, StreamEvents.SOURCES, sources, null);
    }

    @Override
    public WriteResult delta(StreamBatchCredentials credentials, StreamEvents.Delta delta) {
        Objects.requireNonNull(delta, "delta is required");
        requireAnswer(credentials, delta.answerVersionId());
        try {
            StreamEvents.Channel.from(delta.channel());
        } catch (IllegalArgumentException failure) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST,
                    "delta channel must be CONTENT or THINKING");
        }
        if (delta.textAppend() == null || delta.textAppend().isEmpty()) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST,
                    "delta textAppend must not be empty");
        }
        return writeContent(credentials, StreamEvents.DELTA, delta, delta);
    }

    private WriteResult writeContent(StreamBatchCredentials credentials, String eventType,
            Object payload, StreamEvents.Delta delta) {
        Objects.requireNonNull(credentials, "credentials are required");
        return transactions.execute(status -> {
            GenerationStreamCallback.GenerationStreamLock lock = lock(credentials, false);
            Optional<String> existing = batches.findBatchHash(credentials.generationId(),
                    credentials.attemptId(), credentials.batchNo());
            if (existing.isPresent()) {
                if (!existing.get().equals(credentials.payloadHash())) {
                    throw new StreamException(StreamException.Code.BATCH_CONFLICT,
                            "batch number was already committed with a different payload hash");
                }
                return new WriteResult(0, 0, lock.committedBatchNo(), true);
            }
            if (credentials.batchNo() != lock.committedBatchNo() + 1) {
                throw new StreamException(StreamException.Code.BATCH_GAP,
                        "batch number must be the next committed batch");
            }
            Instant now = Instant.now(clock);
            if (lock.generationDeadline() != null && !now.isBefore(lock.generationDeadline())) {
                throw new StreamException(StreamException.Code.STALE_GENERATION,
                        "generation deadline has expired");
            }
            if (delta != null) {
                UUID outputMessageId = output.openOutputMessageInTx(credentials.answerVersionId());
                if (!credentials.answerVersionId().equals(outputMessageId)) {
                    throw new StreamException(StreamException.Code.TERMINAL_CONFLICT,
                            "generation output message ID must equal the answer version ID");
                }
                output.appendChannelInTx(outputMessageId, delta.channel(), delta.textAppend());
            }
            if (payload instanceof StreamEvents.Sources sources) {
                batches.persistSources(sources);
            }
            long seq = events.appendInTx(credentials.sessionId(), credentials.answerVersionId(),
                    eventType, payload);
            batches.addBatch(credentials.generationId(), credentials.attemptId(),
                    credentials.producerExecutionEpoch(), credentials.batchNo(),
                    credentials.payloadHash(), now);
            generation.updateCommittedBatchInTx(credentials.generationId(), credentials.attemptId(),
                    credentials.producerExecutionEpoch(), credentials.batchNo());
            return new WriteResult(seq, seq, credentials.batchNo(), false);
        });
    }

    @Override
    public WriteResult terminal(StreamBatchCredentials credentials, StreamEvents.Terminal terminal,
            StreamTerminalCredential finalCredential) {
        Objects.requireNonNull(credentials, "credentials are required");
        Objects.requireNonNull(terminal, "terminal is required");
        Objects.requireNonNull(finalCredential, "finalCredential is required");
        requireAnswer(credentials, terminal.answerVersionId());
        String eventType = terminalEventType(terminal.state());
        if (!terminal.state().equals("COMPLETED") && !terminal.state().equals("FAILED")) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST,
                    "terminal state must be COMPLETED or FAILED");
        }
        requireTerminalCredential(credentials, finalCredential);
        return transactions.execute(status -> {
            GenerationStreamCallback.GenerationStreamLock lock = lock(credentials, true);
            var existing = batches.findTerminalEntity(credentials.sessionId(),
                    credentials.answerVersionId());
            if (existing.isPresent()) {
                if (lock.terminal() && terminal.state().equals(lock.state())
                        && existing.get().eventType().equals(eventType)) {
                    return new WriteResult(existing.get().seq(), existing.get().seq(),
                            lock.committedBatchNo(), true);
                }
                throw new StreamException(StreamException.Code.TERMINAL_CONFLICT,
                        "generation already has a different terminal state");
            }
            if (lock.terminal()) {
                throw new StreamException(StreamException.Code.TERMINAL_CONFLICT,
                        "generation is already terminal");
            }
            if (finalCredential.finalBatchNo() != lock.committedBatchNo()) {
                throw new StreamException(StreamException.Code.TERMINAL_CONFLICT,
                        "final batch credential does not match committed stream watermark");
            }
            if ("COMPLETED".equals(terminal.state())
                    && !generation.verifyFinalCredentialInTx(finalCredential)) {
                throw new StreamException(StreamException.Code.TERMINAL_CONFLICT,
                        "completion credential was not accepted");
            }
            Instant endedAt = Instant.now(clock);
            mutation.validateOwnerAndPath(credentials.sessionId(), credentials.generationId(),
                    credentials.answerVersionId());
            output.sealOutputMessageInTx(credentials.answerVersionId(), terminal.state());
            long revision = mutation.completeInTx(credentials.generationId(), credentials.answerVersionId(),
                    terminal.state(), terminal.code(), endedAt);
            long seq = events.appendInTx(credentials.sessionId(), credentials.answerVersionId(),
                    eventType, terminal.withHistoryRevision(revision));
            generation.markTerminalInTx(credentials.generationId(), credentials.answerVersionId(),
                    terminal.state(), terminal.code(), endedAt);
            return new WriteResult(seq, seq, lock.committedBatchNo(), false);
        });
    }

    private GenerationStreamCallback.GenerationStreamLock lock(StreamBatchCredentials credentials,
            boolean allowTerminal) {
        mutation.lockForGeneration(credentials.sessionId(), credentials.generationId(),
                credentials.answerVersionId());
        mutation.validateOwnerAndPath(credentials.sessionId(), credentials.generationId(),
                credentials.answerVersionId());
        GenerationStreamCallback.GenerationStreamLock lock = generation.lockStreamStateInTx(
                credentials.sessionId(), credentials.generationId(), credentials.answerVersionId());
        if (lock == null || !credentials.generationId().equals(lock.generationId())
                || !credentials.sessionId().equals(lock.sessionId())
                || !credentials.answerVersionId().equals(lock.answerVersionId())) {
            throw new StreamException(StreamException.Code.STALE_GENERATION,
                    "generation lock identity does not match the batch");
        }
        if (lock.terminal()) {
            if (allowTerminal) {
                return lock;
            }
            throw new StreamException(StreamException.Code.STALE_GENERATION,
                    "generation is already terminal");
        }
        if (!"RUNNING".equals(lock.state())
                || !credentials.attemptId().equals(lock.streamAttemptId())
                || credentials.producerExecutionEpoch() != lock.streamProducerExecutionEpoch()) {
            throw new StreamException(StreamException.Code.STALE_GENERATION,
                    "generation is not owned by this stream attempt and execution epoch");
        }
        return lock;
    }

    private void requireTerminalCredential(StreamBatchCredentials credentials,
            StreamTerminalCredential credential) {
        if (!credentials.generationId().equals(credential.generationId())
                || !credentials.answerVersionId().equals(credential.answerVersionId())
                || !credentials.attemptId().equals(credential.attemptId())
                || credentials.producerExecutionEpoch() != credential.producerExecutionEpoch()) {
            throw new StreamException(StreamException.Code.TERMINAL_CONFLICT,
                    "terminal credential does not belong to this stream attempt");
        }
    }

    private static void requireAnswer(StreamBatchCredentials credentials, UUID answerVersionId) {
        Objects.requireNonNull(credentials, "credentials are required");
        if (!credentials.answerVersionId().equals(answerVersionId)) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST,
                    "payload answerVersionId does not match batch credentials");
        }
    }

    private static String terminalEventType(String state) {
        return switch (state == null ? "" : state) {
            case "COMPLETED" -> StreamEvents.COMPLETED;
            case "FAILED" -> StreamEvents.FAILED;
            default -> throw new StreamException(StreamException.Code.INVALID_REQUEST,
                    "terminal state must be COMPLETED or FAILED");
        };
    }
}
