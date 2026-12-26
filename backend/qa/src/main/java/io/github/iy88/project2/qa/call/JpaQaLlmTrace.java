package io.github.iy88.project2.qa.call;

import io.github.iy88.project2.qa.QaPorts;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;

/**
 * PostgreSQL implementation of the QA LLM trace port. V10 qa_llm_message stores the single raw
 * source columns, qa_llm_call stores QA trace state and output binding, and attempt metadata is
 * read through {@link LlmCallMetadataSource}. Native SQL is used for ordered child rows and
 * deferrable constraints that JPA cannot express without duplicating V10 triggers.
 */
public class JpaQaLlmTrace implements QaLlmTrace {
    private static final String SOURCE_TITLE = "TITLE_OUTPUT";
    private static final String SOURCE_PLAN = "PLAN_OUTPUT";
    private static final String SOURCE_SYSTEM = "SYSTEM_TEMPLATE";
    private static final String SOURCE_CONTEXT = "APPLICATION_CONTEXT";
    private static final String SOURCE_QUESTION = "QUESTION_VERSION";
    private static final String SOURCE_ANSWER = "ANSWER_VERSION";
    private static final String SOURCE_ASSISTANT = "ASSISTANT_OUTPUT";
    private static final String SOURCE_EFFECTIVE = "EFFECTIVE_INPUT";
    private static final Set<String> SOURCES = Set.of(SOURCE_SYSTEM, SOURCE_CONTEXT,
            SOURCE_QUESTION, SOURCE_ANSWER, SOURCE_PLAN, SOURCE_TITLE, SOURCE_ASSISTANT, SOURCE_EFFECTIVE);

    private final EntityManager entities;
    private final LlmCallMetadataSource metadata;
    private final Clock clock;
    private final JpaQaLlmTraceObjects objects;

    public JpaQaLlmTrace(EntityManager entities, LlmCallMetadataSource metadata, Clock clock) {
        this.entities = Objects.requireNonNull(entities, "entities");
        this.metadata = Objects.requireNonNull(metadata, "metadata");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.objects = new JpaQaLlmTraceObjects(this.entities);
    }

    @Override
    @Transactional
    public void recordCallInTx(QaPorts.LlmCall call) {
        Objects.requireNonNull(call, "call");
        UUID generationId = resolveGenerationId(call.answerVersionId());
        String stage = normalizeStage(call.stage());
        QaPorts.OutputStatus outputStatus = call.outputStatus() == null
                ? QaPorts.OutputStatus.NONE : call.outputStatus();
        validateCallOutput(call, stage, outputStatus);
        List<?> rows = findCallRow(call.callId());
        if (!rows.isEmpty()) {
            validateCallReplay(call, generationId, stage, (Object[]) rows.getFirst());
            return;
        }
        insertCall(call, generationId, stage, outputStatus);
    }

    private static void validateCallOutput(QaPorts.LlmCall call, String stage,
            QaPorts.OutputStatus outputStatus) {
        validateOutputBinding(stage, call.answerVersionId(), call.outputMessageId(), outputStatus);
        boolean unsent = call.status() == QaPorts.CallStatus.PREPARED
                || call.status() == QaPorts.CallStatus.OUTBOUND_AUTHORIZED;
        if (unsent && outputStatus != QaPorts.OutputStatus.NONE) {
            throw new IllegalArgumentException("Unsent call cannot bind output");
        }
    }

    private List<?> findCallRow(UUID callId) {
        return entities.createNativeQuery("""
                SELECT generation_id, stage, call_status, output_status, output_message_id,
                       output_bound_at, created_at, updated_at
                FROM public.qa_llm_call WHERE call_id = :callId
                """).setParameter("callId", callId).getResultList();
    }

    private static void validateCallReplay(QaPorts.LlmCall call, UUID generationId, String stage,
            Object[] row) {
        if (!generationId.equals(uuid(row[0])) || !stage.equals(text(row[1]))) {
            throw new IllegalStateException("CALL_TRACE_CONFLICT");
        }
        UUID existingOutput = uuid(row[4]);
        UUID outputMessageId = call.outputMessageId();
        if (existingOutput != null && outputMessageId != null
                && !existingOutput.equals(outputMessageId)) {
            throw new IllegalStateException("CALL_OUTPUT_CONFLICT");
        }
        if (existingOutput == null && outputMessageId != null) {
            throw new IllegalStateException("CALL_OUTPUT_REQUIRES_RECORD_OUTPUT");
        }
    }

    private void insertCall(QaPorts.LlmCall call, UUID generationId, String stage,
            QaPorts.OutputStatus outputStatus) {
        Instant now = clock.instant();
        Instant createdAt = call.startedAt() == null ? now : call.startedAt();
        Instant updatedAt = latest(createdAt, call.sentAt(), call.endedAt());
        Instant outputBoundAt = outputBoundAt(call, outputStatus, now);
        int inserted = entities.createNativeQuery("""
                INSERT INTO public.qa_llm_call
                    (call_id, generation_id, stage, call_status, output_status,
                     output_message_id, output_bound_at, created_at, updated_at)
                VALUES (:callId, :generationId, :stage, :callStatus, :outputStatus,
                        :outputMessageId, :outputBoundAt, :createdAt, :updatedAt)
                """)
                .setParameter("callId", call.callId())
                .setParameter("generationId", generationId)
                .setParameter("stage", stage)
                .setParameter("callStatus", call.status().name())
                .setParameter("outputStatus", outputStatus.name())
                .setParameter("outputMessageId", call.outputMessageId())
                .setParameter("outputBoundAt", outputBoundAt)
                .setParameter("createdAt", createdAt)
                .setParameter("updatedAt", updatedAt)
                .executeUpdate();
        if (inserted != 1) {
            throw new IllegalStateException("QA_CALL_TRACE_FAILED");
        }
    }

    private static Instant outputBoundAt(QaPorts.LlmCall call, QaPorts.OutputStatus outputStatus,
            Instant now) {
        if (outputStatus == QaPorts.OutputStatus.NONE) {
            return null;
        }
        if (call.endedAt() != null) {
            return call.endedAt();
        }
        if (call.sentAt() != null) {
            return call.sentAt();
        }
        return now;
    }

    @Override
    @Transactional
    public void recordAuxiliaryOutputMessageInTx(String stage, UUID messageId, String content, String thinking,
            QaPorts.OutputStatus outputStatus, Instant createdAt) {
        Objects.requireNonNull(messageId, "messageId");
        Objects.requireNonNull(outputStatus, "outputStatus");
        String outputSource = switch (stage) {
            case "PLAN" -> SOURCE_PLAN;
            case "TITLE" -> SOURCE_TITLE;
            default -> throw new IllegalArgumentException("Unsupported internal output stage");
        };
        String body = content == null ? "" : content;
        String thought = normalizeThinking(thinking);
        if (outputStatus == QaPorts.OutputStatus.NONE) {
            return;
        }
        String status = outputStatus == QaPorts.OutputStatus.COMPLETE ? "COMPLETED" : "FAILED";
        Instant now = createdAt == null ? clock.instant() : createdAt;
        if (matchesAuxiliaryOutput(messageId, status, body, thought, outputSource)) {
            return;
        }
        if (!insertMessage(messageId, "ASSISTANT", status, body, thought, null, outputSource, null, now)
                && !matchesAuxiliaryOutput(messageId, status, body, thought, outputSource)) {
            throw new IllegalStateException("QA_CALL_TRACE_FAILED");
        }
    }

    private boolean matchesAuxiliaryOutput(UUID messageId, String status, String body, String thought,
            String outputSource) {
        List<?> rows = entities.createNativeQuery("""
                SELECT role, content, thinking, answer_version_id, message_status, source,
                       source_version_id
                FROM public.qa_llm_message WHERE message_id = :messageId
                """).setParameter("messageId", messageId).getResultList();
        if (!rows.isEmpty()) {
            Object[] row = (Object[]) rows.getFirst();
            if (!"ASSISTANT".equals(text(row[0])) || uuid(row[3]) != null
                    || !body.equals(text(row[1])) || !Objects.equals(thought, text(row[2]))
                    || !status.equals(text(row[4])) || !outputSource.equals(text(row[5]))
                    || uuid(row[6]) != null) {
                throw new IllegalStateException("MESSAGE_IMMUTABLE_CONFLICT");
            }
            return true;
        }
        return false;
    }

    @Override
    @Transactional
    public void recordInputsInTx(UUID callId, List<QaPorts.LlmMessage> orderedMessages) {
        Objects.requireNonNull(callId, "callId");
        if (!callExists(callId)) {
            throw new IllegalStateException("CALL_NOT_FOUND");
        }
        List<QaPorts.LlmMessage> messages = orderedMessages == null ? List.of() : orderedMessages;
        if (messages.isEmpty()) {
            return;
        }
        Instant now = clock.instant();
        for (int ordinal = 0; ordinal < messages.size(); ordinal++) {
            QaPorts.LlmMessage message = Objects.requireNonNull(messages.get(ordinal), "message");
            String role = normalizeRole(message.role());
            String content = message.content() == null ? "" : message.content();
            String thinking = normalizeThinking(message.thinking());
            if (!"ASSISTANT".equals(role) && thinking != null) {
                throw new IllegalArgumentException("Only assistant messages may carry thinking");
            }
            PersistedSource source = persistedSource(message, role);
            upsertInputMessage(message.messageId(), role, content, thinking, source, now);
            upsertCallInput(callId, ordinal, message.messageId());
            objects.upsertReferences(callId, ordinal, message, content);
        }
    }

    private PersistedSource persistedSource(QaPorts.LlmMessage message, String role) {
        String raw = message.source();
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("A message requires a source");
        }
        String source = raw.trim().toUpperCase(Locale.ROOT);
        if (!SOURCES.contains(source)) {
            throw new IllegalArgumentException("Unsupported message source");
        }
        UUID versionId = message.sourceVersionId();
        UUID answerVersionId = null;
        String persisted = source;
        UUID persistedVersionId = versionId;
        if (SOURCE_ASSISTANT.equals(source)) {
            if (!"ASSISTANT".equals(role)) {
                throw new IllegalArgumentException(
                        "ASSISTANT_OUTPUT source requires assistant role");
            }
            if (versionId == null) {
                throw new IllegalArgumentException(
                        "ASSISTANT_OUTPUT source requires answer version");
            }
            answerVersionId = versionId;
            persistedVersionId = null;
        } else if (SOURCE_ANSWER.equals(source)) {
            if ("ASSISTANT".equals(role) && versionId != null
                    && message.messageId().equals(versionId)) {
                persisted = SOURCE_ASSISTANT;
                answerVersionId = versionId;
                persistedVersionId = null;
            }
        } else if ((SOURCE_PLAN.equals(source) || SOURCE_TITLE.equals(source)) && !"ASSISTANT".equals(role)) {
            throw new IllegalArgumentException("Internal output requires assistant role");
        }
        return new PersistedSource(persisted, persistedVersionId, answerVersionId);
    }

    private void upsertInputMessage(UUID messageId, String role, String content, String thinking,
            PersistedSource source, Instant now) {
        if (matchesInput(messageId, role, content, thinking, source)) {
            return;
        }
        if (source.answerVersionId() != null) {
            List<?> answerRows = entities.createNativeQuery("""
                    SELECT message_id FROM public.qa_llm_message
                    WHERE answer_version_id = :answerVersionId
                    """).setParameter("answerVersionId", source.answerVersionId()).getResultList();
            for (Object item : answerRows) {
                if (!messageId.equals(uuid(item))) {
                    throw new IllegalStateException("MESSAGE_IMMUTABLE_CONFLICT");
                }
            }
        }
        String status = !content.isEmpty() || thinking != null ? "COMPLETED" : "FAILED";
        // Two workers can see the same deterministic prompt ID for the first time concurrently.
        // After the unique-index wait, READ COMMITTED sees the winner in a fresh statement.
        if (!insertMessage(messageId, role, status, content, thinking, source.answerVersionId(),
                source.source(), source.sourceVersionId(), now)
                && !matchesInput(messageId, role, content, thinking, source)) {
            throw new IllegalStateException("QA_CALL_TRACE_FAILED");
        }
    }

    private boolean matchesInput(UUID messageId, String role, String content, String thinking,
            PersistedSource source) {
        List<?> rows = entities.createNativeQuery("""
                SELECT message_id, role, content, thinking, source, source_version_id,
                       answer_version_id, message_status
                FROM public.qa_llm_message WHERE message_id = :messageId
                """).setParameter("messageId", messageId).getResultList();
        if (!rows.isEmpty()) {
            Object[] row = (Object[]) rows.getFirst();
            UUID existingAnswer = uuid(row[6]);
            boolean thinkingCompatible = Objects.equals(thinking, text(row[3]))
                    || existingAnswer != null && thinking == null;
            if (!role.equals(text(row[1])) || !content.equals(text(row[2]))
                    || !thinkingCompatible
                    || !source.source().equals(text(row[4]))
                    || !Objects.equals(source.sourceVersionId(), uuid(row[5]))
                    || !Objects.equals(source.answerVersionId(), existingAnswer)) {
                throw new IllegalStateException("MESSAGE_IMMUTABLE_CONFLICT");
            }
            return true;
        }
        return false;
    }

    private boolean insertMessage(UUID messageId, String role, String status, String content,
            String thinking, UUID answerVersionId, String source, UUID sourceVersionId,
            Instant now) {
        int inserted = entities.createNativeQuery("""
                INSERT INTO public.qa_llm_message
                    (message_id, role, message_status, content, thinking, source,
                     source_version_id, answer_version_id, created_at, updated_at, sealed_at)
                VALUES (:messageId, :role, :status, :content, :thinking, :source,
                        :sourceVersionId, :answerVersionId, :createdAt, :updatedAt, :sealedAt)
                ON CONFLICT (message_id) DO NOTHING
                """)
                .setParameter("messageId", messageId)
                .setParameter("role", role)
                .setParameter("status", status)
                .setParameter("content", content)
                .setParameter("thinking", thinking)
                .setParameter("source", source)
                .setParameter("sourceVersionId", sourceVersionId)
                .setParameter("answerVersionId", answerVersionId)
                .setParameter("createdAt", now)
                .setParameter("updatedAt", now)
                .setParameter("sealedAt", now)
                .executeUpdate();
        return inserted == 1;
    }

    private void upsertCallInput(UUID callId, int ordinal, UUID messageId) {
        entities.createNativeQuery("""
                INSERT INTO public.qa_llm_call_input (call_id, ordinal, message_id)
                VALUES (:callId, :ordinal, :messageId)
                ON CONFLICT (call_id, ordinal) DO NOTHING
                """)
                .setParameter("callId", callId)
                .setParameter("ordinal", ordinal)
                .setParameter("messageId", messageId)
                .executeUpdate();
        List<?> rows = entities.createNativeQuery("""
                SELECT message_id FROM public.qa_llm_call_input
                WHERE call_id = :callId AND ordinal = :ordinal
                """).setParameter("callId", callId).setParameter("ordinal", ordinal)
                .getResultList();
        if (rows.isEmpty() || !messageId.equals(uuid(rows.getFirst()))) {
            throw new IllegalStateException("CALL_INPUT_CONFLICT");
        }
    }

    @Override
    @Transactional
    public void recordSentInTx(UUID callId, Instant sentAt) {
        Objects.requireNonNull(callId, "callId");
        Objects.requireNonNull(sentAt, "sentAt");
        int updated = entities.createNativeQuery("""
                UPDATE public.qa_llm_call
                SET call_status = 'SENT', updated_at = GREATEST(updated_at, :changedAt)
                WHERE call_id = :callId
                  AND call_status IN ('PREPARED', 'OUTBOUND_AUTHORIZED')
                """).setParameter("changedAt", sentAt).setParameter("callId", callId)
                .executeUpdate();
        if (updated == 1) {
            return;
        }
        List<?> rows = entities.createNativeQuery("""
                SELECT call_status FROM public.qa_llm_call WHERE call_id = :callId
                """).setParameter("callId", callId).getResultList();
        if (rows.isEmpty()) {
            throw new IllegalStateException("CALL_NOT_FOUND");
        }
        String status = text(rows.getFirst());
        if ("SENT".equals(status) || isTerminal(status)) {
            return;
        }
        throw new IllegalStateException("CALL_STATUS_CONFLICT");
    }

    @Override
    @Transactional
    public void recordOutputInTx(QaPorts.CallOutputBinding binding) {
        Objects.requireNonNull(binding, "binding");
        List<?> rows = findOutputBinding(binding.callId());
        if (rows.isEmpty()) {
            throw new IllegalStateException("CALL_NOT_FOUND");
        }
        Object[] row = (Object[]) rows.getFirst();
        String stage = text(row[1]);
        String callStatus = text(row[2]);
        String existingStatus = text(row[3]);
        UUID existingMessageId = uuid(row[4]);
        UUID answerVersionId = uuid(row[7]);
        QaPorts.OutputStatus requestedStatus = binding.outputStatus();
        UUID requestedMessageId = binding.outputMessageId();
        if (requestedStatus == QaPorts.OutputStatus.NONE) {
            rejectMissingOutput(requestedMessageId, existingMessageId);
            return;
        }
        validateOutputBinding(stage, answerVersionId, requestedMessageId, requestedStatus);
        if (existingMessageId != null) {
            applyExistingOutput(binding, existingMessageId, existingStatus, requestedStatus,
                    requestedMessageId);
            return;
        }
        if ("PREPARED".equals(callStatus) || "OUTBOUND_AUTHORIZED".equals(callStatus)) {
            throw new IllegalStateException("CALL_NOT_SENT");
        }
        bindCallOutput(binding, requestedStatus, requestedMessageId);
    }

    private List<?> findOutputBinding(UUID callId) {
        return entities.createNativeQuery("""
                SELECT c.generation_id, c.stage, c.call_status, c.output_status,
                       c.output_message_id, c.output_bound_at, c.updated_at,
                       g.answer_version_id
                FROM public.qa_llm_call c
                JOIN public.qa_generation g ON g.id = c.generation_id
                WHERE c.call_id = :callId
                """).setParameter("callId", callId).getResultList();
    }

    private static void rejectMissingOutput(UUID requestedMessageId, UUID existingMessageId) {
        if (requestedMessageId != null) {
            throw new IllegalArgumentException(
                    "NONE output status requires no output message");
        }
        if (existingMessageId != null) {
            throw new IllegalStateException("CALL_OUTPUT_CONFLICT");
        }
    }

    private void applyExistingOutput(QaPorts.CallOutputBinding binding, UUID existingMessageId,
            String existingStatus, QaPorts.OutputStatus requestedStatus,
            UUID requestedMessageId) {
        if (!existingMessageId.equals(requestedMessageId)) {
            throw new IllegalStateException("CALL_OUTPUT_CONFLICT");
        }
        QaPorts.OutputStatus current = QaPorts.OutputStatus.valueOf(existingStatus);
        if (current == requestedStatus) {
            return;
        }
        if (current == QaPorts.OutputStatus.PARTIAL
                && requestedStatus == QaPorts.OutputStatus.COMPLETE) {
            Instant changedAt = binding.boundAt() == null ? clock.instant() : binding.boundAt();
            int updated = entities.createNativeQuery("""
                    UPDATE public.qa_llm_call
                    SET output_status = 'COMPLETE',
                        updated_at = GREATEST(updated_at, :changedAt)
                    WHERE call_id = :callId AND output_message_id = :outputMessageId
                      AND output_status = 'PARTIAL'
                    """).setParameter("changedAt", changedAt)
                    .setParameter("callId", binding.callId())
                    .setParameter("outputMessageId", requestedMessageId).executeUpdate();
            if (updated != 1) {
                throw new IllegalStateException("CALL_OUTPUT_CONFLICT");
            }
            return;
        }
        throw new IllegalStateException("CALL_OUTPUT_CONFLICT");
    }

    private void bindCallOutput(QaPorts.CallOutputBinding binding,
            QaPorts.OutputStatus requestedStatus, UUID requestedMessageId) {
        Instant outputBoundAt = binding.boundAt() == null ? clock.instant() : binding.boundAt();
        int updated = entities.createNativeQuery("""
                UPDATE public.qa_llm_call
                SET output_message_id = :outputMessageId,
                    output_status = :outputStatus,
                    output_bound_at = :outputBoundAt,
                    updated_at = GREATEST(updated_at, :changedAt)
                WHERE call_id = :callId AND output_message_id IS NULL
                """).setParameter("outputMessageId", requestedMessageId)
                .setParameter("outputStatus", requestedStatus.name())
                .setParameter("outputBoundAt", outputBoundAt)
                .setParameter("changedAt", outputBoundAt)
                .setParameter("callId", binding.callId())
                .executeUpdate();
        if (updated != 1) {
            throw new IllegalStateException("CALL_OUTPUT_CONFLICT");
        }
    }

    private static void validateOutputBinding(String stage, UUID answerVersionId,
            UUID outputMessageId, QaPorts.OutputStatus outputStatus) {
        if (outputStatus == QaPorts.OutputStatus.NONE) {
            if (outputMessageId != null) {
                throw new IllegalArgumentException("NONE output status requires no output message");
            }
            return;
        }
        if (outputMessageId == null) {
            throw new IllegalArgumentException("An output status requires an output message");
        }
        if ("GENERATE".equals(stage)) {
            if (!outputMessageId.equals(answerVersionId)) {
                throw new IllegalArgumentException(
                        "GENERATE output message must be the answer version ID");
            }
        } else if (outputMessageId.equals(answerVersionId)) {
            throw new IllegalArgumentException(
                    "Internal stage output requires an independent message ID");
        }
    }

    @Override
    @Transactional
    public void promoteGenerationOutputInTx(UUID answerVersionId) {
        Objects.requireNonNull(answerVersionId, "answerVersionId");
        int updated = entities.createNativeQuery("""
                UPDATE public.qa_llm_call c
                SET output_status = 'COMPLETE', updated_at = GREATEST(c.updated_at, clock_timestamp())
                WHERE c.output_message_id = :messageId AND c.call_status = 'SUCCEEDED'
                  AND c.stage = 'GENERATE' AND c.output_status = 'PARTIAL'
                  AND EXISTS (SELECT 1 FROM public.qa_llm_message m
                      WHERE m.message_id = c.output_message_id AND m.answer_version_id = :messageId
                        AND m.role = 'ASSISTANT' AND m.source = 'ASSISTANT_OUTPUT'
                        AND m.content ~ '[^[:space:]]'
                        AND m.message_status = 'COMPLETED' AND m.sealed_at IS NOT NULL)
                """).setParameter("messageId", answerVersionId).executeUpdate();
        if (updated == 1) {
            return;
        }
        Number existing = (Number) entities.createNativeQuery("""
                SELECT count(*) FROM public.qa_llm_call c
                JOIN public.qa_llm_message m ON m.message_id = c.output_message_id
                WHERE c.output_message_id = :messageId AND c.call_status = 'SUCCEEDED'
                  AND c.stage = 'GENERATE' AND c.output_status = 'COMPLETE'
                  AND m.answer_version_id = :messageId AND m.role = 'ASSISTANT'
                  AND m.source = 'ASSISTANT_OUTPUT' AND m.content ~ '[^[:space:]]'
                  AND m.message_status = 'COMPLETED' AND m.sealed_at IS NOT NULL
                """).setParameter("messageId", answerVersionId).getSingleResult();
        if (updated != 0 || existing.longValue() != 1) {
            throw new IllegalStateException("QA_OUTPUT_RECORD_FAILED");
        }
    }

    @Override
    @Transactional
    public void recordOutcomeInTx(UUID callId, QaPorts.CallStatus status, Instant endedAt,
            String failureCode) {
        Objects.requireNonNull(callId, "callId");
        Objects.requireNonNull(status, "status");
        if (status != QaPorts.CallStatus.SUCCEEDED && status != QaPorts.CallStatus.FAILED
                && status != QaPorts.CallStatus.UNKNOWN) {
            throw new IllegalArgumentException("Outcome requires a terminal call status");
        }
        Instant changedAt = endedAt == null ? clock.instant() : endedAt;
        String predecessors = status == QaPorts.CallStatus.SUCCEEDED
                ? "'PREPARED', 'SENT'" : "'PREPARED', 'OUTBOUND_AUTHORIZED', 'SENT'";
        int updated = entities.createNativeQuery("""
                UPDATE public.qa_llm_call
                SET call_status = :status, updated_at = GREATEST(updated_at, :changedAt)
                WHERE call_id = :callId AND call_status IN (""" + predecessors + ")")
                .setParameter("status", status.name())
                .setParameter("changedAt", changedAt)
                .setParameter("callId", callId)
                .executeUpdate();
        if (updated == 1) {
            return;
        }
        List<?> rows = entities.createNativeQuery("""
                SELECT call_status FROM public.qa_llm_call WHERE call_id = :callId
                """).setParameter("callId", callId).getResultList();
        if (rows.isEmpty()) {
            throw new IllegalStateException("CALL_NOT_FOUND");
        }
        String current = text(rows.getFirst());
        if (status.name().equals(current)) {
            return;
        }
        if (isTerminal(current)) {
            throw new IllegalStateException("CALL_OUTCOME_CONFLICT");
        }
        throw new IllegalStateException("CALL_STATUS_TRANSITION_INVALID");
    }

    @Override
    @Transactional(readOnly = true)
    public List<QaPorts.LlmCallInput> readInputs(UUID callId) {
        List<?> rows = entities.createNativeQuery("""
                SELECT call_id, ordinal, message_id FROM public.qa_llm_call_input
                WHERE call_id = :callId ORDER BY ordinal
                """).setParameter("callId", callId).getResultList();
        List<QaPorts.LlmCallInput> inputs = new ArrayList<>(rows.size());
        for (Object item : rows) {
            Object[] row = (Object[]) item;
            inputs.add(new QaPorts.LlmCallInput(uuid(row[0]), ((Number) row[1]).intValue(),
                    uuid(row[2])));
        }
        return List.copyOf(inputs);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<QaPorts.LlmCall> readCall(UUID callId) {
        List<?> rows = entities.createNativeQuery("""
                SELECT call_id, generation_id, stage, call_status, output_status,
                       output_message_id, output_bound_at, created_at, updated_at
                FROM public.qa_llm_call WHERE call_id = :callId
                """).setParameter("callId", callId).getResultList();
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Object[] row = (Object[]) rows.getFirst();
        Optional<LlmCallMetadataSource.CallMetadata> meta = metadata.read(callId);
        if (meta.isEmpty()) {
            return Optional.empty();
        }
        LlmCallMetadataSource.CallMetadata call = meta.get();
        QaPorts.CallStatus status = QaPorts.CallStatus.valueOf(text(row[3]));
        QaPorts.OutputStatus outputStatus = QaPorts.OutputStatus.valueOf(text(row[4]));
        UUID outputMessageId = uuid(row[5]);
        Instant createdAt = instant(row[7]);
        Instant startedAt = call.startedAt() == null ? createdAt : call.startedAt();
        return Optional.of(new QaPorts.LlmCall(callId, call.answerVersionId(), call.taskId(),
                call.itemId(), call.purpose(), text(row[2]), call.provider(), call.model(),
                call.pricingVersion(), status, outputMessageId, outputStatus, startedAt,
                call.sentAt(), call.endedAt(), call.failureCode()));
    }

    @Override
    @Transactional(readOnly = true)
    public List<QaPorts.LlmMessage> readMessages(UUID callId) {
        List<?> rows = entities.createNativeQuery("""
                SELECT i.ordinal, m.message_id, m.role, m.content, m.thinking, m.source,
                       m.source_version_id, m.answer_version_id
                FROM public.qa_llm_call_input i
                JOIN public.qa_llm_message m ON m.message_id = i.message_id
                WHERE i.call_id = :callId ORDER BY i.ordinal
                """).setParameter("callId", callId).getResultList();
        List<QaPorts.LlmMessage> messages = new ArrayList<>(rows.size());
        for (Object item : rows) {
            Object[] row = (Object[]) item;
            int ordinal = ((Number) row[0]).intValue();
            UUID messageId = uuid(row[1]);
            String role = text(row[2]);
            String content = text(row[3]) == null ? "" : text(row[3]);
            UUID answerVersionId = uuid(row[7]);
            MessageSource source = messageSource(text(row[5]), uuid(row[6]), answerVersionId);
            String thinking = answerVersionId != null ? null : text(row[4]);
            List<QaPorts.ObjectReference> refs = objects.readByCall(callId, ordinal);
            messages.add(new QaPorts.LlmMessage(messageId, role, source.source(),
                    source.versionId(), content, thinking, refs));
        }
        return List.copyOf(messages);
    }

    @Override
    @Transactional(readOnly = true)
    public List<QaPorts.ObjectReference> readReferences(UUID answerVersionId) {
        return objects.readByAnswerVersion(answerVersionId);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UUID> findRetryOfCallId(UUID generationId, String stage) {
        if (generationId == null || stage == null || stage.isBlank()) {
            return Optional.empty();
        }
        List<?> rows = entities.createNativeQuery("""
                SELECT call_id FROM public.qa_llm_call
                WHERE generation_id = :generationId AND stage = :stage
                ORDER BY created_at DESC, call_id DESC
                """)
                .setParameter("generationId", generationId)
                .setParameter("stage", normalizeStage(stage))
                .getResultList();
        for (Object item : rows) {
            UUID callId = uuid(item);
            Optional<LlmCallMetadataSource.CallMetadata> call = metadata.read(callId);
            if (call.isPresent() && call.get().sentAt() != null
                    && call.get().status() != QaPorts.CallStatus.SUCCEEDED) {
                return Optional.of(callId);
            }
        }
        return Optional.empty();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<QaPorts.LlmMessage> readMessage(UUID messageId) {
        List<?> rows = entities.createNativeQuery("""
                SELECT message_id, role, content, thinking, source, source_version_id,
                       answer_version_id
                FROM public.qa_llm_message WHERE message_id = :messageId
                """).setParameter("messageId", messageId).getResultList();
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Object[] row = (Object[]) rows.getFirst();
        String role = text(row[1]);
        UUID answerVersionId = uuid(row[6]);
        MessageSource source = messageSource(text(row[4]), uuid(row[5]), answerVersionId);
        List<QaPorts.ObjectReference> refs = objects.readByMessage(messageId);
        return Optional.of(new QaPorts.LlmMessage(messageId, role, source.source(),
                source.versionId(), text(row[2]) == null ? "" : text(row[2]),
                text(row[3]), refs));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<QaPorts.LlmMessage> readOutputMessage(UUID callId) {
        List<?> rows = entities.createNativeQuery("""
                SELECT c.stage, c.output_message_id, g.answer_version_id
                FROM public.qa_llm_call c
                JOIN public.qa_generation g ON g.id = c.generation_id
                WHERE c.call_id = :callId
                """).setParameter("callId", callId).getResultList();
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Object[] call = (Object[]) rows.getFirst();
        UUID outputMessageId = uuid(call[1]);
        if (outputMessageId == null) {
            return Optional.empty();
        }
        List<?> messageRows = entities.createNativeQuery("""
                SELECT message_id, role, content, thinking, source, source_version_id,
                       answer_version_id
                FROM public.qa_llm_message WHERE message_id = :messageId
                """).setParameter("messageId", outputMessageId).getResultList();
        if (messageRows.isEmpty()) {
            return Optional.empty();
        }
        Object[] row = (Object[]) messageRows.getFirst();
        String stage = text(call[0]);
        String role = text(row[1]);
        UUID answerVersionId = uuid(row[6]);
        MessageSource source = messageSource(text(row[4]), uuid(row[5]), answerVersionId);
        if (source.versionId() == null && !"PLAN".equals(stage) && !"TITLE".equals(stage)) {
            source = new MessageSource(source.source(), uuid(call[2]));
        }
        List<QaPorts.ObjectReference> refs = objects.readByMessage(outputMessageId);
        return Optional.of(new QaPorts.LlmMessage(outputMessageId, role, source.source(),
                source.versionId(), text(row[2]) == null ? "" : text(row[2]),
                text(row[3]), refs));
    }

    private UUID resolveGenerationId(UUID answerVersionId) {
        if (answerVersionId == null) {
            throw new IllegalArgumentException("A QA call trace requires an answer version");
        }
        List<?> rows = entities.createNativeQuery("""
                SELECT id FROM public.qa_generation WHERE answer_version_id = :answerVersionId
                ORDER BY accepted_at DESC, id DESC LIMIT 1
                """).setParameter("answerVersionId", answerVersionId).getResultList();
        if (rows.isEmpty()) {
            throw new IllegalStateException("GENERATION_NOT_FOUND");
        }
        return uuid(rows.getFirst());
    }

    private boolean callExists(UUID callId) {
        Number count = (Number) entities.createNativeQuery("""
                SELECT count(*) FROM public.qa_llm_call WHERE call_id = :callId
                """).setParameter("callId", callId).getSingleResult();
        return count != null && count.longValue() > 0;
    }

    private static MessageSource messageSource(String source, UUID sourceVersionId,
            UUID answerVersionId) {
        if (source == null || !SOURCES.contains(source)) {
            throw new IllegalStateException("INVALID_MESSAGE_SOURCE");
        }
        if (SOURCE_ASSISTANT.equals(source)) {
            UUID versionId = answerVersionId != null ? answerVersionId : sourceVersionId;
            return new MessageSource(source, versionId);
        }
        return new MessageSource(source, sourceVersionId);
    }

    private static boolean isTerminal(String status) {
        return "SUCCEEDED".equals(status) || "FAILED".equals(status)
                || "UNKNOWN".equals(status);
    }

    private static Instant latest(Instant base, Instant... candidates) {
        Instant result = base;
        for (Instant candidate : candidates) {
            if (candidate != null && candidate.isAfter(result)) {
                result = candidate;
            }
        }
        return result;
    }

    private static String normalizeRole(String role) {
        if (role == null) {
            throw new IllegalArgumentException("A message requires a role");
        }
        String normalized = role.trim().toUpperCase(Locale.ROOT);
        if (!"SYSTEM".equals(normalized) && !"USER".equals(normalized)
                && !"ASSISTANT".equals(normalized)) {
            throw new IllegalArgumentException("Unsupported message role");
        }
        return normalized;
    }

    private static String normalizeStage(String stage) {
        if (stage == null || stage.isBlank()) {
            throw new IllegalArgumentException("A call trace requires a stage");
        }
        String normalized = stage.trim().toUpperCase(Locale.ROOT);
        if (!"PLAN".equals(normalized) && !"QUERY_EMBEDDING".equals(normalized)
                && !"RERANK".equals(normalized) && !"GENERATE".equals(normalized) && !"TITLE".equals(normalized)) {
            throw new IllegalArgumentException("Unsupported QA call stage");
        }
        return normalized;
    }

    private static String normalizeThinking(String thinking) {
        return thinking == null || thinking.isEmpty() ? null : thinking;
    }

    private static UUID uuid(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof UUID id) {
            return id;
        }
        return UUID.fromString(value.toString());
    }

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }

    private static Instant instant(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof OffsetDateTime offset) {
            return offset.toInstant();
        }
        throw new IllegalStateException("Unexpected timestamp value");
    }

    private record PersistedSource(String source, UUID sourceVersionId, UUID answerVersionId) { }

    private record MessageSource(String source, UUID versionId) { }
}
