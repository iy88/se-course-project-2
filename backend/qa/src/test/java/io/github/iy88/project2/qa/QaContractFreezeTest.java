package io.github.iy88.project2.qa;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort.SectionRef;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import io.github.iy88.project2.qa.rag.QaMediaPort;
import io.github.iy88.project2.qa.rag.RagMessage;
import io.github.iy88.project2.qa.stream.StreamEvents;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QaContractFreezeTest {
    private final ObjectMapper mapper = mapper();

    private static ObjectMapper mapper() {
        SimpleModule module = new SimpleModule();
        module.addSerializer(Instant.class, new JsonSerializer<>() {
            @Override
            public void serialize(Instant value, JsonGenerator generator,
                    SerializerProvider serializers) throws java.io.IOException {
                generator.writeString(value.toString());
            }
        });
        return new ObjectMapper().registerModule(module);
    }

    @Test
    void contextUsageSerializesTheAlternativeLimitOnlyWhenKnown() throws Exception {
        var legacy = new QaViews.ContextUsage(10L, 100L, 90L, 80L, 10L, "EXACT");
        var bothLimits = new QaViews.ContextUsage(10L, 100L, 90L, 80L, 10L, "EXACT", 120L);
        assertThat(mapper.valueToTree(legacy).has("nonThinkingInputLimitTokens")).isFalse();
        JsonNode serialized = mapper.valueToTree(bothLimits);
        assertThat(serialized.get("nonThinkingInputLimitTokens").asLong()).isEqualTo(120L);
        assertThat(mapper.treeToValue(serialized, QaViews.ContextUsage.class)).isEqualTo(bothLimits);
        assertThat(mapper.readValue(mapper.writeValueAsString(legacy), QaViews.ContextUsage.class))
                .isEqualTo(legacy);
    }

    @Test
    void assistantMessageKeepsExactSingleContentAndNullableThinking() throws Exception {
        UUID messageId = UUID.randomUUID();
        UUID parentId = UUID.randomUUID();
        String thinking = "思考\r\n[cite:1]";
        String content = "正文  \r\n[cite:2]\n\n```java\nint x = 1;\n```";
        QaViews.AssistantMessageView view = new QaViews.AssistantMessageView(messageId, parentId, "ASSISTANT", "COMPLETED", thinking, content, QaViews.QueryTokenUsage.unknown(), Instant.parse("2026-12-19T00:00:00Z"), null, null, null);
        JsonNode json = mapper.readTree(mapper.writeValueAsString(view));
        assertThat(json.get("thinking").asText()).isEqualTo(thinking);
        assertThat(json.get("content").asText()).isEqualTo(content);
        assertThat(json.has("parts")).isFalse();
        assertThat(view.thinking()).isEqualTo(thinking);
        assertThat(view.content()).isEqualTo(content);
        assertThat(view.role()).isEqualTo("ASSISTANT");
    }

    @Test
    void missingThinkingIsNullAndContentIsAlwaysTextual() throws Exception {
        UUID messageId = UUID.randomUUID();
        QaViews.AssistantMessageView missing = new QaViews.AssistantMessageView(messageId, null, "ASSISTANT", "RUNNING", null, null, QaViews.QueryTokenUsage.unknown(), Instant.parse("2026-12-19T00:00:00Z"), null, null, null);
        JsonNode json = mapper.readTree(mapper.writeValueAsString(missing));
        assertThat(json.has("thinking")).isTrue();
        assertThat(json.get("thinking").isNull()).isTrue();
        assertThat(new QaViews.AssistantMessageView(messageId, null, "ASSISTANT", "RUNNING", "", "正文", QaViews.QueryTokenUsage.unknown(), Instant.parse("2026-12-19T00:00:00Z"), null, null, null).thinking()).isNull();
        assertThat(json.get("content").isTextual()).isTrue();
        assertThat(json.get("content").asText()).isEmpty();
    }

    @Test
    void deltaUsesChannelAndTextAppendWithoutLegacyFieldLeak() throws Exception {
        UUID answerId = UUID.randomUUID();
        String text = "频谱分解见课程讲义。\n[ci";
        StreamEvents.Delta thinking = new StreamEvents.Delta(answerId, "THINKING", "模型本次返回的思考文本");
        StreamEvents.Delta content = new StreamEvents.Delta(answerId, "CONTENT", text);
        JsonNode thinkingJson = mapper.readTree(mapper.writeValueAsString(thinking));
        JsonNode contentJson = mapper.readTree(mapper.writeValueAsString(content));
        assertThat(thinkingJson.size()).isEqualTo(3);
        assertThat(thinkingJson.get("answerVersionId").asText()).isEqualTo(answerId.toString());
        assertThat(thinkingJson.get("channel").asText()).isEqualTo("THINKING");
        assertThat(thinkingJson.get("textAppend").asText()).isEqualTo("模型本次返回的思考文本");
        assertThat(contentJson.get("channel").asText()).isEqualTo("CONTENT");
        assertThat(contentJson.get("textAppend").asText()).isEqualTo(text);
        assertThat(contentJson.has("partId")).isFalse();
        assertThat(contentJson.has("kind")).isFalse();
        assertThat(contentJson.has("markdownAppend")).isFalse();
        assertThat(contentJson.has("citationIds")).isFalse();
        assertThat(new StreamEvents.Delta(answerId, StreamEvents.Channel.CONTENT, "x").channel())
                .isEqualTo("CONTENT");

        StreamEvents.Delta decoded = mapper.readValue(
                "{\"answerVersionId\":\"" + answerId + "\",\"channel\":\"THINKING\","
                        + "\"textAppend\":\"r\\n\"}",
                StreamEvents.Delta.class);
        assertThat(decoded.channel()).isEqualTo("THINKING");
        assertThat(decoded.textAppend()).isEqualTo("r\n");

        assertThatThrownBy(() -> new StreamEvents.Delta(answerId, "OTHER", "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StreamEvents.Delta(null, "CONTENT", "x"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void sourcesKeepSentBasisOrdinalsAndOptionalReplacementProjection() throws Exception {
        UUID answerId = UUID.randomUUID();
        UUID citationId = UUID.randomUUID();
        QaViews.CitationView sent = new QaViews.CitationView(citationId, answerId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "资料", "a.pdf", null, List.of(new QaViews.LocatorView("PAGE/p=3", null, null)), "AVAILABLE", 3);
        QaViews.BasisReplacement replaced = new QaViews.BasisReplacement(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        StreamEvents.Sources sources = new StreamEvents.Sources(answerId, true, List.of(sent.materialVersionId()), List.of(), List.of(sent), List.of(replaced));
        JsonNode json = mapper.readTree(mapper.writeValueAsString(sources));
        assertThat(json.get("sourceSummaries").get(0).get("ordinal").asInt()).isEqualTo(3);
        assertThat(json.get("replaced").get(0).get("materialId").asText())
                .isEqualTo(replaced.materialId().toString());
        StreamEvents.Sources noReplacement = new StreamEvents.Sources(answerId, false, List.of(), List.of(), List.of(), List.of());
        JsonNode noReplacementJson = mapper.readTree(mapper.writeValueAsString(noReplacement));
        assertThat(noReplacementJson.has("replaced")).isFalse();
    }

    @Test
    void snapshotCarriesRecoveryConfirmationOnlyWhenPresent() throws Exception {
        QaViews.SessionSnapshot legacy = snapshot(null, null);
        JsonNode legacyJson = mapper.readTree(mapper.writeValueAsString(legacy));
        assertThat(legacyJson.has("recoveryOperationId")).isFalse();
        assertThat(legacyJson.has("recoveryConfirmation")).isFalse();

        UUID operationId = UUID.randomUUID();
        QaViews.SessionSnapshot recovered = snapshot(operationId, "PENDING");
        JsonNode json = mapper.readTree(mapper.writeValueAsString(recovered));
        assertThat(json.get("recoveryOperationId").asText()).isEqualTo(operationId.toString());
        assertThat(json.get("recoveryConfirmation").asText()).isEqualTo("PENDING");
        assertThatThrownBy(() -> snapshot(operationId, "MAYBE"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void feedbackProjectionUsesSingleContentAndNeverExposesThinking() throws Exception {
        UUID questionId = UUID.randomUUID();
        UUID answerId = UUID.randomUUID();
        QaViews.ReadOnlyEvidence evidence = new QaViews.ReadOnlyEvidence(true, 1, questionId, answerId, List.of(UUID.randomUUID()), "问题", "回答正文", List.of());
        JsonNode json = mapper.readTree(mapper.writeValueAsString(evidence));
        assertThat(json.get("content").asText()).isEqualTo("回答正文");
        assertThat(json.has("thinking")).isFalse();
        assertThat(json.has("parts")).isFalse();
        assertThat(json.has("answerText")).isFalse();
        assertThat(evidence.content()).isEqualTo("回答正文");
    }

    @Test
    void mediaAndImagePartsCarryStableObjectIdWithoutLeakingBytes() {
        UUID imageId = UUID.randomUUID();
        UUID objectId = UUID.randomUUID();
        UUID attachmentId = UUID.randomUUID();
        UUID materialId = UUID.randomUUID();
        UUID materialVersionId = UUID.randomUUID();
        UUID materialFileId = UUID.randomUUID();
        byte[] bytes = {1, 2, 3};
        QaMediaPort.InlineMedia media = new QaMediaPort.InlineMedia(imageId, objectId, attachmentId, materialId, materialVersionId, materialFileId, "image/png", "p=1", bytes);
        bytes[0] = 9;
        assertThat(media.objectId()).isEqualTo(objectId);
        assertThat(media.attachmentId()).isEqualTo(attachmentId);
        assertThat(media.content()).containsExactly((byte) 1, (byte) 2, (byte) 3);
        assertThat(media.toString()).doesNotContain("[1, 2, 3]");

        RagMessage.ImagePart image = new RagMessage.ImagePart(imageId, objectId, attachmentId, materialId, materialVersionId, materialFileId, "image/png", "p=1", media.content());
        assertThat(image.objectId()).isEqualTo(objectId);
        assertThat(image.attachmentId()).isEqualTo(attachmentId);
        assertThat(image.content()).containsExactly((byte) 1, (byte) 2, (byte) 3);
        assertThat(new QaMediaPort.TextSegment(attachmentId, objectId, "a.txt", "text").text())
                .isEqualTo("text");
    }

    @Test
    void contentReaderAndReadViewSeparateOriginalChannelsAndDeleteWatermark() throws Exception {
        UUID answerId = UUID.randomUUID();
        QaPorts.AnswerContent content = new QaPorts.AnswerContent(answerId, "思考", "正文\r\n");
        assertThat(content.thinking()).isEqualTo("思考");
        assertThat(content.content()).isEqualTo("正文\r\n");
        assertThatThrownBy(() -> new QaPorts.AnswerContent(answerId, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new QaPorts.AnswerContent(answerId, null, "").thinking()).isNull();
        assertThat(new QaPorts.AnswerContent(answerId, "", "x").thinking()).isNull();

        QaPorts.ContentReader reader = new QaPorts.ContentReader() {
            @Override
            public QaPorts.AnswerContent readAnswerContent(UUID id) {
                return new QaPorts.AnswerContent(id, "思考", "正文\r\n");
            }

            @Override
            public List<QaPorts.CitationRecord> citationsByAnswer(UUID id) {
                return List.of();
            }

            @Override
            public List<SectionRef> sentCourseSources(List<UUID> ids) {
                return List.of();
            }

            @Override
            public List<QaPorts.CitationRecord> sentSources(UUID id) {
                return List.of();
            }

            @Override
            public java.util.Optional<QaPorts.CitationRecord> citation(UUID id) {
                return java.util.Optional.empty();
            }

            @Override
            public List<QaPorts.CitationRecord> citationsByIds(java.util.Collection<UUID> ids) {
                return List.of();
            }
        };
        QaPorts.AnswerContent original = reader.readAnswerContent(answerId);
        assertThat(original.thinking()).isEqualTo("思考");
        assertThat(original.content()).isEqualTo("正文\r\n");
        assertThat(original.content()).doesNotContain("思考");
        Method readAnswerContent = QaPorts.ContentReader.class.getMethod(
                "readAnswerContent", UUID.class);
        assertThat(Modifier.isAbstract(readAnswerContent.getModifiers())).isTrue();

        UUID sessionId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        QaViews.SessionSnapshot snapshot = new QaViews.SessionSnapshot(sessionId, new QaViews.OriginView("DIRECT", null, null, null, new QaViews.TitleSnapshots(null, null, null)), "5", "9", null, null, null, null, List.of(), List.of(), QaViews.ContextUsage.unavailable(), List.of(), null, null, null);
        QaPorts.QaReadPort readPort = new QaPorts.QaReadPort() {
            @Override
            public QaViews.SessionSnapshot readOwnedSnapshot(UUID actorId, UUID sid,
                    UUID requestedAnswerId) {
                return snapshot;
            }

            @Override
            public QaPorts.AccessStamp authorizeSubscription(UUID actorId, UUID sid, UUID guardRef) {
                return new QaPorts.AccessStamp(ownerId, 7L, 5L);
            }

            @Override
            public QaPorts.FrozenPath readFrozenPath(UUID generationId, UUID sid,
                    List<QaPorts.MessageRef> orderedRefs) {
                throw new UnsupportedOperationException();
            }

            @Override
            public QaPorts.FrozenPath readCurrentPath(UUID sid, List<QaPorts.MessageRef> orderedRefs) {
                throw new UnsupportedOperationException();
            }

            @Override
            public QaPorts.StreamCursor readStreamCursor(UUID actorId, UUID sid) {
                return new QaPorts.StreamCursor(new QaPorts.AccessStamp(ownerId, 7L, 5L), 9L);
            }

            @Override
            public QaPorts.ConsistentSnapshot readConsistentSnapshot(UUID actorIdValue, UUID sid,
                    UUID answerVersionId) {
                return new QaPorts.ConsistentSnapshot(snapshot, new QaPorts.AccessStamp(ownerId, 7L, 5L), 9L);
            }
        };
        QaPorts.ConsistentSnapshot view = readPort.readConsistentSnapshot(ownerId, sessionId, null);
        assertThat(view.snapshot()).isSameAs(snapshot);
        assertThat(view.throughSeq()).isEqualTo(9L);
        assertThat(view.deleteRevision()).isEqualTo(7L);
        assertThat(view.historyRevision()).isEqualTo(5L);
        assertThat(view.ownerId()).isEqualTo(ownerId);
    }

    @Test
    void callTraceContractsUseObjectIdsInsteadOfBinaryPayloads() throws Exception {
        UUID messageId = UUID.randomUUID();
        UUID callId = UUID.randomUUID();
        UUID answerId = UUID.randomUUID();
        UUID objectId = UUID.randomUUID();
        QaPorts.ObjectReference ref = new QaPorts.ObjectReference(objectId, QaPorts.ObjectDomain.MATERIAL_DERIVED_IMAGE, null, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), messageId, 2, 17, "CONTENT");
        QaPorts.LlmMessage message = new QaPorts.LlmMessage(messageId, "ASSISTANT", "GENERATION_OUTPUT", answerId, "正文", null, List.of(ref));
        assertThat(message.content()).isEqualTo("正文");
        assertThat(message.thinking()).isNull();
        assertThat(message.objectReferences()).containsExactly(ref);
        assertThat(ref.objectId()).isEqualTo(objectId);
        assertThat(ref.messageOrdinal()).isEqualTo(2);
        assertThat(ref.contentPosition()).isEqualTo(17);
        JsonNode json = mapper.readTree(mapper.writeValueAsString(message));
        assertThat(json.has("content")).isTrue();
        assertThat(json.get("thinking").isNull()).isTrue();
        assertThat(json.get("objectReferences").get(0).get("objectId").asText())
                .isEqualTo(objectId.toString());
        assertThat(json.toString()).doesNotContain("base64", "data:");

        QaPorts.LlmCallInput input = new QaPorts.LlmCallInput(callId, 1, messageId);
        assertThat(input.ordinal()).isEqualTo(1);
        QaPorts.LlmCall call = new QaPorts.LlmCall(callId, answerId, null, null, "QA_GENERATION", "GENERATE", "dashscope", "qwen3.8-flash", "fixture-v1", QaPorts.CallStatus.SENT, messageId, QaPorts.OutputStatus.PARTIAL, Instant.parse("2026-12-19T00:00:00Z"), Instant.parse("2026-12-19T00:00:01Z"), null, null);
        assertThat(call.outputMessageId()).isEqualTo(messageId);
        assertThat(call.outputStatus()).isEqualTo(QaPorts.OutputStatus.PARTIAL);
        assertThat(call.callId()).isEqualTo(callId);
    }

    @Test
    void recoveryAndLeaseContractsExposeStableWireValues() {
        UUID operationId = UUID.randomUUID();
        QaPorts.RecoveryReceipt receipt = new QaPorts.RecoveryReceipt(operationId, QaPorts.RecoveryConfirmation.PENDING);
        assertThat(receipt.operationId()).isEqualTo(operationId);
        assertThat(receipt.confirmation()).isEqualTo(QaPorts.RecoveryConfirmation.PENDING);
        assertThat(QaPorts.RecoveryConfirmation.CONFIRMED.wireValue()).isEqualTo("CONFIRMED");
        assertThat(QaPorts.RecoveryConfirmation.from("PENDING"))
                .isEqualTo(QaPorts.RecoveryConfirmation.PENDING);
        assertThat(new QaPorts.AttachmentRef(UUID.randomUUID(), "a.pdf", "application/pdf", 1L, Instant.parse("2026-12-19T00:00:00Z"), true, UUID.randomUUID()).objectId())
                .isNotNull();

        UUID sessionId = UUID.randomUUID();
        StreamEvents.SessionDeleted deleted = new StreamEvents.SessionDeleted(sessionId, "4");
        assertThat(deleted.sessionId()).isEqualTo(sessionId);
        assertThat(deleted.historyRevision()).isEqualTo("4");
        assertThat(new StreamEvents.SubscriptionClosed()).isNotNull();
    }

    private static QaViews.SessionSnapshot snapshot(UUID recoveryOperationId, String confirmation) {
        return new QaViews.SessionSnapshot(UUID.randomUUID(), new QaViews.OriginView("DIRECT", null, null, null, new QaViews.TitleSnapshots(null, null, null)), "1", "1", null, null, null, null, List.of(), List.of(), QaViews.ContextUsage.unavailable(), List.of(), null, recoveryOperationId, confirmation);
    }
}
