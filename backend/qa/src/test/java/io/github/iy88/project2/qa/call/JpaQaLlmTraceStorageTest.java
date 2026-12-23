package io.github.iy88.project2.qa.call;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.qa.QaPorts;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Storage regression for QA baseline source/source_version_id columns and call status/output binding sync.
 * Uses an in-memory EntityManager fake; PostgreSQL trigger execution is delegated to the
 * integrator's PostgreSQL integration run.
 */
class JpaQaLlmTraceStorageTest {
    private static final Instant NOW = Instant.parse("2026-12-19T01:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void planOutputWritesSourceColumnsAndReplaysSafely() {
        FakeTraceDb db = new FakeTraceDb();
        JpaQaLlmTrace trace = trace(db);
        UUID messageId = UUID.randomUUID();

        trace.recordAuxiliaryOutputMessageInTx("PLAN", messageId, "plan-body", "plan-thinking",
                QaPorts.OutputStatus.PARTIAL, NOW.minusSeconds(2));
        MessageRow row = db.messages.get(messageId);
        assertThat(row.source).isEqualTo("PLAN_OUTPUT");
        assertThat(row.sourceVersionId).isNull();
        assertThat(row.answerVersionId).isNull();
        assertThat(row.role).isEqualTo("ASSISTANT");
        assertThat(row.status).isEqualTo("FAILED");
        assertThat(row.content).isEqualTo("plan-body");
        assertThat(row.thinking).isEqualTo("plan-thinking");
        assertThat(row.sealedAt).isEqualTo(NOW.minusSeconds(2));
        assertThat(trace.readMessage(messageId)).get().satisfies(message -> {
            assertThat(message.source()).isEqualTo("PLAN_OUTPUT");
            assertThat(message.sourceVersionId()).isNull();
            assertThat(message.content()).isEqualTo("plan-body");
            assertThat(message.thinking()).isEqualTo("plan-thinking");
        });

        trace.recordAuxiliaryOutputMessageInTx("PLAN", messageId, "plan-body", "plan-thinking",
                QaPorts.OutputStatus.PARTIAL, NOW.minusSeconds(2));
        assertThat(db.messages).hasSize(1);
        assertThat(db.statements).noneMatch(statement -> statement.sql.contains("source_refs"));
        assertThatThrownBy(() -> trace.recordAuxiliaryOutputMessageInTx("PLAN", messageId, "changed", null,
                QaPorts.OutputStatus.PARTIAL, NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MESSAGE_IMMUTABLE_CONFLICT");
    }

    @Test
    void recordsOrderedInputsWithSourceColumnsAndReusesHistoricalAssistantOutput() {
        FakeTraceDb db = new FakeTraceDb();
        JpaQaLlmTrace trace = trace(db);
        UUID generationId = UUID.randomUUID();
        UUID answerVersionId = UUID.randomUUID();
        UUID callId = UUID.randomUUID();
        UUID questionVersionId = UUID.randomUUID();
        UUID systemMessageId = UUID.randomUUID();
        UUID contextMessageId = UUID.randomUUID();
        UUID secondAnswerVersionId = UUID.randomUUID();
        db.seedGeneration(generationId, answerVersionId);
        db.seedCall(callId, generationId, "GENERATE", "PREPARED", "NONE", null, null, NOW);
        db.messages.put(answerVersionId, MessageRow.assistantOutput(answerVersionId,
                "previous answer", "previous thinking"));

        List<QaPorts.LlmMessage> messages = List.of(
                new QaPorts.LlmMessage(systemMessageId, "SYSTEM", "SYSTEM_TEMPLATE", null, "system prompt", null, List.of()),
                new QaPorts.LlmMessage(contextMessageId, "SYSTEM", "APPLICATION_CONTEXT", null, "application context", null, List.of()),
                new QaPorts.LlmMessage(questionVersionId, "USER", "QUESTION_VERSION", questionVersionId, "question text", null, List.of()),
                new QaPorts.LlmMessage(answerVersionId, "ASSISTANT", "ANSWER_VERSION", answerVersionId, "previous answer", null, List.of()));
        trace.recordInputsInTx(callId, messages);

        assertThat(db.messages).hasSize(4);
        MessageRow system = db.messages.get(systemMessageId);
        assertThat(system.source).isEqualTo("SYSTEM_TEMPLATE");
        assertThat(system.sourceVersionId).isNull();
        assertThat(system.answerVersionId).isNull();
        MessageRow question = db.messages.get(questionVersionId);
        assertThat(question.source).isEqualTo("QUESTION_VERSION");
        assertThat(question.sourceVersionId).isEqualTo(questionVersionId);
        assertThat(question.answerVersionId).isNull();
        MessageRow context = db.messages.get(contextMessageId);
        assertThat(context.source).isEqualTo("APPLICATION_CONTEXT");
        MessageRow history = db.messages.get(answerVersionId);
        assertThat(history.source).isEqualTo("ASSISTANT_OUTPUT");
        assertThat(history.answerVersionId).isEqualTo(answerVersionId);
        assertThat(history.sourceVersionId).isNull();
        assertThat(history.thinking).isEqualTo("previous thinking");
        assertThat(db.inputs(callId)).containsExactly(
                new InputRow(callId, 0, systemMessageId),
                new InputRow(callId, 1, contextMessageId),
                new InputRow(callId, 2, questionVersionId),
                new InputRow(callId, 3, answerVersionId));

        List<QaPorts.LlmMessage> read = trace.readMessages(callId);
        assertThat(read).extracting(QaPorts.LlmMessage::messageId).containsExactly(
                systemMessageId, contextMessageId, questionVersionId, answerVersionId);
        assertThat(read.get(2).source()).isEqualTo("QUESTION_VERSION");
        assertThat(read.get(2).sourceVersionId()).isEqualTo(questionVersionId);
        assertThat(read.get(3).source()).isEqualTo("ASSISTANT_OUTPUT");
        assertThat(read.get(3).sourceVersionId()).isEqualTo(answerVersionId);
        assertThat(read.get(3).thinking()).isNull();
        assertThat(trace.readInputs(callId)).extracting(QaPorts.LlmCallInput::ordinal)
                .containsExactly(0, 1, 2, 3);

        UUID secondCallId = UUID.randomUUID();
        db.seedCall(secondCallId, generationId, "GENERATE", "PREPARED", "NONE", null, null, NOW);
        trace.recordInputsInTx(secondCallId, List.of(
                new QaPorts.LlmMessage(secondAnswerVersionId, "ASSISTANT", "ANSWER_VERSION", secondAnswerVersionId, "earlier answer", null, List.of())));
        MessageRow insertedHistory = db.messages.get(secondAnswerVersionId);
        assertThat(insertedHistory.source).isEqualTo("ASSISTANT_OUTPUT");
        assertThat(insertedHistory.answerVersionId).isEqualTo(secondAnswerVersionId);
        assertThat(insertedHistory.sourceVersionId).isNull();

        assertThatThrownBy(() -> trace.recordInputsInTx(secondCallId, List.of(
                new QaPorts.LlmMessage(UUID.randomUUID(), "USER", "UNKNOWN_SOURCE", null, "bad", null, List.of()))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void objectReferencesPersistDomainOrdinalChannelAndMaterialColumns() {
        FakeTraceDb db = new FakeTraceDb();
        JpaQaLlmTrace trace = trace(db);
        UUID generationId = UUID.randomUUID();
        UUID answerVersionId = UUID.randomUUID();
        UUID callId = UUID.randomUUID();
        UUID messageId = UUID.randomUUID();
        UUID attachmentObjectId = UUID.randomUUID();
        UUID attachmentId = UUID.randomUUID();
        UUID materialObjectId = UUID.randomUUID();
        UUID materialId = UUID.randomUUID();
        UUID materialVersionId = UUID.randomUUID();
        UUID materialFileId = UUID.randomUUID();
        db.seedGeneration(generationId, answerVersionId);
        db.seedCall(callId, generationId, "GENERATE", "PREPARED", "NONE", null, null, NOW);
        String content = "附件与图片";
        List<QaPorts.ObjectReference> refs = List.of(
                new QaPorts.ObjectReference(attachmentObjectId, QaPorts.ObjectDomain.TEMP_ATTACHMENT_ORIGINAL, attachmentId, null, null, null, messageId, 0, 0, "CONTENT"),
                new QaPorts.ObjectReference(materialObjectId, QaPorts.ObjectDomain.MATERIAL_DERIVED_IMAGE, null, materialId, materialVersionId, materialFileId, messageId, 0, 2, "CONTENT"));
        QaPorts.LlmMessage message = new QaPorts.LlmMessage(messageId, "USER", "QUESTION_VERSION", UUID.randomUUID(), content, null, refs);
        trace.recordInputsInTx(callId, List.of(message));

        assertThat(db.objects).hasSize(2);
        ObjectRow attachment = db.objects.get(0);
        assertThat(attachment.callId).isEqualTo(callId);
        assertThat(attachment.inputOrdinal).isZero();
        assertThat(attachment.objectOrdinal).isZero();
        assertThat(attachment.messageId).isEqualTo(messageId);
        assertThat(attachment.contentOffset).isZero();
        assertThat(attachment.channel).isEqualTo("CONTENT");
        assertThat(attachment.domain).isEqualTo("QA_ATTACHMENT_ORIGINAL");
        assertThat(attachment.objectId).isEqualTo(attachmentObjectId);
        assertThat(attachment.attachmentObjectId).isEqualTo(attachmentObjectId);
        assertThat(attachment.attachmentId).isEqualTo(attachmentId);
        assertThat(attachment.materialId).isNull();
        assertThat(attachment.materialObjectId).isNull();
        assertThat(attachment.materialVersionId).isNull();
        assertThat(attachment.materialFileId).isNull();

        ObjectRow material = db.objects.get(1);
        assertThat(material.inputOrdinal).isZero();
        assertThat(material.objectOrdinal).isOne();
        assertThat(material.contentOffset).isEqualTo(2);
        assertThat(material.domain).isEqualTo("MATERIAL_IMAGE");
        assertThat(material.objectId).isEqualTo(materialObjectId);
        assertThat(material.materialObjectId).isEqualTo(materialObjectId);
        assertThat(material.materialId).isEqualTo(materialId);
        assertThat(material.materialVersionId).isEqualTo(materialVersionId);
        assertThat(material.materialFileId).isEqualTo(materialFileId);
        assertThat(material.attachmentObjectId).isNull();
        assertThat(material.attachmentId).isNull();

        trace.recordInputsInTx(callId, List.of(message));
        assertThat(db.objects).hasSize(2);
        List<QaPorts.ObjectReference> read = trace.readReferences(answerVersionId);
        assertThat(read).hasSize(2);
        assertThat(read.get(0).domain()).isEqualTo(QaPorts.ObjectDomain.TEMP_ATTACHMENT_ORIGINAL);
        assertThat(read.get(0).attachmentId()).isEqualTo(attachmentId);
        assertThat(read.get(1).domain()).isEqualTo(QaPorts.ObjectDomain.MATERIAL_DERIVED_IMAGE);
        assertThat(read.get(1).materialId()).isEqualTo(materialId);
        assertThat(read.get(1).objectId()).isEqualTo(materialObjectId);
        assertThat(read.get(1).contentPosition()).isEqualTo(2);
        assertThat(read.get(1).channel()).isEqualTo("CONTENT");

        UUID questionId = UUID.randomUUID();
        QaPorts.LlmMessage changed = new QaPorts.LlmMessage(messageId, "USER", "QUESTION_VERSION", questionId, content, null, List.of(
                        new QaPorts.ObjectReference(attachmentObjectId, QaPorts.ObjectDomain.TEMP_ATTACHMENT_ORIGINAL, attachmentId, null, null, null, messageId, 0, 1, "CONTENT")));
        assertThatThrownBy(() -> trace.recordInputsInTx(callId, List.of(changed)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MESSAGE_IMMUTABLE_CONFLICT");
    }

    @Test
    void objectOffsetsUseUnicodeCodePointsForEmojiContent() {
        FakeTraceDb db = new FakeTraceDb();
        JpaQaLlmTrace trace = trace(db);
        UUID generationId = UUID.randomUUID();
        UUID answerVersionId = UUID.randomUUID();
        UUID callId = UUID.randomUUID();
        UUID messageId = UUID.randomUUID();
        UUID objectId = UUID.randomUUID();
        UUID attachmentId = UUID.randomUUID();
        UUID questionId = UUID.randomUUID();
        db.seedGeneration(generationId, answerVersionId);
        db.seedCall(callId, generationId, "GENERATE", "PREPARED", "NONE", null, null, NOW);
        String content = "图片😀";
        int position = content.codePointCount(0, content.length());
        assertThat(content.length()).isGreaterThan(position);
        QaPorts.ObjectReference reference = new QaPorts.ObjectReference(objectId, QaPorts.ObjectDomain.TEMP_ATTACHMENT_IMAGE, attachmentId, null, null, null, messageId, 0, position, "CONTENT");
        trace.recordInputsInTx(callId, List.of(new QaPorts.LlmMessage(messageId, "USER", "QUESTION_VERSION", questionId, content, null, List.of(reference))));

        assertThat(db.objects).hasSize(1);
        assertThat(db.objects.getFirst().contentOffset).isEqualTo(position);
        assertThat(trace.readReferences(answerVersionId).getFirst().contentPosition())
                .isEqualTo(position);

        UUID invalidCallId = UUID.randomUUID();
        UUID invalidMessageId = UUID.randomUUID();
        db.seedCall(invalidCallId, generationId, "GENERATE", "PREPARED", "NONE", null, null, NOW);
        QaPorts.ObjectReference outside = new QaPorts.ObjectReference(UUID.randomUUID(), QaPorts.ObjectDomain.TEMP_ATTACHMENT_IMAGE, attachmentId, null, null, null, invalidMessageId, 0, content.length(), "CONTENT");
        assertThatThrownBy(() -> trace.recordInputsInTx(invalidCallId, List.of(
                new QaPorts.LlmMessage(invalidMessageId, "USER", "QUESTION_VERSION", questionId, content, null, List.of(outside)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("outside the message content");
        assertThat(db.objects).hasSize(1);
    }

    @Test
    void sentAndOutcomeSyncCallStatusAndReplaySafely() {
        FakeTraceDb db = new FakeTraceDb();
        JpaQaLlmTrace trace = trace(db);
        UUID generationId = UUID.randomUUID();
        UUID answerVersionId = UUID.randomUUID();
        UUID callId = UUID.randomUUID();
        UUID secondCallId = UUID.randomUUID();
        db.seedGeneration(generationId, answerVersionId);
        db.seedCall(callId, generationId, "GENERATE", "PREPARED", "NONE", null, null, NOW);
        db.seedCall(secondCallId, generationId, "GENERATE", "OUTBOUND_AUTHORIZED", "NONE",
                null, null, NOW);

        trace.recordSentInTx(callId, NOW.plusSeconds(3));
        CallRow sent = db.calls.get(callId);
        assertThat(sent.callStatus).isEqualTo("SENT");
        assertThat(sent.updatedAt).isEqualTo(NOW.plusSeconds(3));
        trace.recordSentInTx(callId, NOW.plusSeconds(5));
        assertThat(db.calls.get(callId).updatedAt).isEqualTo(NOW.plusSeconds(3));

        trace.recordOutcomeInTx(callId, QaPorts.CallStatus.UNKNOWN, NOW.plusSeconds(7), "X");
        assertThat(db.calls.get(callId).callStatus).isEqualTo("UNKNOWN");
        assertThat(db.calls.get(callId).updatedAt).isEqualTo(NOW.plusSeconds(7));
        trace.recordOutcomeInTx(callId, QaPorts.CallStatus.UNKNOWN, NOW.plusSeconds(8), "X");
        assertThat(db.calls.get(callId).updatedAt).isEqualTo(NOW.plusSeconds(7));
        assertThatThrownBy(() -> trace.recordOutcomeInTx(callId, QaPorts.CallStatus.FAILED,
                NOW.plusSeconds(9), "Y"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CALL_OUTCOME_CONFLICT");
        trace.recordSentInTx(callId, NOW.plusSeconds(10));
        assertThat(db.calls.get(callId).callStatus).isEqualTo("UNKNOWN");

        assertThatThrownBy(() -> trace.recordOutcomeInTx(secondCallId,
                QaPorts.CallStatus.SUCCEEDED, NOW.plusSeconds(4), null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CALL_STATUS_TRANSITION_INVALID");
        trace.recordOutcomeInTx(secondCallId, QaPorts.CallStatus.FAILED, NOW.plusSeconds(4),
                "FAILED");
        assertThat(db.calls.get(secondCallId).callStatus).isEqualTo("FAILED");

        assertThatThrownBy(() -> trace.recordSentInTx(UUID.randomUUID(), NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CALL_NOT_FOUND");
        assertThatThrownBy(() -> trace.recordOutcomeInTx(UUID.randomUUID(),
                QaPorts.CallStatus.FAILED, NOW, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CALL_NOT_FOUND");
        assertThatThrownBy(() -> trace.recordOutcomeInTx(secondCallId,
                QaPorts.CallStatus.SENT, NOW, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void outputBindingTracksPartialCompleteAndRejectsUnsentOrConflictingCalls() {
        FakeTraceDb db = new FakeTraceDb();
        JpaQaLlmTrace trace = trace(db);
        UUID generationId = UUID.randomUUID();
        UUID answerVersionId = UUID.randomUUID();
        UUID callId = UUID.randomUUID();
        UUID unsentCallId = UUID.randomUUID();
        UUID planCallId = UUID.randomUUID();
        UUID planMessageId = UUID.randomUUID();
        db.seedGeneration(generationId, answerVersionId);
        db.seedCall(callId, generationId, "GENERATE", "SENT", "NONE", null, null, NOW);
        db.seedCall(unsentCallId, generationId, "GENERATE", "PREPARED", "NONE", null, null, NOW);
        db.seedCall(planCallId, generationId, "PLAN", "SENT", "NONE", null, null, NOW);
        db.messages.put(answerVersionId, MessageRow.assistantOutput(answerVersionId, "", null));
        db.messages.get(answerVersionId).status = "STREAMING";
        db.messages.get(answerVersionId).sealedAt = null;
        db.messages.put(planMessageId, MessageRow.planOutput(planMessageId, "plan", null));

        trace.recordOutputInTx(new QaPorts.CallOutputBinding(callId, answerVersionId, QaPorts.OutputStatus.PARTIAL, NOW.plusSeconds(1)));
        CallRow bound = db.calls.get(callId);
        assertThat(bound.outputMessageId).isEqualTo(answerVersionId);
        assertThat(bound.outputStatus).isEqualTo("PARTIAL");
        assertThat(bound.outputBoundAt).isEqualTo(NOW.plusSeconds(1));
        assertThat(bound.updatedAt).isEqualTo(NOW.plusSeconds(1));
        trace.recordOutputInTx(new QaPorts.CallOutputBinding(callId, answerVersionId, QaPorts.OutputStatus.PARTIAL, NOW.plusSeconds(2)));
        assertThat(db.calls.get(callId).updatedAt).isEqualTo(NOW.plusSeconds(1));

        db.sealMessage(answerVersionId, "COMPLETED", "answer", NOW.plusSeconds(3));
        trace.recordOutputInTx(new QaPorts.CallOutputBinding(callId, answerVersionId, QaPorts.OutputStatus.COMPLETE, NOW.plusSeconds(4)));
        assertThat(db.calls.get(callId).outputStatus).isEqualTo("COMPLETE");
        assertThat(db.calls.get(callId).outputBoundAt).isEqualTo(NOW.plusSeconds(1));
        assertThat(db.calls.get(callId).updatedAt).isEqualTo(NOW.plusSeconds(4));
        assertThatThrownBy(() -> trace.recordOutputInTx(new QaPorts.CallOutputBinding(callId, answerVersionId, QaPorts.OutputStatus.PARTIAL, NOW.plusSeconds(5))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CALL_OUTPUT_CONFLICT");
        assertThatThrownBy(() -> trace.recordOutputInTx(new QaPorts.CallOutputBinding(callId, null, QaPorts.OutputStatus.NONE, NOW.plusSeconds(5))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CALL_OUTPUT_CONFLICT");

        assertThatThrownBy(() -> trace.recordOutputInTx(new QaPorts.CallOutputBinding(unsentCallId, answerVersionId, QaPorts.OutputStatus.PARTIAL, NOW)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CALL_NOT_SENT");
        assertThatThrownBy(() -> trace.recordOutputInTx(new QaPorts.CallOutputBinding(planCallId, answerVersionId, QaPorts.OutputStatus.PARTIAL, NOW)))
                .isInstanceOf(IllegalArgumentException.class);
        trace.recordOutputInTx(new QaPorts.CallOutputBinding(planCallId, planMessageId, QaPorts.OutputStatus.PARTIAL, NOW.plusSeconds(1)));
        assertThat(db.calls.get(planCallId).outputMessageId).isEqualTo(planMessageId);
        assertThatThrownBy(() -> trace.recordOutputInTx(new QaPorts.CallOutputBinding(UUID.randomUUID(), answerVersionId, QaPorts.OutputStatus.PARTIAL, NOW)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CALL_NOT_FOUND");
        assertThat(trace.readOutputMessage(callId)).get().satisfies(message -> {
            assertThat(message.messageId()).isEqualTo(answerVersionId);
            assertThat(message.source()).isEqualTo("ASSISTANT_OUTPUT");
            assertThat(message.sourceVersionId()).isEqualTo(answerVersionId);
            assertThat(message.content()).isEqualTo("answer");
        });
    }

    @Test
    void recordCallPersistsStatusAndOutputColumnsAndReadsCallFromTheCallRow() {
        FakeTraceDb db = new FakeTraceDb();
        JpaQaLlmTrace trace = trace(db);
        UUID generationId = UUID.randomUUID();
        UUID answerVersionId = UUID.randomUUID();
        UUID callId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID itemId = UUID.randomUUID();
        db.seedGeneration(generationId, answerVersionId);
        db.messages.put(answerVersionId, MessageRow.assistantOutput(answerVersionId, "", null));
        db.seedCall(callId, generationId, "GENERATE", "PREPARED", "NONE", null, null, NOW);
        db.metadata.put(callId, new LlmCallMetadataSource.CallMetadata(answerVersionId, taskId, itemId, "QA_GENERATION", "provider", "model", "pricing-v1", QaPorts.CallStatus.PREPARED, NOW, NOW.plusSeconds(1), null, null));

        QaPorts.LlmCall replay = new QaPorts.LlmCall(callId, answerVersionId, taskId, itemId, "QA_GENERATION", "GENERATE", "provider", "model", "pricing-v1", QaPorts.CallStatus.PREPARED, null, QaPorts.OutputStatus.NONE, NOW, null, null, null);
        trace.recordCallInTx(replay);
        assertThat(db.calls).hasSize(1);
        assertThat(db.calls.get(callId).callStatus).isEqualTo("PREPARED");
        assertThatThrownBy(() -> trace.recordCallInTx(new QaPorts.LlmCall(callId, answerVersionId, taskId, itemId, "QA_GENERATION", "PLAN", "provider", "model", "pricing-v1", QaPorts.CallStatus.PREPARED, null, QaPorts.OutputStatus.NONE, NOW, null, null, null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CALL_TRACE_CONFLICT");

        UUID newCallId = UUID.randomUUID();
        db.metadata.put(newCallId, new LlmCallMetadataSource.CallMetadata(answerVersionId, taskId, itemId, "QA_GENERATION", "provider", "model", "pricing-v1", QaPorts.CallStatus.PREPARED, NOW, NOW.plusSeconds(1), null, null));
        QaPorts.LlmCall recorded = new QaPorts.LlmCall(newCallId, answerVersionId, taskId, itemId, "QA_GENERATION", "GENERATE", "provider", "model", "pricing-v1", QaPorts.CallStatus.SENT, answerVersionId, QaPorts.OutputStatus.PARTIAL, NOW, NOW.plusSeconds(1), null, null);
        trace.recordCallInTx(recorded);
        CallRow row = db.calls.get(newCallId);
        assertThat(row.callStatus).isEqualTo("SENT");
        assertThat(row.outputStatus).isEqualTo("PARTIAL");
        assertThat(row.outputMessageId).isEqualTo(answerVersionId);
        assertThat(row.outputBoundAt).isEqualTo(NOW.plusSeconds(1));
        assertThat(row.createdAt).isEqualTo(NOW);
        assertThat(row.updatedAt).isEqualTo(NOW.plusSeconds(1));
        trace.recordCallInTx(recorded);
        assertThat(db.calls).hasSize(2);

        assertThat(trace.readCall(newCallId)).get().satisfies(read ->
                assertThat(read.status()).isEqualTo(QaPorts.CallStatus.SENT));
        assertThat(trace.readCall(newCallId)).get().satisfies(read ->
                assertThat(read.outputStatus()).isEqualTo(QaPorts.OutputStatus.PARTIAL));

        UUID unsentOutputCallId = UUID.randomUUID();
        db.metadata.put(unsentOutputCallId, new LlmCallMetadataSource.CallMetadata(answerVersionId, taskId, itemId, "QA_GENERATION", "provider", "model", "pricing-v1", QaPorts.CallStatus.PREPARED, NOW, null, null, null));
        assertThatThrownBy(() -> trace.recordCallInTx(new QaPorts.LlmCall(unsentOutputCallId, answerVersionId, taskId, itemId, "QA_GENERATION", "GENERATE", "provider", "model", "pricing-v1", QaPorts.CallStatus.PREPARED, answerVersionId, QaPorts.OutputStatus.PARTIAL, NOW, null, null, null)))
                .isInstanceOf(IllegalArgumentException.class);

        UUID existingNoOutputCallId = UUID.randomUUID();
        db.seedCall(existingNoOutputCallId, generationId, "GENERATE", "PREPARED", "NONE",
                null, null, NOW);
        db.metadata.put(existingNoOutputCallId, new LlmCallMetadataSource.CallMetadata(answerVersionId, taskId, itemId, "QA_GENERATION", "provider", "model", "pricing-v1", QaPorts.CallStatus.PREPARED, NOW, null, null, null));
        assertThatThrownBy(() -> trace.recordCallInTx(new QaPorts.LlmCall(existingNoOutputCallId, answerVersionId, taskId, itemId, "QA_GENERATION", "GENERATE", "provider", "model", "pricing-v1", QaPorts.CallStatus.SENT, answerVersionId, QaPorts.OutputStatus.PARTIAL, NOW, NOW, null, null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CALL_OUTPUT_REQUIRES_RECORD_OUTPUT");
    }

    private static JpaQaLlmTrace trace(FakeTraceDb db) {
        LlmCallMetadataSource metadata = callId -> Optional.ofNullable(db.metadata.get(callId));
        return new JpaQaLlmTrace(db.em, metadata, CLOCK);
    }

    private static final class FakeTraceDb {
        final EntityManager em = mock(EntityManager.class);
        final List<MessageRow> messageList = new ArrayList<>();
        final Map<UUID, MessageRow> messages = new LinkedHashMap<>();
        final Map<UUID, CallRow> calls = new LinkedHashMap<>();
        final Map<UUID, UUID> generationAnswers = new LinkedHashMap<>();
        final List<InputRow> inputs = new ArrayList<>();
        final List<ObjectRow> objects = new ArrayList<>();
        final Map<UUID, LlmCallMetadataSource.CallMetadata> metadata = new LinkedHashMap<>();
        final List<SqlStatement> statements = new ArrayList<>();

        FakeTraceDb() {
            when(em.createNativeQuery(anyString())).thenAnswer(invocation -> {
                String sql = invocation.getArgument(0);
                Map<String, Object> params = new LinkedHashMap<>();
                Query query = mock(Query.class);
                when(query.setParameter(anyString(), any())).thenAnswer(parameter -> {
                    params.put(parameter.getArgument(0), parameter.getArgument(1));
                    return query;
                });
                when(query.getResultList()).thenAnswer(ignored -> {
                    record("list", sql, params);
                    return list(sql, params);
                });
                when(query.getSingleResult()).thenAnswer(ignored -> {
                    record("single", sql, params);
                    return single(sql, params);
                });
                when(query.executeUpdate()).thenAnswer(ignored -> {
                    record("update", sql, params);
                    return update(sql, params);
                });
                return query;
            });
        }

        void seedGeneration(UUID generationId, UUID answerVersionId) {
            generationAnswers.put(generationId, answerVersionId);
        }

        void seedCall(UUID callId, UUID generationId, String stage, String callStatus,
                String outputStatus, UUID outputMessageId, Instant outputBoundAt,
                Instant createdAt) {
            CallRow row = new CallRow();
            row.callId = callId;
            row.generationId = generationId;
            row.stage = stage;
            row.callStatus = callStatus;
            row.outputStatus = outputStatus;
            row.outputMessageId = outputMessageId;
            row.outputBoundAt = outputBoundAt;
            row.createdAt = createdAt;
            row.updatedAt = createdAt;
            calls.put(callId, row);
        }

        void sealMessage(UUID messageId, String status, String content, Instant at) {
            MessageRow row = messages.get(messageId);
            row.status = status;
            row.content = content;
            row.updatedAt = at;
            row.sealedAt = at;
        }

        List<InputRow> inputs(UUID callId) {
            return inputs.stream().filter(row -> row.callId.equals(callId))
                    .sorted(Comparator.comparingInt(row -> row.ordinal)).toList();
        }

        private void record(String operation, String sql, Map<String, Object> params) {
            statements.add(new SqlStatement(operation, sql, Collections.unmodifiableMap(new LinkedHashMap<>(params))));
        }

    private List<?> list(String sql, Map<String, Object> params) {
            String normalized = sql.replaceAll("\\s+", " ");
        List<?> result = objectOrGenerationLookup(normalized, params);
        if (result == null) {
            result = callLookup(normalized, params);
        }
        if (result == null) {
            result = inputLookup(normalized, params);
        }
        if (result == null) {
            result = messageLookup(normalized, params);
        }
        if (result == null) {
            throw new AssertionError("Unexpected query: " + normalized);
        }
        return result;
    }

    private List<?> objectOrGenerationLookup(String sql, Map<String, Object> params) {
        if (sql.contains("JOIN public.qa_llm_call_input_object o")) {
            return objectList(sql, params);
        }
        if (sql.contains("FROM public.qa_generation WHERE answer_version_id")) {
            UUID answerId = (UUID) params.get("answerVersionId");
            return generationAnswers.entrySet().stream()
                    .filter(entry -> entry.getValue().equals(answerId))
                    .map(Map.Entry::getKey).toList();
        }
        if (sql.contains("FROM public.qa_llm_call c JOIN public.qa_generation g")) {
            UUID callId = (UUID) params.get("callId");
            CallRow call = calls.get(callId);
            if (call == null || !generationAnswers.containsKey(call.generationId)) {
                return List.of();
            }
            if (sql.contains("c.call_status")) {
                return List.<Object[]>of(new Object[] { call.generationId, call.stage,
                        call.callStatus, call.outputStatus, call.outputMessageId,
                        call.outputBoundAt, call.updatedAt,
                        generationAnswers.get(call.generationId) });
            }
            return List.<Object[]>of(new Object[] { call.stage, call.outputMessageId,
                    generationAnswers.get(call.generationId) });
        }
        return null;
    }

    private List<?> callLookup(String sql, Map<String, Object> params) {
        if (sql.contains("SELECT call_id FROM public.qa_llm_call WHERE generation_id")) {
            UUID generationId = (UUID) params.get("generationId");
            String stage = (String) params.get("stage");
            List<CallRow> matching = calls.values().stream()
                    .filter(call -> call.generationId.equals(generationId)
                            && call.stage.equals(stage))
                    .sorted(Comparator.comparing((CallRow call) -> call.createdAt).reversed()
                            .thenComparing(call -> call.callId, Comparator.reverseOrder()))
                    .toList();
            return matching.stream().map(call -> call.callId).toList();
        }
        if (sql.contains("FROM public.qa_llm_call WHERE call_id = :callId")) {
            UUID callId = (UUID) params.get("callId");
            CallRow call = calls.get(callId);
            if (call == null) {
                return List.of();
            }
            if (sql.contains("SELECT generation_id, stage, call_status")) {
                return List.<Object[]>of(new Object[] { call.generationId, call.stage,
                        call.callStatus, call.outputStatus, call.outputMessageId,
                        call.outputBoundAt, call.createdAt, call.updatedAt });
            }
            if (sql.contains("SELECT call_id, generation_id, stage, call_status")) {
                return List.<Object[]>of(new Object[] { call.callId, call.generationId,
                        call.stage, call.callStatus, call.outputStatus, call.outputMessageId,
                        call.outputBoundAt, call.createdAt, call.updatedAt });
            }
            if (sql.contains("SELECT call_status FROM")) {
                return List.of(call.callStatus);
            }
        }
        return null;
    }

    private List<?> inputLookup(String sql, Map<String, Object> params) {
        if (sql.contains("FROM public.qa_llm_call_input i JOIN public.qa_llm_message m")) {
            UUID callId = (UUID) params.get("callId");
            List<Object[]> rows = new ArrayList<>();
            for (InputRow input : inputs(callId)) {
                MessageRow message = messages.get(input.messageId);
                rows.add(new Object[] { input.ordinal, message.id, message.role,
                        message.content, message.thinking, message.source,
                        message.sourceVersionId, message.answerVersionId });
            }
            return rows;
        }
        if (sql.contains("SELECT call_id, ordinal, message_id FROM public.qa_llm_call_input")) {
            UUID callId = (UUID) params.get("callId");
            return inputs(callId).stream()
                    .map(row -> new Object[] { row.callId, row.ordinal, row.messageId })
                    .toList();
        }
        if (sql.contains("SELECT message_id FROM public.qa_llm_call_input WHERE call_id")) {
            UUID callId = (UUID) params.get("callId");
            int ordinal = ((Number) params.get("ordinal")).intValue();
            return inputs(callId).stream().filter(row -> row.ordinal == ordinal)
                    .map(row -> row.messageId).toList();
        }
        if (sql.contains("FROM public.qa_llm_call_input_object")) {
            return objectList(sql, params);
        }
        return null;
    }

    private List<?> messageLookup(String sql, Map<String, Object> params) {
        if (sql.contains("FROM public.qa_llm_message WHERE message_id = :messageId")) {
            UUID messageId = (UUID) params.get("messageId");
            MessageRow message = messages.get(messageId);
            if (message == null) {
                return List.of();
            }
            if (sql.contains("SELECT role, content, thinking, answer_version_id")) {
                return List.<Object[]>of(new Object[] { message.role, message.content,
                        message.thinking, message.answerVersionId, message.status,
                        message.source, message.sourceVersionId });
            }
            if (sql.contains("message_status")) {
                return List.<Object[]>of(new Object[] { message.id, message.role,
                        message.content, message.thinking, message.source,
                        message.sourceVersionId, message.answerVersionId, message.status });
            }
            return List.<Object[]>of(new Object[] { message.id, message.role,
                    message.content, message.thinking, message.source,
                    message.sourceVersionId, message.answerVersionId });
        }
        if (sql.contains("SELECT message_id FROM public.qa_llm_message "
                + "WHERE answer_version_id")) {
            UUID answerId = (UUID) params.get("answerVersionId");
            return messageList.stream().filter(row -> answerId.equals(row.answerVersionId))
                    .map(row -> row.id).toList();
        }
        return null;
    }

        private List<?> objectList(String sql, Map<String, Object> params) {
            if (sql.contains("o.message_id = :messageId")) {
                UUID messageId = (UUID) params.get("messageId");
                UUID callId = inputs.stream().filter(row -> row.messageId.equals(messageId))
                        .map(row -> row.callId).sorted().findFirst().orElse(null);
                if (callId == null) {
                    return List.of();
                }
                return objects.stream()
                        .filter(row -> row.messageId.equals(messageId) && row.callId.equals(callId))
                        .sorted(Comparator.comparingInt((ObjectRow row) -> row.inputOrdinal)
                                .thenComparingInt(row -> row.objectOrdinal))
                        .map(this::objectProjection).toList();
            }
            if (sql.contains("g.answer_version_id = :answerVersionId")) {
                UUID answerId = (UUID) params.get("answerVersionId");
                List<UUID> callIds = calls.values().stream()
                        .filter(call -> answerId.equals(generationAnswers.get(call.generationId)))
                        .sorted(Comparator.comparing((CallRow call) -> call.createdAt)
                                .thenComparing(call -> call.callId))
                        .map(call -> call.callId).toList();
                List<Object[]> rows = new ArrayList<>();
                for (UUID callId : callIds) {
                    objects.stream().filter(row -> row.callId.equals(callId))
                            .sorted(Comparator.comparingInt((ObjectRow row) -> row.inputOrdinal)
                                    .thenComparingInt(row -> row.objectOrdinal))
                            .forEach(row -> rows.add(objectProjection(row)));
                }
                return rows;
            }
            if (sql.contains("WHERE o.call_id = :callId AND o.input_ordinal = :inputOrdinal")) {
                UUID callId = (UUID) params.get("callId");
                int ordinal = ((Number) params.get("inputOrdinal")).intValue();
                return objects.stream().filter(row -> row.callId.equals(callId)
                                && row.inputOrdinal == ordinal)
                        .sorted(Comparator.comparingInt(row -> row.objectOrdinal))
                        .map(row -> new Object[] { row.domain, row.objectId, row.attachmentId,
                                row.materialId, row.materialVersionId, row.materialFileId,
                                row.messageId, row.contentOffset, row.channel })
                        .toList();
            }
            if (sql.contains("WHERE call_id = :callId AND input_ordinal = :inputOrdinal")
                    && sql.contains("object_ordinal = :objectOrdinal")) {
                UUID callId = (UUID) params.get("callId");
                int inputOrdinal = ((Number) params.get("inputOrdinal")).intValue();
                int objectOrdinal = ((Number) params.get("objectOrdinal")).intValue();
                return objects.stream().filter(row -> row.callId.equals(callId)
                                && row.inputOrdinal == inputOrdinal
                                && row.objectOrdinal == objectOrdinal)
                        .map(row -> new Object[] { row.messageId, row.contentOffset, row.channel,
                                row.domain, row.objectId, row.attachmentObjectId, row.attachmentId,
                                row.materialId, row.materialObjectId, row.materialVersionId,
                                row.materialFileId })
                        .toList();
            }
            throw new AssertionError("Unexpected object query: " + sql);
        }

        private Object[] objectProjection(ObjectRow row) {
            return new Object[] { row.domain, row.objectId, row.attachmentId, row.materialId,
                    row.materialVersionId, row.materialFileId, row.messageId, row.inputOrdinal,
                    row.contentOffset, row.channel };
        }

        private Object single(String sql, Map<String, Object> params) {
            sql = sql.replaceAll("\\s+", " ");
            if (sql.contains("SELECT count(*) FROM public.qa_llm_call")) {
                return calls.containsKey((UUID) params.get("callId")) ? 1L : 0L;
            }
            throw new AssertionError("Unexpected single query: " + sql);
        }

    private int update(String sql, Map<String, Object> params) {
            String normalized = sql.replaceAll("\\s+", " ");
        if (normalized.contains("INSERT INTO public.qa_llm_message")) {
            return insertMessage(params);
        }
        if (normalized.contains("INSERT INTO public.qa_llm_call_input_object")) {
            return insertObject(params);
        }
        if (normalized.contains("INSERT INTO public.qa_llm_call_input")) {
            return insertInput(params);
        }
        if (normalized.contains("INSERT INTO public.qa_llm_call")) {
            return insertCall(params);
        }
        return updateCall(normalized, params);
    }

    private int updateCall(String sql, Map<String, Object> params) {
        if (sql.contains("UPDATE public.qa_llm_call SET call_status = 'SENT'")) {
            return markSent(params);
        }
        if (sql.contains("UPDATE public.qa_llm_call SET call_status = :status")) {
            return recordOutcome(params);
        }
        if (sql.contains("UPDATE public.qa_llm_call SET output_message_id = :outputMessageId")) {
            return bindOutput(params);
        }
        if (sql.contains("UPDATE public.qa_llm_call SET output_status = 'COMPLETE'")) {
            return completeOutput(params);
        }
        throw new AssertionError("Unexpected update: " + sql);
    }

    private int insertInput(Map<String, Object> params) {
        UUID callId = (UUID) params.get("callId");
        int ordinal = ((Number) params.get("ordinal")).intValue();
        UUID messageId = (UUID) params.get("messageId");
        boolean exists = inputs.stream().anyMatch(row -> row.callId.equals(callId)
                && row.ordinal == ordinal);
        if (!exists) {
            inputs.add(new InputRow(callId, ordinal, messageId));
        }
        return 1;
    }

    private int insertCall(Map<String, Object> params) {
        UUID callId = (UUID) params.get("callId");
        if (calls.containsKey(callId)) {
            return 0;
        }
        CallRow row = new CallRow();
        row.callId = callId;
        row.generationId = (UUID) params.get("generationId");
        row.stage = (String) params.get("stage");
        row.callStatus = (String) params.get("callStatus");
        row.outputStatus = (String) params.get("outputStatus");
        row.outputMessageId = (UUID) params.get("outputMessageId");
        row.outputBoundAt = (Instant) params.get("outputBoundAt");
        row.createdAt = (Instant) params.get("createdAt");
        row.updatedAt = (Instant) params.get("updatedAt");
        if (row.callStatus == null || row.outputStatus == null || row.updatedAt == null) {
            throw new IllegalStateException("call columns missing");
        }
        calls.put(callId, row);
        return 1;
    }

    private int markSent(Map<String, Object> params) {
        CallRow call = calls.get((UUID) params.get("callId"));
        if (call == null || !("PREPARED".equals(call.callStatus)
                || "OUTBOUND_AUTHORIZED".equals(call.callStatus))) {
            return 0;
        }
        call.callStatus = "SENT";
        call.updatedAt = max(call.updatedAt, (Instant) params.get("changedAt"));
        return 1;
    }

    private int recordOutcome(Map<String, Object> params) {
        CallRow call = calls.get((UUID) params.get("callId"));
        String target = (String) params.get("status");
        if (call == null || !allowedTransition(call.callStatus, target)) {
            return 0;
        }
        call.callStatus = target;
        call.updatedAt = max(call.updatedAt, (Instant) params.get("changedAt"));
        return 1;
    }

    private int bindOutput(Map<String, Object> params) {
        CallRow call = calls.get((UUID) params.get("callId"));
        if (call == null || call.outputMessageId != null
                || "PREPARED".equals(call.callStatus)
                || "OUTBOUND_AUTHORIZED".equals(call.callStatus)) {
            return 0;
        }
        String outputStatus = (String) params.get("outputStatus");
        if ("COMPLETE".equals(outputStatus)) {
            requireCompletedSealed((UUID) params.get("outputMessageId"));
        }
        call.outputMessageId = (UUID) params.get("outputMessageId");
        call.outputStatus = outputStatus;
        call.outputBoundAt = (Instant) params.get("outputBoundAt");
        call.updatedAt = max(call.updatedAt, (Instant) params.get("changedAt"));
        return 1;
    }

    private int completeOutput(Map<String, Object> params) {
        CallRow call = calls.get((UUID) params.get("callId"));
        if (call == null || !"PARTIAL".equals(call.outputStatus)
                || !Objects.equals(call.outputMessageId, params.get("outputMessageId"))) {
            return 0;
        }
        requireCompletedSealed(call.outputMessageId);
        call.outputStatus = "COMPLETE";
        call.updatedAt = max(call.updatedAt, (Instant) params.get("changedAt"));
        return 1;
    }

        private boolean allowedTransition(String oldStatus, String newStatus) {
            if (Objects.equals(oldStatus, newStatus)) {
                return false;
            }
            return switch (oldStatus) {
                case "PREPARED" -> List.of("OUTBOUND_AUTHORIZED", "SENT", "SUCCEEDED", "FAILED",
                        "UNKNOWN").contains(newStatus);
                case "OUTBOUND_AUTHORIZED" -> List.of("SENT", "FAILED", "UNKNOWN")
                        .contains(newStatus);
                case "SENT" -> List.of("SUCCEEDED", "FAILED", "UNKNOWN").contains(newStatus);
                default -> false;
            };
        }

        private void requireCompletedSealed(UUID messageId) {
            MessageRow message = messages.get(messageId);
            if (message == null || !"COMPLETED".equals(message.status)
                    || message.sealedAt == null) {
                throw new IllegalStateException("complete output requires sealed completed message");
            }
        }

        private int insertMessage(Map<String, Object> params) {
            MessageRow row = new MessageRow();
            row.id = (UUID) params.get("messageId");
            row.role = (String) params.get("role");
            row.status = (String) params.get("status");
            row.content = (String) params.get("content");
            row.thinking = (String) params.get("thinking");
            row.source = (String) params.get("source");
            row.sourceVersionId = (UUID) params.get("sourceVersionId");
            row.answerVersionId = (UUID) params.get("answerVersionId");
            row.createdAt = (Instant) params.get("createdAt");
            row.updatedAt = (Instant) params.get("updatedAt");
            row.sealedAt = (Instant) params.get("sealedAt");
            if (row.source == null || row.role == null || row.content == null
                    || row.createdAt == null || row.updatedAt == null) {
                throw new IllegalStateException("message columns missing");
            }
            if (row.source.equals("ASSISTANT_OUTPUT") != (row.answerVersionId != null)) {
                throw new IllegalStateException("ASSISTANT_OUTPUT answer_version_id pair invalid");
            }
            boolean terminal = List.of("COMPLETED", "FAILED", "UNKNOWN").contains(row.status);
            if (terminal != (row.sealedAt != null)) {
                throw new IllegalStateException("sealed status pair invalid");
            }
            if (messages.containsKey(row.id)) {
                throw new IllegalStateException("duplicate message");
            }
            if (row.answerVersionId != null && messages.values().stream()
                    .anyMatch(existing -> row.answerVersionId.equals(existing.answerVersionId))) {
                throw new IllegalStateException("duplicate answer output message");
            }
            messages.put(row.id, row);
            messageList.add(row);
            return 1;
        }

    private int insertObject(Map<String, Object> params) {
        ObjectRow row = objectRow(params);
        validateObjectRow(row);
        boolean exists = objects.stream().anyMatch(existing ->
                existing.callId.equals(row.callId) && existing.inputOrdinal == row.inputOrdinal
                        && existing.objectOrdinal == row.objectOrdinal);
        if (!exists) {
            objects.add(row);
        }
        return 1;
    }

    private static ObjectRow objectRow(Map<String, Object> params) {
        ObjectRow row = new ObjectRow();
        row.callId = (UUID) params.get("callId");
        row.inputOrdinal = ((Number) params.get("inputOrdinal")).intValue();
        row.messageId = (UUID) params.get("messageId");
        row.objectOrdinal = ((Number) params.get("objectOrdinal")).intValue();
        row.contentOffset = ((Number) params.get("contentOffset")).intValue();
        row.channel = (String) params.get("channel");
        row.domain = (String) params.get("domain");
        row.objectId = (UUID) params.get("objectId");
        row.attachmentObjectId = (UUID) params.get("attachmentObjectId");
        row.attachmentId = (UUID) params.get("attachmentId");
        row.materialId = (UUID) params.get("materialId");
        row.materialObjectId = (UUID) params.get("materialObjectId");
        row.materialVersionId = (UUID) params.get("materialVersionId");
        row.materialFileId = (UUID) params.get("materialFileId");
        return row;
    }

    private static void validateObjectRow(ObjectRow row) {
        if (row.channel == null || row.domain == null || row.objectId == null) {
            throw new IllegalStateException("object columns missing");
        }
        if (row.domain.startsWith("QA_ATTACHMENT")) {
            validateAttachmentObject(row);
        } else {
            validateMaterialObject(row);
        }
    }

    private static void validateAttachmentObject(ObjectRow row) {
        if (!row.objectId.equals(row.attachmentObjectId) || row.attachmentId == null
                || row.materialId != null || row.materialObjectId != null
                || row.materialVersionId != null || row.materialFileId != null) {
            throw new IllegalStateException("attachment object domain pair invalid");
        }
    }

    private static void validateMaterialObject(ObjectRow row) {
        if (!row.objectId.equals(row.materialObjectId) || row.materialId == null
                || row.attachmentObjectId != null || row.attachmentId != null
                || row.materialVersionId == null || row.materialFileId == null) {
            throw new IllegalStateException("material object domain pair invalid");
        }
    }

        private static Instant max(Instant left, Instant right) {
            if (right == null || right.isBefore(left)) {
                return left;
            }
            return right;
        }
    }

    private record SqlStatement(String operation, String sql, Map<String, Object> params) { }

    private record InputRow(UUID callId, int ordinal, UUID messageId) { }

    private static final class CallRow {
        UUID callId;
        UUID generationId;
        String stage;
        String callStatus;
        String outputStatus;
        UUID outputMessageId;
        Instant outputBoundAt;
        Instant createdAt;
        Instant updatedAt;
    }

    private static final class MessageRow {
        UUID id;
        String role;
        String status;
        String content;
        String thinking;
        String source;
        UUID sourceVersionId;
        UUID answerVersionId;
        Instant createdAt;
        Instant updatedAt;
        Instant sealedAt;

        static MessageRow assistantOutput(UUID answerVersionId, String content, String thinking) {
            MessageRow row = new MessageRow();
            row.id = answerVersionId;
            row.role = "ASSISTANT";
            row.status = "COMPLETED";
            row.content = content;
            row.thinking = thinking;
            row.source = "ASSISTANT_OUTPUT";
            row.answerVersionId = answerVersionId;
            row.createdAt = NOW;
            row.updatedAt = NOW;
            row.sealedAt = NOW;
            return row;
        }

        static MessageRow planOutput(UUID messageId, String content, String thinking) {
            MessageRow row = new MessageRow();
            row.id = messageId;
            row.role = "ASSISTANT";
            row.status = "FAILED";
            row.content = content;
            row.thinking = thinking;
            row.source = "PLAN_OUTPUT";
            row.createdAt = NOW;
            row.updatedAt = NOW;
            row.sealedAt = NOW;
            return row;
        }
    }

    private static final class ObjectRow {
        UUID callId;
        int inputOrdinal;
        UUID messageId;
        int objectOrdinal;
        int contentOffset;
        String channel;
        String domain;
        UUID objectId;
        UUID attachmentObjectId;
        UUID attachmentId;
        UUID materialId;
        UUID materialObjectId;
        UUID materialVersionId;
        UUID materialFileId;
    }
}
