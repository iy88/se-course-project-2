package io.github.iy88.project2.qa.bridge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.model.QaModelCalls;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.async.QaModelStageWorker;
import io.github.iy88.project2.qa.call.QaLlmTrace;
import io.github.iy88.project2.qa.generation.GenerationStage;
import io.github.iy88.project2.qa.generation.GenerationWorkContext;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import io.github.iy88.project2.qa.rag.PlanSettings;
import io.github.iy88.project2.qa.rag.PromptAssembler;
import io.github.iy88.project2.qa.rag.RagMessage;
import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.rag.RetrievalOptions;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class QaModelCallGatewayTraceTest {
    private static final Instant NOW = Instant.parse("2026-12-20T00:00:00Z");
    private static final Instant DEADLINE = NOW.plusSeconds(30);
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final QaGenerationOptions.Resolved DEFAULT_OPTIONS = QaGenerationOptions.resolve(
            QaGenerationOptions.Request.defaults(), QaGenerationOptions.Policy.dashScopeVerified());

    @Test
    void titleUsesItsOwnBudgetedCallAndDoesNotBindToTheAnswerOutput() {
        var trace = new FakeTrace();
        var calls = new FakeCalls();
        var provider = new FakeProvider(trace.events);
        provider.generationReply = new GenerationProvider.GenerationResult("title-req", "stop",
                GenerationProvider.Usage.EMPTY, "低通滤波原理");
        var gateway = new QaModelCallGateway(provider, calls, settings(), trace,
                new RecordingTransactions(trace), CLOCK);
        var ctx = context("title");
        var request = new io.github.iy88.project2.qa.QaSessionTitles.Request(
                ctx.sessionId(), ctx.generationId(), ctx.answerVersionId());
        var input = new io.github.iy88.project2.qa.QaSessionTitles.Input(
                request, ctx.actorId(), ctx.questionVersionId(), "什么是低通滤波", "保留低频");
        assertThat(gateway.title(input, () -> { })).isEqualTo("低通滤波原理");
        var call = calls.calls.getFirst();
        assertThat(call.purpose()).isEqualTo(ModelUsagePort.Purpose.QA_TITLE);
        assertThat(call.stage()).isEqualTo("TITLE");
        assertThat(call.requestKey()).isEqualTo("qa:title:" + ctx.sessionId() + ":" + call.callId());
        assertThat(call.estimatedTokens()).isGreaterThan(64);
        assertThat(provider.generationRequest.maxOutputTokens()).isEqualTo(64);
        assertThat(provider.generationRequest.messages()).hasSize(2)
                .allSatisfy(message -> assertThat(message.images()).isEmpty());
        assertThat(trace.readCall(calls.invocationCallId).orElseThrow().stage()).isEqualTo("TITLE");
    }

    @Test
    void aNewPreSendTitleClaimGetsANewTaskKeyWhileADuplicateClaimKeepsItsKey() {
        var calls = new FakeCalls();
        var provider = new FakeProvider(new ArrayList<>());
        provider.generationReply = new GenerationProvider.GenerationResult("title", "stop",
                GenerationProvider.Usage.EMPTY, "Title");
        var gateway = new QaModelCallGateway(provider, calls, settings(), null, null, CLOCK);
        var ctx = context("title");
        var input = new io.github.iy88.project2.qa.QaSessionTitles.Input(
                new io.github.iy88.project2.qa.QaSessionTitles.Request(ctx.sessionId(), ctx.generationId(),
                        ctx.answerVersionId()), ctx.actorId(), ctx.questionVersionId(), "q", "a");
        UUID claim = UUID.randomUUID();
        gateway.title(input, claim, () -> { });
        gateway.title(input, claim, () -> { });
        gateway.title(input, UUID.randomUUID(), () -> { });
        assertThat(calls.calls.get(0).requestKey()).isEqualTo(calls.calls.get(1).requestKey())
                .isNotEqualTo(calls.calls.get(2).requestKey());
    }

    @Test
    void planLinksActualInvocationIdOrderedInputsAndIndependentOutput() {
        var trace = new FakeTrace();
        var transactions = new RecordingTransactions(trace);
        var events = trace.events;
        var calls = new FakeCalls();
        calls.invocationCallId = UUID.randomUUID();
        var provider = new FakeProvider(events);
        provider.deltas = List.of(
                GenerationProvider.GenerationDelta.thinking("思考\r\n"),
                GenerationProvider.GenerationDelta.content("{\"subqueries\":"),
                GenerationProvider.GenerationDelta.content("[]}"));
        provider.generationReply = new GenerationProvider.GenerationResult("plan-req", "stop",
                new GenerationProvider.Usage(20L, 10L, 30L, 0L), "", "思考\r\n");
        provider.onStream = () -> {
            var live = trace.readCall(calls.invocationCallId).orElseThrow();
            assertThat(live.status()).isEqualTo(QaPorts.CallStatus.SENT);
            assertThat(live.sentAt()).isNotNull();
            assertThat(trace.readInputs(calls.invocationCallId)).hasSize(4);
        };
        var context = context("plan");
        UUID qHistory = UUID.randomUUID();
        UUID aHistory = UUID.randomUUID();
        UUID qCurrent = context.questionVersionId();
        context = withContext(context, List.of(QaPorts.MessageRef.user(qHistory),
                QaPorts.MessageRef.assistant(aHistory), QaPorts.MessageRef.user(qCurrent)));
        var messages = List.of(
                RagMessage.system("plan system\r\nTEMPLATE"),
                RagMessage.user("history question  ", List.of()),
                RagMessage.assistant("history answer\nline 2"),
                RagMessage.user("current question\r\n  ", List.of()));
        var gateway = new QaModelCallGateway(provider, calls, settings(), trace, transactions, CLOCK);

        String output = gateway.plan(context, messages, 60L, 40, DEADLINE, () -> { });

        assertThat(output).isEqualTo("{\"subqueries\":[]}");
        var captured = calls.calls.getFirst();
        assertThat(captured.retryOfCallId()).isNull();
        assertThat(captured.callId()).isNotEqualTo(calls.invocationCallId);
        var stored = trace.readCall(calls.invocationCallId).orElseThrow();
        assertThat(stored.callId()).isEqualTo(calls.invocationCallId);
        assertThat(stored.callId()).isNotEqualTo(context.generationId());
        assertThat(stored.callId()).isNotEqualTo(context.streamAttemptId());
        assertThat(stored.callId()).isNotEqualTo(context.requestId());
        assertThat(stored.taskId()).isEqualTo(calls.taskId);
        assertThat(stored.itemId()).isEqualTo(calls.itemId);
        assertThat(stored.answerVersionId()).isEqualTo(context.answerVersionId());
        assertThat(stored.purpose()).isEqualTo("QA_PLAN");
        assertThat(stored.stage()).isEqualTo("PLAN");
        assertThat(stored.provider()).isEqualTo("dashscope");
        assertThat(stored.model()).isEqualTo("general-model");
        assertThat(stored.pricingVersion()).isEqualTo("price-v1");
        assertThat(stored.status()).isEqualTo(QaPorts.CallStatus.SUCCEEDED);
        assertThat(stored.outputStatus()).isEqualTo(QaPorts.OutputStatus.COMPLETE);
        assertThat(stored.outputMessageId()).isNotNull()
                .isNotEqualTo(context.answerVersionId())
                .isNotEqualTo(calls.invocationCallId);
        assertThat(stored.sentAt()).isNotNull();
        assertThat(stored.endedAt()).isNotNull();
        assertThat(stored.failureCode()).isNull();

        List<QaPorts.LlmCallInput> links = trace.readInputs(calls.invocationCallId);
        assertThat(links).extracting(QaPorts.LlmCallInput::ordinal).containsExactly(0, 1, 2, 3);
        List<QaPorts.LlmMessage> recorded = trace.readMessages(calls.invocationCallId);
        assertThat(recorded).extracting(QaPorts.LlmMessage::role)
                .containsExactly("SYSTEM", "USER", "ASSISTANT", "USER");
        assertThat(recorded).extracting(QaPorts.LlmMessage::source)
                .containsExactly("SYSTEM_TEMPLATE", "QUESTION_VERSION", "ANSWER_VERSION",
                        "QUESTION_VERSION");
        assertThat(recorded).extracting(QaPorts.LlmMessage::sourceVersionId)
                .containsExactly(null, qHistory, aHistory, qCurrent);
        assertThat(recorded).extracting(QaPorts.LlmMessage::messageId)
                .contains(qHistory, aHistory, qCurrent);
        assertThat(recorded.get(0).messageId()).isNotEqualTo(qHistory);
        assertThat(recorded).extracting(QaPorts.LlmMessage::content)
                .containsExactly("plan system\r\nTEMPLATE", "history question  ",
                        "history answer\nline 2", "current question\r\n  ");
        assertThat(recorded).allSatisfy(message -> {
            assertThat(message.thinking()).isNull();
            assertThat(message.objectReferences()).isEmpty();
        });
        var outputMessage = trace.readOutputMessage(calls.invocationCallId).orElseThrow();
        assertThat(outputMessage.messageId()).isEqualTo(stored.outputMessageId());
        assertThat(outputMessage.source()).isEqualTo("PLAN_OUTPUT");
        assertThat(outputMessage.content()).isEqualTo("{\"subqueries\":[]}");
        assertThat(outputMessage.thinking()).isEqualTo("思考\r\n");
        assertThat(trace.readReferences(context.answerVersionId())).isEmpty();
        assertThat(provider.generationRequest.maxOutputTokens()).isEqualTo(40);
        assertThat(index(events, "trace.retryLookup")).isLessThan(index(events, "trace.call"));
        assertThat(index(events, "commit")).isLessThan(index(events, "provider.stream"));
        assertThat(index(events, "trace.sent")).isLessThan(index(events, "provider.stream"));
        assertThat(index(events, "provider.stream")).isLessThan(index(events, "trace.planMessage"));
        assertThat(index(events, "trace.planMessage")).isLessThan(index(events, "trace.outcome"));
    }

    @Test
    void planStoresMalformedParseFailureTextVerbatimBeforeFallback() {
        var trace = new FakeTrace();
        var transactions = new RecordingTransactions(trace);
        var calls = new FakeCalls();
        var provider = new FakeProvider(trace.events);
        provider.deltas = List.of(GenerationProvider.GenerationDelta.content("not-json {"));
        provider.generationReply = new GenerationProvider.GenerationResult("plan-req", "stop",
                GenerationProvider.Usage.EMPTY, "not-json {");
        var gateway = new QaModelCallGateway(provider, calls, settings(), trace, transactions, CLOCK);

        String output = gateway.plan(context("plan"), List.of(RagMessage.system("sys"),
                RagMessage.user("q", List.of())), 30L, 20, DEADLINE, () -> { });

        assertThat(output).isEqualTo("not-json {");
        var outputMessage = trace.readOutputMessage(calls.invocationCallId).orElseThrow();
        assertThat(outputMessage.content()).isEqualTo("not-json {");
        assertThat(outputMessage.thinking()).isNull();
        assertThat(trace.readCall(calls.invocationCallId).orElseThrow().outputStatus())
                .isEqualTo(QaPorts.OutputStatus.COMPLETE);
    }

    @Test
    void planFailureKeepsUsableFragmentAsPartialOutput() {
        var trace = new FakeTrace();
        var transactions = new RecordingTransactions(trace);
        var calls = new FakeCalls();
        var provider = new FakeProvider(trace.events);
        provider.deltas = List.of(GenerationProvider.GenerationDelta.thinking("思考"),
                GenerationProvider.GenerationDelta.content("{\"sub"));
        provider.streamFailure = new GenerationProvider.CallFailure(true, false, true,
                "PLAN_RATE_LIMITED", null, 429, GenerationProvider.Usage.EMPTY, null);
        var gateway = new QaModelCallGateway(provider, calls, settings(), trace, transactions, CLOCK);

        assertThatThrownBy(() -> gateway.plan(context("plan"), List.of(RagMessage.system("sys"),
                RagMessage.user("q", List.of())), 30L, 20, DEADLINE, () -> { }))
                .isInstanceOfSatisfying(GenerationWorkFailure.class, failure -> {
                    assertThat(failure.failureCode()).isEqualTo("PLAN_RATE_LIMITED");
                    assertThat(failure.retryable()).isTrue();
                });
        var stored = trace.readCall(calls.invocationCallId).orElseThrow();
        assertThat(stored.status()).isEqualTo(QaPorts.CallStatus.FAILED);
        assertThat(stored.sentAt()).isNotNull();
        assertThat(stored.outputStatus()).isEqualTo(QaPorts.OutputStatus.PARTIAL);
        var output = trace.readOutputMessage(calls.invocationCallId).orElseThrow();
        assertThat(output.content()).isEqualTo("{\"sub");
        assertThat(output.thinking()).isEqualTo("思考");
        assertThat(provider.streamCalls).isEqualTo(1);
    }

    @Test
    void generationUsesAnswerVersionOutputAndOrderedObjectIdsWithoutBytes() {
        var trace = new FakeTrace();
        var transactions = new RecordingTransactions(trace);
        var calls = new FakeCalls();
        calls.invocationCallId = UUID.randomUUID();
        var provider = new FakeProvider(trace.events);
        provider.deltas = List.of(GenerationProvider.GenerationDelta.thinking("思"),
                GenerationProvider.GenerationDelta.content("Hello "),
                GenerationProvider.GenerationDelta.content("world"));
        provider.generationReply = new GenerationProvider.GenerationResult("gen-1", "stop",
                new GenerationProvider.Usage(10L, 5L, 15L, null), "Hello world", "思");
        var context = context("generate");
        UUID qHistory = UUID.randomUUID();
        UUID aHistory = UUID.randomUUID();
        UUID qCurrent = context.questionVersionId();
        context = withContext(context, List.of(QaPorts.MessageRef.user(qHistory),
                QaPorts.MessageRef.assistant(aHistory), QaPorts.MessageRef.user(qCurrent)));
        GenerationImages images = generationImages();
        String contextText = "<context>证据😀</context>";
        var messages = List.of(
                RagMessage.system("gen system"),
                RagMessage.user("history question", List.of()),
                RagMessage.assistant("history answer"),
                RagMessage.context(contextText, List.of(images.attachment(), images.material())),
                RagMessage.user("original question", List.of()));
        var gateway = new QaModelCallGateway(provider, calls, settings(), trace, transactions, CLOCK);
        List<GenerationProvider.GenerationDelta> forwarded = new ArrayList<>();
        AtomicBoolean sealed = new AtomicBoolean();

        var result = gateway.generate(context, messages, 60L, DEADLINE, () -> { },
                forwarded::add, reply -> {
                    sealed.set(true);
                    return 3L;
                }, calls.taskId, calls.itemId);

        assertThat(result.text()).isEqualTo("Hello world");
        assertThat(forwarded).extracting(GenerationProvider.GenerationDelta::kind)
                .containsExactly(GenerationProvider.DeltaKind.THINKING,
                        GenerationProvider.DeltaKind.CONTENT,
                        GenerationProvider.DeltaKind.CONTENT);
        assertThat(sealed).isTrue();
        assertThat(provider.generationRequest.messages().get(3).images()).hasSize(2);
        assertThat(provider.generationRequest.messages().get(3).images().getFirst().data())
                .containsExactly(images.attachmentBytes());
        var stored = trace.readCall(calls.invocationCallId).orElseThrow();
        assertThat(stored.callId()).isEqualTo(calls.invocationCallId);
        assertThat(stored.callId()).isNotEqualTo(context.streamAttemptId());
        assertThat(stored.callId()).isNotEqualTo(context.generationId());
        assertThat(stored.taskId()).isEqualTo(calls.taskId);
        assertThat(stored.purpose()).isEqualTo("QA_GENERATION");
        assertThat(stored.stage()).isEqualTo("GENERATE");
        assertThat(stored.status()).isEqualTo(QaPorts.CallStatus.SUCCEEDED);
        assertThat(stored.outputMessageId()).isEqualTo(context.answerVersionId());
        assertThat(stored.outputStatus()).isEqualTo(QaPorts.OutputStatus.PARTIAL);
        assertThat(trace.readOutputMessage(calls.invocationCallId)).isEmpty();
        assertThat(trace.planMessages).isEmpty();
        List<QaPorts.LlmMessage> recorded = trace.readMessages(calls.invocationCallId);
        assertThat(recorded).extracting(QaPorts.LlmMessage::source)
                .containsExactly("SYSTEM_TEMPLATE", "QUESTION_VERSION", "ANSWER_VERSION",
                        "APPLICATION_CONTEXT", "QUESTION_VERSION");
        assertThat(recorded).extracting(QaPorts.LlmMessage::sourceVersionId)
                .containsExactly(null, qHistory, aHistory, null, qCurrent);
        assertThat(recorded.get(1).messageId()).isEqualTo(qHistory);
        assertThat(recorded.get(2).messageId()).isEqualTo(aHistory);
        assertThat(recorded.get(4).messageId()).isEqualTo(qCurrent);
        assertThat(recorded.get(0).content()).isEqualTo("gen system");
        assertThat(recorded.get(3).content()).isEqualTo(contextText);
        assertThat(recorded).extracting(QaPorts.LlmMessage::thinking).containsOnlyNulls();
        List<QaPorts.ObjectReference> references = recorded.get(3).objectReferences();
        assertThat(references).hasSize(2);
        assertThat(references.get(0).objectId()).isEqualTo(images.attachmentObjectId());
        assertThat(references.get(0).domain()).isEqualTo(QaPorts.ObjectDomain.TEMP_ATTACHMENT_ORIGINAL);
        assertThat(references.get(0).attachmentId()).isEqualTo(images.attachmentId());
        assertThat(references.get(0).materialId()).isNull();
        assertThat(references.get(0).messageId()).isEqualTo(recorded.get(3).messageId());
        assertThat(references.get(0).messageOrdinal()).isEqualTo(3);
        int position = contextText.codePointCount(0, contextText.length());
        assertThat(position).isLessThan(contextText.length());
        assertThat(references.get(0).contentPosition()).isEqualTo(position);
        assertThat(references.get(1).objectId()).isEqualTo(images.materialObjectId());
        assertThat(references.get(1).domain()).isEqualTo(QaPorts.ObjectDomain.MATERIAL_DERIVED_IMAGE);
        assertThat(references.get(1).materialId()).isEqualTo(images.materialId());
        assertThat(references.get(1).materialVersionId()).isEqualTo(images.materialVersionId());
        assertThat(references.get(1).materialFileId()).isEqualTo(images.materialFileId());
        assertThat(references.get(1).contentPosition()).isEqualTo(position);
        assertThat(trace.readReferences(context.answerVersionId())).containsExactlyElementsOf(references);
        String state = trace.describeState();
        assertThat(state).doesNotContain("SYNTHETIC_RAW_BYTES_MARKER_9f3a",
                "SYNTHETIC_RAW_BYTES_MARKER_7c21", "data:image", "base64");
    }

    @Test
    void generationRejectsImageMissingObjectIdBeforeTraceOrProvider() {
        var trace = new FakeTrace();
        var transactions = new RecordingTransactions(trace);
        var calls = new FakeCalls();
        var provider = new FakeProvider(trace.events);
        provider.generationReply = new GenerationProvider.GenerationResult("gen", "stop",
                GenerationProvider.Usage.EMPTY, "ok", "");
        var gateway = new QaModelCallGateway(provider, calls, settings(), trace, transactions, CLOCK);
        byte[] synthetic = "SYNTHETIC_RAW_BYTES_MARKER_9f3a".getBytes(StandardCharsets.UTF_8);
        var missingObject = new RagMessage.ImagePart(UUID.randomUUID(), null, UUID.randomUUID(), null,
                null, null, "image/png", "file=missing.png", synthetic);

        assertThatThrownBy(() -> gateway.generate(context("missing-object"),
                List.of(RagMessage.user("question", List.of(missingObject))), 10L, DEADLINE,
                () -> { }, ignored -> { }, ignored -> 1L, calls.taskId, calls.itemId))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("objectId");
        assertThat(provider.streamCalls).isZero();
        assertThat(calls.calls).isEmpty();
        assertThat(trace.describeState()).doesNotContain("SYNTHETIC_RAW_BYTES_MARKER_9f3a");
    }

    @Test
    void tracesRepeatedAttachmentBlocksAndPlaceholderWithoutStealingQuestionVersions() {
        var trace = new FakeTrace();
        var calls = new FakeCalls();
        var provider = new FakeProvider(trace.events);
        provider.generationReply = new GenerationProvider.GenerationResult("gen-1", "stop",
                GenerationProvider.Usage.EMPTY, "answer", "");
        var gateway = new QaModelCallGateway(provider, calls, settings(), trace,
                new RecordingTransactions(trace), CLOCK);
        var first = context("first");
        var second = context("second");
        var firstQuestion = QaPorts.MessageRef.user(first.questionVersionId());
        var firstImage = generationImages().attachment();
        var secondImage = generationImages().attachment();
        var placeholder = new RagMessage("user", List.of(new RagMessage.TextPart(
                PromptAssembler.EMPTY_QUESTION_PLACEHOLDER)), RagMessage.Kind.ATTACHMENT_ONLY);
        var initial = List.of(RagMessage.system("system"), RagMessage.context("origin", List.of()),
                RagMessage.context("notes.png", List.of(firstImage)), placeholder);
        gateway.generate(withContext(first, List.of(firstQuestion)), initial, 10L, DEADLINE,
                () -> { }, ignored -> { }, ignored -> 1L, calls.taskId, calls.itemId);
        var previous = trace.readMessages(calls.invocationCallId);
        calls.invocationCallId = UUID.randomUUID();
        var follow = new ArrayList<>(initial);
        follow.add(RagMessage.assistant("answer"));
        follow.add(RagMessage.context("notes.png", List.of(secondImage)));
        follow.add(RagMessage.context("evidence", List.of()));
        follow.add(RagMessage.user(PromptAssembler.EMPTY_QUESTION_PLACEHOLDER, List.of()));
        var refs = List.of(firstQuestion, QaPorts.MessageRef.assistant(first.answerVersionId()),
                QaPorts.MessageRef.user(second.questionVersionId()));
        gateway.generate(withContext(second, refs), follow, 10L, DEADLINE,
                () -> { }, ignored -> { }, ignored -> 1L, calls.taskId, calls.itemId);
        var recorded = trace.readMessages(calls.invocationCallId);
        assertThat(recorded.subList(0, initial.size())).isEqualTo(previous);
        assertThat(recorded).extracting(QaPorts.LlmMessage::messageId).doesNotHaveDuplicates();
        assertThat(recorded).extracting(QaPorts.LlmMessage::source).containsExactly("SYSTEM_TEMPLATE",
                "APPLICATION_CONTEXT", "APPLICATION_CONTEXT", "EFFECTIVE_INPUT", "ANSWER_VERSION",
                "APPLICATION_CONTEXT", "APPLICATION_CONTEXT", "QUESTION_VERSION");
        assertThat(recorded.get(3).sourceVersionId()).isEqualTo(first.questionVersionId());
        assertThat(recorded.get(4).messageId()).isEqualTo(first.answerVersionId());
        assertThat(recorded.getLast().messageId()).isEqualTo(second.questionVersionId());
        assertThat(recorded.get(5).objectReferences().getFirst().objectId()).isEqualTo(secondImage.objectId());
    }

    @Test
    void repeatedCallsReuseHistoryMessageVersions() {
        var trace = new FakeTrace();
        var transactions = new RecordingTransactions(trace);
        var calls = new FakeCalls();
        var provider = new FakeProvider(trace.events);
        provider.generationReply = new GenerationProvider.GenerationResult("gen-1", "stop",
                GenerationProvider.Usage.EMPTY, "first answer", "");
        var gateway = new QaModelCallGateway(provider, calls, settings(), trace, transactions, CLOCK);
        UUID qHistory = UUID.randomUUID();
        UUID aHistory = UUID.randomUUID();
        var firstContext = context("first");
        UUID firstQuestion = firstContext.questionVersionId();
        var firstContextWithRefs = withContext(firstContext, List.of(
                QaPorts.MessageRef.user(qHistory), QaPorts.MessageRef.assistant(aHistory),
                QaPorts.MessageRef.user(firstQuestion)));
        List<RagMessage> firstMessages = List.of(RagMessage.system("system"),
                RagMessage.user("q0", List.of()), RagMessage.assistant("a0"),
                RagMessage.context("context", List.of()), RagMessage.user("first", List.of()));
        UUID firstInvocation = UUID.randomUUID();
        calls.invocationCallId = firstInvocation;
        gateway.generate(firstContextWithRefs, firstMessages, 10L, DEADLINE, () -> { },
                ignored -> { }, ignored -> 1L, calls.taskId, calls.itemId);
        var secondContext = context("second");
        UUID secondQuestion = secondContext.questionVersionId();
        var secondContextWithRefs = withContext(secondContext, List.of(
                QaPorts.MessageRef.user(firstQuestion),
                QaPorts.MessageRef.assistant(firstContext.answerVersionId()),
                QaPorts.MessageRef.user(secondQuestion)));
        List<RagMessage> secondMessages = List.of(RagMessage.system("system"),
                RagMessage.user("first", List.of()), RagMessage.assistant("first answer"),
                RagMessage.context("context", List.of()), RagMessage.user("second", List.of()));
        UUID secondInvocation = UUID.randomUUID();
        calls.invocationCallId = secondInvocation;
        gateway.generate(secondContextWithRefs, secondMessages, 10L, DEADLINE, () -> { },
                ignored -> { }, ignored -> 1L, calls.taskId, calls.itemId);

        List<QaPorts.LlmMessage> first = trace.readMessages(firstInvocation);
        assertThat(first.get(1).messageId()).isEqualTo(qHistory);
        assertThat(first.get(2).messageId()).isEqualTo(aHistory);
        assertThat(first.get(4).messageId()).isEqualTo(firstQuestion);
        List<QaPorts.LlmMessage> second = trace.readMessages(secondInvocation);
        assertThat(second.get(0).messageId()).isEqualTo(first.get(0).messageId());
        assertThat(second.get(1).messageId()).isEqualTo(firstQuestion);
        assertThat(second.get(2).messageId()).isEqualTo(firstContext.answerVersionId());
    }

    @Test
    void retryLookupPassesPreviousActualCallIdForEachStageOnlyWhenPresent() {
        var trace = new FakeTrace();
        var transactions = new RecordingTransactions(trace);
        UUID previousPlan = UUID.randomUUID();
        UUID previousRerank = UUID.randomUUID();
        UUID previousGenerate = UUID.randomUUID();
        trace.retryByStage.put("PLAN", previousPlan);
        trace.retryByStage.put("RERANK", previousRerank);
        trace.retryByStage.put("GENERATE", previousGenerate);
        var calls = new FakeCalls();
        var provider = new FakeProvider(trace.events);
        provider.rerankReply = new GenerationProvider.RerankResult("rr",
                List.of(new GenerationProvider.RerankItem(0, 0.5)),
                GenerationProvider.Usage.EMPTY);
        provider.generationReply = new GenerationProvider.GenerationResult("gen", "stop",
                GenerationProvider.Usage.EMPTY, "ok", "");
        var gateway = new QaModelCallGateway(provider, calls, settings(), trace, transactions, CLOCK);
        var context = context("retry");

        gateway.rerank(context, "query", List.of(
                new RagPipeline.RerankCandidate("e1", "Title", "Text")), DEADLINE, () -> { });
        gateway.plan(context, List.of(RagMessage.system("sys"),
                RagMessage.user("q", List.of())), 20L, 20, DEADLINE, () -> { });
        gateway.generate(context, List.of(RagMessage.user("q", List.of())), 10L, DEADLINE,
                () -> { }, ignored -> { }, ignored -> 1L, calls.taskId, calls.itemId);

        assertThat(calls.calls).hasSize(3);
        assertThat(calls.calls.get(0).retryOfCallId()).isEqualTo(previousRerank);
        assertThat(calls.calls.get(1).retryOfCallId()).isEqualTo(previousPlan);
        assertThat(calls.calls.get(2).retryOfCallId()).isEqualTo(previousGenerate);
        assertThat(trace.retryLookups).containsExactly(
                context.generationId() + ":RERANK",
                context.generationId() + ":PLAN",
                context.generationId() + ":GENERATE");
        trace.retryByStage.clear();
        calls.calls.clear();
        gateway.plan(context, List.of(RagMessage.system("sys"),
                RagMessage.user("q", List.of())), 20L, 20, DEADLINE, () -> { });
        assertThat(calls.calls.getFirst().retryOfCallId()).isNull();
    }

    @Test
    void preSendRejectionsDoNotCallProviderOrMarkSent() {
        var trace = new FakeTrace();
        var transactions = new RecordingTransactions(trace);
        var calls = new FakeCalls();
        var provider = new FakeProvider(trace.events);
        provider.generationReply = new GenerationProvider.GenerationResult("gen", "stop",
                GenerationProvider.Usage.EMPTY, "ok", "");
        var gateway = new QaModelCallGateway(provider, calls, settings(), trace, transactions, CLOCK);
        var context = context("guards");
        List<RagMessage> messages = List.of(RagMessage.system("sys"),
                RagMessage.user("q", List.of()));

        assertThatThrownBy(() -> gateway.plan(context, messages, 20L, 20, DEADLINE, () -> {
            throw new GenerationWorkFailure("PLAN_DEADLINE_REACHED", false);
        })).isInstanceOfSatisfying(GenerationWorkFailure.class, failure ->
                assertThat(failure.failureCode()).isEqualTo("PLAN_DEADLINE_REACHED"));
        var firstCallId = calls.invocationCallId;
        var first = trace.readCall(firstCallId).orElseThrow();
        assertThat(first.status()).isEqualTo(QaPorts.CallStatus.FAILED);
        assertThat(first.failureCode()).isEqualTo("PLAN_DEADLINE_REACHED");
        assertThat(first.sentAt()).isNull();
        assertThat(first.outputStatus()).isEqualTo(QaPorts.OutputStatus.NONE);
        assertThat(trace.readInputs(firstCallId)).hasSize(2);
        assertThat(provider.streamCalls).isZero();
        assertThat(trace.events).doesNotContain("trace.sent");

        calls.sendGuardFailure = new QaModelCalls.DispatchGuardException("MODEL_SEND_WINDOW_EXPIRED");
        calls.invocationCallId = UUID.randomUUID();
        assertThatThrownBy(() -> gateway.generate(context,
                List.of(RagMessage.user("q", List.of())), 10L, DEADLINE, () -> { },
                ignored -> { }, ignored -> 1L, calls.taskId, calls.itemId))
                .isInstanceOfSatisfying(GenerationWorkFailure.class, failure ->
                        assertThat(failure.failureCode()).isEqualTo("MODEL_SEND_WINDOW_EXPIRED"));
        var second = trace.readCall(calls.invocationCallId).orElseThrow();
        assertThat(second.status()).isEqualTo(QaPorts.CallStatus.FAILED);
        assertThat(second.failureCode()).isEqualTo("MODEL_SEND_WINDOW_EXPIRED");
        assertThat(second.sentAt()).isNull();
        assertThat(second.outputStatus()).isEqualTo(QaPorts.OutputStatus.NONE);
        assertThat(provider.streamCalls).isZero();
    }

    @Test
    void preservesSendWindowFailuresAcrossAllModelStagesBeforeDispatch() {
        var trace = new FakeTrace();
        var calls = new FakeCalls();
        var provider = new FakeProvider(trace.events);
        var gateway = new QaModelCallGateway(provider, calls, settings(), trace,
                new RecordingTransactions(trace), CLOCK);
        var ctx = context("expired");
        var request = new io.github.iy88.project2.qa.QaSessionTitles.Request(
                ctx.sessionId(), ctx.generationId(), ctx.answerVersionId());
        var title = new io.github.iy88.project2.qa.QaSessionTitles.Input(
                request, ctx.actorId(), ctx.questionVersionId(), "问题", "回答");
        var messages = List.of(RagMessage.system("sys"), RagMessage.user("q", List.of()));
        for (Runnable invoke : List.<Runnable>of(
                () -> gateway.rerank(ctx, "q", List.of(new RagPipeline.RerankCandidate("e1", "Title", "Text")),
                        DEADLINE, () -> { }),
                () -> gateway.plan(ctx, messages, 20L, 20, DEADLINE, () -> { }),
                () -> gateway.title(title, () -> { }),
                () -> gateway.generate(ctx, messages, 20L, DEADLINE, () -> { },
                        ignored -> { }, ignored -> 1L, calls.taskId, calls.itemId))) {
            calls.sendGuardFailure = new QaModelCalls.DispatchGuardException("MODEL_SEND_WINDOW_EXPIRED");
            calls.invocationCallId = UUID.randomUUID();
            assertThatThrownBy(invoke::run).isInstanceOfSatisfying(GenerationWorkFailure.class, failure -> {
                assertThat(failure.failureCode()).isEqualTo("MODEL_SEND_WINDOW_EXPIRED");
                assertThat(failure.retryable()).isFalse();
            });
            var recorded = trace.readCall(calls.invocationCallId).orElseThrow();
            assertThat(recorded.failureCode()).isEqualTo("MODEL_SEND_WINDOW_EXPIRED");
            assertThat(recorded.sentAt()).isNull();
        }
        assertThat(provider.streamCalls).isZero();
        assertThat(trace.events).doesNotContain("trace.sent", "provider.rerank");
    }

    @Test
    void deniedBudgetAndValidationFailureCreateNoTraceRecord() {
        var trace = new FakeTrace();
        var transactions = new RecordingTransactions(trace);
        var calls = new FakeCalls();
        var provider = new FakeProvider(trace.events);
        calls.forced = new QaModelCalls.CallResult(UUID.randomUUID(), QaModelCalls.CallState.BUDGET_DENIED,
                ModelUsagePort.Outcome.PREPARED, false, false, null, ModelBudgetPort.Usage.EMPTY,
                null, "MODEL_BUDGET_BUDGET_EXCEEDED", false, null,
                ModelBudgetPort.DenialReason.BUDGET_EXCEEDED);
        var gateway = new QaModelCallGateway(provider, calls, settings(), trace, transactions, CLOCK);
        var context = context("denied");
        assertThatThrownBy(() -> gateway.plan(context,
                List.of(RagMessage.system("sys"), RagMessage.user("q", List.of())),
                20L, 20, DEADLINE, () -> { }))
                .isInstanceOfSatisfying(GenerationWorkFailure.class, failure ->
                        assertThat(failure.failureCode()).isEqualTo("MODEL_BUDGET_BUDGET_EXCEEDED"));
        assertThat(trace.calls).isEmpty();
        assertThat(trace.messagesByCall).isEmpty();
        assertThat(trace.outputs).isEmpty();
        assertThat(provider.streamCalls).isZero();

        calls.forced = null;
        calls.calls.clear();
        assertThatThrownBy(() -> gateway.plan(context,
                List.of(RagMessage.system("sys"), RagMessage.user("q", List.of())),
                0L, 20, DEADLINE, () -> { }))
                .isInstanceOfSatisfying(GenerationWorkFailure.class, failure ->
                        assertThat(failure.failureCode()).isEqualTo("PLAN_INPUT_LIMIT"));
        assertThat(trace.calls).isEmpty();
        assertThat(calls.calls).isEmpty();
    }

    @Test
    void prepareFailureAndCommitUncertaintyAbortBeforeOutbound() {
        var trace = new FakeTrace();
        var transactions = new RecordingTransactions(trace);
        transactions.rollbackWritesOnFailure = true;
        var calls = new FakeCalls();
        var provider = new FakeProvider(trace.events);
        provider.generationReply = new GenerationProvider.GenerationResult("gen", "stop",
                GenerationProvider.Usage.EMPTY, "ok", "");
        var gateway = new QaModelCallGateway(provider, calls, settings(), trace, transactions, CLOCK);
        var context = context("prepare");
        List<RagMessage> messages = List.of(RagMessage.system("sys"),
                RagMessage.user("q", List.of()));
        trace.failOnInputs = true;

        assertThatThrownBy(() -> gateway.plan(context, messages, 20L, 20, DEADLINE, () -> { }))
                .isInstanceOfSatisfying(GenerationWorkFailure.class, failure -> {
                    assertThat(failure.failureCode()).isEqualTo("QA_CALL_TRACE_FAILED");
                    assertThat(failure.retryable()).isFalse();
                });
        assertThat(provider.streamCalls).isZero();
        assertThat(trace.calls).isEmpty();
        assertThat(trace.messagesByCall).isEmpty();

        trace.failOnInputs = false;
        transactions.rollbackWritesOnFailure = false;
        transactions.failAfterPreparedCommit = true;
        calls.invocationCallId = UUID.randomUUID();
        assertThatThrownBy(() -> gateway.plan(context, messages, 20L, 20, DEADLINE, () -> { }))
                .isInstanceOfSatisfying(GenerationWorkFailure.class, failure ->
                        assertThat(failure.failureCode()).isEqualTo("QA_CALL_TRACE_FAILED"));
        assertThat(provider.streamCalls).isZero();
        var committed = trace.readCall(calls.invocationCallId).orElseThrow();
        assertThat(committed.status()).isEqualTo(QaPorts.CallStatus.OUTBOUND_AUTHORIZED);
        assertThat(committed.sentAt()).isNull();
        assertThat(committed.outputStatus()).isEqualTo(QaPorts.OutputStatus.NONE);
        assertThat(trace.events).doesNotContain("trace.sent", "provider.stream");
    }

    @Test
    void unknownDeliveryAndPartialGenerationOutputKeepSentProof() {
        var trace = new FakeTrace();
        var transactions = new RecordingTransactions(trace);
        var calls = new FakeCalls();
        var provider = new FakeProvider(trace.events);
        provider.deltas = List.of(GenerationProvider.GenerationDelta.thinking("思"),
                GenerationProvider.GenerationDelta.content("部分"));
        provider.streamFailure = new GenerationProvider.CallFailure(true, true, false,
                "GENERATION_RESULT_UNKNOWN", null, null, GenerationProvider.Usage.EMPTY, null);
        var gateway = new QaModelCallGateway(provider, calls, settings(), trace, transactions, CLOCK);
        var context = context("unknown");

        assertThatThrownBy(() -> gateway.generate(context,
                List.of(RagMessage.user("q", List.of())), 10L, DEADLINE, () -> { },
                ignored -> { }, ignored -> 1L, calls.taskId, calls.itemId))
                .isInstanceOfSatisfying(GenerationWorkFailure.class, failure -> {
                    assertThat(failure.failureCode()).isEqualTo("GENERATION_RESULT_UNKNOWN");
                    assertThat(failure.retryable()).isFalse();
                });
        var stored = trace.readCall(calls.invocationCallId).orElseThrow();
        assertThat(stored.status()).isEqualTo(QaPorts.CallStatus.UNKNOWN);
        assertThat(stored.sentAt()).isNotNull();
        assertThat(stored.outputMessageId()).isEqualTo(context.answerVersionId());
        assertThat(stored.outputStatus()).isEqualTo(QaPorts.OutputStatus.PARTIAL);
        assertThat(trace.readOutputMessage(calls.invocationCallId)).isEmpty();
        assertThat(provider.streamCalls).isEqualTo(1);
    }

    @Test
    void generationCallbackAndSealFailuresAbortWithPartialBindingWhenOutputWasAccepted() {
        var trace = new FakeTrace();
        var transactions = new RecordingTransactions(trace);
        var calls = new FakeCalls();
        var provider = new FakeProvider(trace.events);
        provider.deltas = List.of(GenerationProvider.GenerationDelta.content("one"),
                GenerationProvider.GenerationDelta.content("two"));
        provider.generationReply = new GenerationProvider.GenerationResult("gen", "stop",
                GenerationProvider.Usage.EMPTY, "onetwo", "");
        var gateway = new QaModelCallGateway(provider, calls, settings(), trace, transactions, CLOCK);
        var context = context("callback");
        List<GenerationProvider.GenerationDelta> forwarded = new ArrayList<>();

        assertThatThrownBy(() -> gateway.generate(context,
                List.of(RagMessage.user("q", List.of())), 10L, DEADLINE, () -> { },
                delta -> {
                    if (forwarded.size() == 1) {
                        throw new IllegalStateException("stream write failed");
                    }
                    forwarded.add(delta);
                }, ignored -> 1L, calls.taskId, calls.itemId))
                .isInstanceOfSatisfying(GenerationWorkFailure.class, failure -> {
                    assertThat(failure.failureCode()).isEqualTo(QaModelStageWorker.STREAM_WRITE_FAILED);
                    assertThat(failure.retryable()).isFalse();
                });
        assertThat(forwarded).hasSize(1);
        var stored = trace.readCall(calls.invocationCallId).orElseThrow();
        assertThat(stored.status()).isEqualTo(QaPorts.CallStatus.UNKNOWN);
        assertThat(stored.sentAt()).isNotNull();
        assertThat(stored.outputMessageId()).isEqualTo(context.answerVersionId());
        assertThat(stored.outputStatus()).isEqualTo(QaPorts.OutputStatus.PARTIAL);
        assertThat(provider.streamCalls).isEqualTo(1);
    }

    @Test
    void emptyGenerationOutputBindsNoOutputMessage() {
        var trace = new FakeTrace();
        var transactions = new RecordingTransactions(trace);
        var calls = new FakeCalls();
        var provider = new FakeProvider(trace.events);
        provider.generationReply = new GenerationProvider.GenerationResult("gen", "stop",
                GenerationProvider.Usage.EMPTY, "", "");
        var gateway = new QaModelCallGateway(provider, calls, settings(), trace, transactions, CLOCK);
        var context = context("empty");

        assertThatThrownBy(() -> gateway.generate(context, List.of(RagMessage.user("q", List.of())),
                10L, DEADLINE, () -> { }, ignored -> { }, ignored -> 0L, calls.taskId, calls.itemId))
                .isInstanceOf(GenerationWorkFailure.class).hasMessage("QA_ANSWER_EMPTY");
        var stored = trace.readCall(calls.invocationCallId).orElseThrow();
        assertThat(stored.status()).isEqualTo(QaPorts.CallStatus.FAILED);
        assertThat(stored.outputMessageId()).isNull();
        assertThat(stored.outputStatus()).isEqualTo(QaPorts.OutputStatus.NONE);
        assertThat(trace.outputs).isEmpty();
        assertThat(trace.events).doesNotContain("trace.output");
    }

    @Test
    void outcomeCommitFailureIsSurfacedAfterProviderSuccess() {
        var trace = new FakeTrace();
        var transactions = new RecordingTransactions(trace);
        var calls = new FakeCalls();
        var provider = new FakeProvider(trace.events);
        provider.generationReply = new GenerationProvider.GenerationResult("gen", "stop",
                GenerationProvider.Usage.EMPTY, "ok", "");
        var gateway = new QaModelCallGateway(provider, calls, settings(), trace, transactions, CLOCK);
        var context = context("outcome");
        trace.failOnOutcome = true;

        assertThatThrownBy(() -> gateway.generate(context,
                List.of(RagMessage.user("q", List.of())), 10L, DEADLINE, () -> { },
                ignored -> { }, ignored -> 1L, calls.taskId, calls.itemId))
                .isInstanceOfSatisfying(GenerationWorkFailure.class, failure ->
                        assertThat(failure.failureCode()).isEqualTo("QA_CALL_TRACE_FAILED"));
        assertThat(provider.streamCalls).isEqualTo(1);
        var stored = trace.readCall(calls.invocationCallId).orElseThrow();
        assertThat(stored.status()).isEqualTo(QaPorts.CallStatus.SENT);
        assertThat(stored.outputStatus()).isEqualTo(QaPorts.OutputStatus.PARTIAL);
        assertThat(stored.outputMessageId()).isEqualTo(context.answerVersionId());
        assertThat(trace.outputBindings()).hasSize(1);
    }

    private static int index(List<String> events, String value) {
        int index = events.indexOf(value);
        assertThat(index).as("event %s in %s", value, events).isGreaterThanOrEqualTo(0);
        return index;
    }

    private static QaGenerationBridgeSettings settings() {
        RagPipeline.ModelLimits limits = new RagPipeline.ModelLimits(32000, 24000, 200);
        return new QaGenerationBridgeSettings("general-model", "rerank-model",
                limits, RagPipeline.Budget.defaults(), "price-v1", 100L,
                new RetrievalOptions(null, false, 0.0), PlanSettings.defaultsFor(limits), limits.inputLimitTokens());
    }

    private record GenerationImages(RagMessage.ImagePart attachment, RagMessage.ImagePart material,
            byte[] attachmentBytes, byte[] materialBytes, UUID attachmentId, UUID attachmentObjectId,
            UUID materialId, UUID materialVersionId, UUID materialFileId, UUID materialObjectId) {
    }

    private static GenerationImages generationImages() {
        UUID attachmentId = UUID.randomUUID();
        UUID attachmentObjectId = UUID.randomUUID();
        UUID materialId = UUID.randomUUID();
        UUID materialVersionId = UUID.randomUUID();
        UUID materialFileId = UUID.randomUUID();
        UUID materialObjectId = UUID.randomUUID();
        byte[] attachmentBytes = "SYNTHETIC_RAW_BYTES_MARKER_9f3a".getBytes(StandardCharsets.UTF_8);
        byte[] materialBytes = "SYNTHETIC_RAW_BYTES_MARKER_7c21".getBytes(StandardCharsets.UTF_8);
        var attachment = new RagMessage.ImagePart(UUID.randomUUID(), attachmentObjectId,
                attachmentId, null, null, null, "image/png", "file=notes.png", attachmentBytes);
        var material = new RagMessage.ImagePart(UUID.randomUUID(), materialObjectId,
                null, materialId, materialVersionId, materialFileId, "image/jpeg", "PAGE/p=2",
                materialBytes);
        return new GenerationImages(attachment, material, attachmentBytes, materialBytes,
                attachmentId, attachmentObjectId, materialId, materialVersionId, materialFileId,
                materialObjectId);
    }

    private static GenerationWorkContext context(String label) {
        return new GenerationWorkContext(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                AccessLevel.STUDENT, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                List.of(QaPorts.MessageRef.user(UUID.randomUUID())), GenerationStage.ACCEPTED, 0,
                1, 1, UUID.randomUUID(), 1L, 0L, NOW, NOW.plusSeconds(120), NOW.plusSeconds(60),
                DEFAULT_OPTIONS);
    }

    private static GenerationWorkContext withContext(GenerationWorkContext context,
            List<QaPorts.MessageRef> orderedContext) {
        return new GenerationWorkContext(context.generationId(), context.sessionId(),
                context.actorId(), context.accessLevel(), context.questionVersionId(),
                context.answerVersionId(), context.requestId(), orderedContext, context.stage(),
                context.stageRevision(), context.dispatchNo(), context.executionEpoch(),
                context.streamAttemptId(), context.streamProducerExecutionEpoch(),
                context.committedBatchNo(), context.acceptedAt(), context.generationDeadline(),
                context.executionDeadline(), context.generationOptions());
    }

    private static final class RecordingTransactions implements TransactionRunner {
        final FakeTrace trace;
        int commits;
        boolean rollbackWritesOnFailure;
        boolean failAfterPreparedCommit;

        RecordingTransactions(FakeTrace trace) {
            this.trace = trace;
        }

        @Override
        public <T> T inTransaction(Supplier<T> work) {
            try {
                T value = work.get();
                commits++;
                trace.events.add("commit");
                if (failAfterPreparedCommit && !trace.messagesById.isEmpty()) {
                    failAfterPreparedCommit = false;
                    throw new IllegalStateException("COMMIT_ACK_LOST");
                }
                return value;
            } catch (RuntimeException failure) {
                if (rollbackWritesOnFailure && !"COMMIT_ACK_LOST".equals(failure.getMessage())) {
                    trace.resetWrites();
                }
                throw failure;
            }
        }
    }

    private static final class FakeTrace implements QaLlmTrace {
        final List<String> events = new ArrayList<>();
        final Map<UUID, QaPorts.LlmCall> calls = new LinkedHashMap<>();
        final Map<UUID, List<QaPorts.LlmCallInput>> inputs = new LinkedHashMap<>();
        final Map<UUID, List<QaPorts.LlmMessage>> messagesByCall = new LinkedHashMap<>();
        final Map<UUID, QaPorts.LlmMessage> messagesById = new LinkedHashMap<>();
        final Map<UUID, QaPorts.LlmMessage> planMessages = new LinkedHashMap<>();
        final Map<UUID, QaPorts.CallOutputBinding> outputs = new LinkedHashMap<>();
        final Map<String, UUID> retryByStage = new LinkedHashMap<>();
        final List<String> retryLookups = new ArrayList<>();
        boolean failOnInputs;
        boolean failOnOutcome;

        @Override
        public void promoteGenerationOutputInTx(UUID answerVersionId) {
            events.add("trace.promote");
        }

        @Override
        public void recordCallInTx(QaPorts.LlmCall call) {
            events.add("trace.call");
            calls.put(call.callId(), call);
        }

        @Override
        public void recordInputsInTx(UUID callId, List<QaPorts.LlmMessage> orderedMessages) {
            events.add("trace.inputs");
            if (failOnInputs) {
                throw new IllegalStateException("trace database unavailable");
            }
            List<QaPorts.LlmCallInput> links = new ArrayList<>();
            List<QaPorts.LlmMessage> list = List.copyOf(orderedMessages);
            for (int index = 0; index < list.size(); index++) {
                QaPorts.LlmMessage message = list.get(index);
                links.add(new QaPorts.LlmCallInput(callId, index, message.messageId()));
                messagesById.putIfAbsent(message.messageId(), message);
            }
            inputs.put(callId, List.copyOf(links));
            messagesByCall.put(callId, list);
        }

        @Override
        public void recordSentInTx(UUID callId, Instant sentAt) {
            events.add("trace.sent");
            replaceCall(callId, QaPorts.CallStatus.SENT, sentAt, null, null, null);
        }

        @Override
        public void recordOutputInTx(QaPorts.CallOutputBinding binding) {
            events.add("trace.output");
            outputs.put(binding.callId(), binding);
            replaceCall(binding.callId(), null, null, binding.outputMessageId(),
                    binding.outputStatus(), null);
        }

        @Override
        public void recordOutcomeInTx(UUID callId, QaPorts.CallStatus status, Instant endedAt,
                String failureCode) {
            if (failOnOutcome) {
                throw new IllegalStateException("outcome commit failed");
            }
            events.add("trace.outcome");
            replaceCall(callId, status, null, null, null, failureCode);
            QaPorts.LlmCall current = calls.get(callId);
            calls.put(callId, new QaPorts.LlmCall(current.callId(), current.answerVersionId(),
                    current.taskId(), current.itemId(), current.purpose(), current.stage(),
                    current.provider(), current.model(), current.pricingVersion(), status,
                    current.outputMessageId(), current.outputStatus(), current.startedAt(),
                    current.sentAt(), endedAt, failureCode));
        }

        private void replaceCall(UUID callId, QaPorts.CallStatus status, Instant sentAt,
                UUID outputMessageId, QaPorts.OutputStatus outputStatus, String failureCode) {
            QaPorts.LlmCall current = calls.get(callId);
            if (current == null) {
                return;
            }
            QaPorts.CallStatus nextStatus = status != null ? status : current.status();
            Instant nextSent = sentAt != null ? sentAt : current.sentAt();
            UUID nextOutput = outputMessageId != null ? outputMessageId : current.outputMessageId();
            QaPorts.OutputStatus nextOutputStatus = outputStatus != null ? outputStatus
                    : current.outputStatus();
            String nextFailure = failureCode != null ? failureCode : current.failureCode();
            calls.put(callId, new QaPorts.LlmCall(current.callId(), current.answerVersionId(),
                    current.taskId(), current.itemId(), current.purpose(), current.stage(),
                    current.provider(), current.model(), current.pricingVersion(), nextStatus,
                    nextOutput, nextOutputStatus, current.startedAt(), nextSent,
                    current.endedAt(), nextFailure));
        }

        @Override
        public void recordAuxiliaryOutputMessageInTx(String stage, UUID messageId, String content, String thinking,
                QaPorts.OutputStatus outputStatus, Instant createdAt) {
            events.add("trace.planMessage");
            QaPorts.LlmMessage message = new QaPorts.LlmMessage(messageId, "ASSISTANT",
                    "PLAN_OUTPUT", null, content, thinking, List.of());
            planMessages.put(messageId, message);
            messagesById.put(messageId, message);
        }

        @Override
        public Optional<UUID> findRetryOfCallId(UUID generationId, String stage) {
            events.add("trace.retryLookup");
            retryLookups.add(generationId + ":" + stage);
            return Optional.ofNullable(retryByStage.get(stage));
        }

        @Override
        public List<QaPorts.LlmCallInput> readInputs(UUID callId) {
            return inputs.getOrDefault(callId, List.of());
        }

        @Override
        public Optional<QaPorts.LlmCall> readCall(UUID callId) {
            return Optional.ofNullable(calls.get(callId));
        }

        @Override
        public List<QaPorts.LlmMessage> readMessages(UUID callId) {
            return messagesByCall.getOrDefault(callId, List.of());
        }

        @Override
        public List<QaPorts.ObjectReference> readReferences(UUID answerVersionId) {
            List<QaPorts.ObjectReference> refs = new ArrayList<>();
            for (Map.Entry<UUID, QaPorts.LlmCall> entry : calls.entrySet()) {
                if (!answerVersionId.equals(entry.getValue().answerVersionId())) {
                    continue;
                }
                for (QaPorts.LlmMessage message : messagesByCall.getOrDefault(entry.getKey(), List.of())) {
                    refs.addAll(message.objectReferences());
                }
            }
            return List.copyOf(refs);
        }

        @Override
        public Optional<QaPorts.LlmMessage> readMessage(UUID messageId) {
            return Optional.ofNullable(messagesById.get(messageId));
        }

        @Override
        public Optional<QaPorts.LlmMessage> readOutputMessage(UUID callId) {
            QaPorts.CallOutputBinding binding = outputs.get(callId);
            if (binding == null) {
                return Optional.empty();
            }
            return Optional.ofNullable(messagesById.get(binding.outputMessageId()));
        }

        List<QaPorts.CallOutputBinding> outputBindings() {
            return List.copyOf(outputs.values());
        }

        void resetWrites() {
            calls.clear();
            inputs.clear();
            messagesByCall.clear();
            messagesById.clear();
            planMessages.clear();
            outputs.clear();
        }

        String describeState() {
            return calls.values() + "|" + messagesByCall.values() + "|" + messagesById.values()
                    + "|" + planMessages.values() + "|" + outputs.values();
        }
    }

    private static final class FakeCalls implements QaModelCalls {
        final List<QaCall> calls = new ArrayList<>();
        final List<ProviderInvocation> invocations = new ArrayList<>();
        UUID invocationCallId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID itemId = UUID.randomUUID();
        CallResult forced;
        ModelUsagePort.Operation forcedOperation;
        RuntimeException sendGuardFailure;
        ProviderReply lastReply;

        @Override
        public CallResult call(QaCall call, ProviderCallback callback) {
            calls.add(call);
            if (forced != null && (forcedOperation == null || call.operation() == forcedOperation)) {
                return forced;
            }
            ProviderReply reply;
            try {
                ProviderInvocation invocation = new ProviderInvocation(invocationCallId, taskId,
                        itemId, call.answerVersionId(), call.provider(), call.model(),
                        call.operation(), call.purpose(), NOW, call.deadline(), () -> {
                            if (sendGuardFailure != null) {
                                throw sendGuardFailure;
                            }
                        });
                invocations.add(invocation);
                reply = callback.invoke(invocation);
            } catch (Exception failure) {
                reply = ProviderReply.unknown("MODEL_PROVIDER_RESULT_UNKNOWN");
            }
            lastReply = reply;
            if (reply.success()) {
                return new CallResult(invocationCallId, CallState.SUCCEEDED,
                        ModelUsagePort.Outcome.SUCCEEDED, true, true, BigDecimal.ZERO,
                        reply.usage(), reply.providerRequestId(), null, false, null, null);
            }
            CallState state = reply.unknownOutcome() ? CallState.UNKNOWN : CallState.FAILED;
            ModelUsagePort.Outcome outcome = reply.unknownOutcome()
                    ? ModelUsagePort.Outcome.UNKNOWN : ModelUsagePort.Outcome.FAILED;
            return new CallResult(invocationCallId, state, outcome, true, true, null,
                    reply.usage(), reply.providerRequestId(), reply.errorCode(), reply.retryable(),
                    null, null);
        }

        @Override
        public CallResult callStreamingTask(QaCall call, ProviderCallback callback) {
            return call(call, callback);
        }

        @Override
        public int recoverExpired() {
            return 0;
        }
    }

    private static final class FakeProvider implements GenerationProvider {
        private final List<String> events;
        RerankRequest rerankRequest;
        RerankResult rerankReply;
        GenerationRequest generationRequest;
        GenerationResult generationReply;
        List<GenerationDelta> deltas = List.of();
        CallFailure streamFailure;
        Runnable onStream = () -> { };
        int streamCalls;

        FakeProvider(List<String> events) {
            this.events = events;
        }

        @Override
        public String provider() {
            return "dashscope";
        }

        @Override
        public ProviderCapabilities capabilities() {
            return new ProviderCapabilities(Set.of("general-model"), Set.of("general-model"));
        }

        @Override
        public GenerationResult stream(GenerationRequest request, Consumer<GenerationDelta> onDelta) {
            streamCalls++;
            events.add("provider.stream");
            generationRequest = request;
            onStream.run();
            for (GenerationDelta delta : deltas) {
                onDelta.accept(delta);
            }
            if (streamFailure != null) {
                throw streamFailure;
            }
            return generationReply;
        }

        @Override
        public RerankResult rerank(RerankRequest request) {
            events.add("provider.rerank");
            rerankRequest = request;
            return rerankReply;
        }
    }
}
