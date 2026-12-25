package io.github.iy88.project2.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversation;
import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversationOutput;
import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversationParam;
import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversationResult;
import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversationTokensDetails;
import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversationUsage;
import com.alibaba.dashscope.common.MultiModalMessage;
import com.alibaba.dashscope.common.Status;
import com.alibaba.dashscope.exception.ApiException;
import com.alibaba.dashscope.exception.NoApiKeyException;
import com.alibaba.dashscope.rerank.TextReRank;
import com.alibaba.dashscope.rerank.TextReRankOutput;
import com.alibaba.dashscope.rerank.TextReRankParam;
import com.alibaba.dashscope.rerank.TextReRankResult;
import com.alibaba.dashscope.rerank.TextReRankUsage;
import com.google.gson.JsonObject;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.CallFailure;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.DeltaKind;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.GenerationDelta;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.GenerationOptions;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.GenerationRequest;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.Image;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.Message;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.ReasoningEffort;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.RerankItem;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.RerankRequest;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.ThinkingOptions;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.Usage;
import io.reactivex.Flowable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class DashScopeGenerationProviderTest {
    private static final String ENDPOINT = "https://dashscope.aliyuncs.com/api/v1";

    @Test
    void validatesEndpointCredentialsAndTimeoutBeforeConstructingClients() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var rerankers = mockConstruction(TextReRank.class)) {
            for (String invalid : List.of("http://dashscope.aliyuncs.com/api/v1", "/api/v1",
                    "https://example.org/api/v1", "https://dashscope.aliyuncs.com/other",
                    "https://user@dashscope.aliyuncs.com/api/v1",
                    "https://dashscope.aliyuncs.com:443/api/v1", ENDPOINT + "?mode=test",
                    ENDPOINT + "#fragment")) {
                assertThrows(IllegalArgumentException.class,
                        () -> new DashScopeGenerationProvider(invalid, "fixture", 5000));
            }
            assertThrows(IllegalArgumentException.class,
                    () -> new DashScopeGenerationProvider(ENDPOINT, " ", 5000));
            assertThrows(IllegalArgumentException.class,
                    () -> new DashScopeGenerationProvider(ENDPOINT, "fixture", 0));
            assertThrows(IllegalArgumentException.class,
                    () -> new DashScopeGenerationProvider(ENDPOINT, "fixture", 600_001));
            assertTrue(conversations.constructed().isEmpty());
            assertTrue(rerankers.constructed().isEmpty());
        }
    }

    @Test
    void streamsThinkingAndTextIndependentlyWithInlineImagesAndReportsFullUsage() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var rerankers = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture-key", 5000);
            assertEquals(1, rerankers.constructed().size());
            var client = conversations.constructed().getFirst();
            var first = chunk("req-1", null, "plan ", null, null);
            var second = chunk("req-1", "Answer", null, null, null);
            var last = chunk("req-1", "!", null, "stop", usage(100, 20, 120, 40, 7, 5));
            when(client.streamCall(any(MultiModalConversationParam.class)))
                    .thenReturn(Flowable.just(first, second, last));
            var request = new GenerationRequest(List.of(
                    Message.system("system prompt"),
                    Message.user("question", List.of(new Image("image/png", new byte[] {1, 2, 3}))),
                    Message.assistant("prior answer"),
                    Message.user("follow up")), "qwen3.8-flash", 512, 0.2, 0.8, true);
            List<GenerationDelta> deltas = new ArrayList<>();
            var result = provider.stream(request, deltas::add);

            assertEquals(List.of(new GenerationDelta(DeltaKind.THINKING, "plan "),
                    new GenerationDelta(DeltaKind.CONTENT, "Answer"),
                    new GenerationDelta(DeltaKind.CONTENT, "!")), deltas);
            assertEquals("dashscope", provider.provider());
            assertEquals("req-1", result.providerRequestId());
            assertEquals("stop", result.finishReason());
            assertEquals("Answer!", result.text());
            assertEquals("Answer!", result.content());
            assertEquals("plan ", result.reasoningSummary());
            assertEquals("plan ", result.thinking());
            assertEquals(new Usage(100L, 20L, 120L, 40L, 7L, 5L), result.usage());
            assertTrue(result.metadata() != null);
            assertEquals("dashscope", result.metadata().provider());
            assertEquals("qwen3.8-flash", result.metadata().model());
            assertEquals(Boolean.TRUE, result.metadata().requestedOptions().enableThinking());
            assertEquals(Boolean.TRUE, result.metadata().appliedOptions().enableThinking());
            assertTrue(result.metadata().elapsedMillis() >= 0);

            var captor = ArgumentCaptor.forClass(MultiModalConversationParam.class);
            verify(client).streamCall(captor.capture());
            var param = captor.getValue();
            assertEquals("qwen3.8-flash", param.getModel());
            assertEquals(512, param.getMaxTokens().intValue());
            assertEquals(Boolean.TRUE, param.getIncrementalOutput());
            assertEquals(0.2f, param.getTemperature(), 0.0001f);
            assertEquals(0.8, param.getTopP(), 0.0001);
            assertEquals(Boolean.TRUE, param.getEnableThinking());
            assertEquals(4, param.getMessages().size());
            var system = (MultiModalMessage) param.getMessages().get(0);
            assertEquals("system", system.getRole());
            assertEquals(List.of(Map.of("text", "system prompt")), system.getContent());
            var user = (MultiModalMessage) param.getMessages().get(1);
            assertEquals("user", user.getRole());
            assertEquals(2, user.getContent().size());
            assertEquals("data:image/png;base64,AQID", user.getContent().get(0).get("image"));
            assertEquals(2621440, user.getContent().get(0).get("max_pixels"));
            assertEquals("question", user.getContent().get(1).get("text"));
            var history = (MultiModalMessage) param.getMessages().get(2);
            assertEquals("assistant", history.getRole());
            assertEquals(List.of(Map.of("text", "prior answer")), history.getContent());
            assertNull(history.getReasoningContent());
            var followUp = (MultiModalMessage) param.getMessages().get(3);
            assertEquals("follow up", followUp.getContent().get(0).get("text"));
        }
    }

    @Test
    void threeTurnsKeepTheExactSdkMessagePrefixForNativeAndMergedUsers() throws Exception {
        for (String model : List.of("qwen3.8-flash", "qwen-vl-max")) {
            try (var conversations = mockConstruction(MultiModalConversation.class);
                    var rerankers = mockConstruction(TextReRank.class)) {
                var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture", 5000);
                var client = conversations.constructed().getFirst();
                assertEquals(1, rerankers.constructed().size());
                var output = chunk("req-prefix", "ok", null, "stop", null);
                when(client.streamCall(any(MultiModalConversationParam.class))).thenReturn(Flowable.just(output));
                var messages = new ArrayList<>(List.of(Message.system("system"),
                        Message.user("origin"), Message.user("attachment"),
                        Message.user("evidence one", List.of(new Image("image/png", new byte[] {1}))),
                        Message.user("first")));
                for (int turn = 1; turn <= 3; turn++) {
                    provider.stream(new GenerationRequest(List.copyOf(messages), model, 512), ignored -> { });
                    messages.add(Message.assistant("answer " + turn));
                    if (turn == 1) {
                        messages.add(Message.user("weakly relevant"));
                    }
                    messages.add(Message.user("next " + turn));
                }
                var captor = ArgumentCaptor.forClass(MultiModalConversationParam.class);
                verify(client, org.mockito.Mockito.times(3)).streamCall(captor.capture());
                List<?> previous = List.of();
                for (var request : captor.getAllValues()) {
                    var current = request.getMessages().stream().map(MultiModalMessage.class::cast)
                            .map(m -> List.of(m.getRole(), m.getContent())).toList();
                    assertEquals(previous, current.subList(0, previous.size()));
                    if (!previous.isEmpty()) {
                        assertEquals("assistant", current.get(previous.size()).getFirst());
                    }
                    previous = current;
                }
            }
        }
    }

    @Test
    void mergesConsecutiveUserMessagesInAdapterWithExplicitBoundary() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var rerankers = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture", 5000);
            assertEquals(1, rerankers.constructed().size());
            var client = conversations.constructed().getFirst();
            var resultChunk = chunk("req-merge", "ok", null, "stop", null);
            when(client.streamCall(any(MultiModalConversationParam.class)))
                    .thenReturn(Flowable.just(resultChunk));
            var request = new GenerationRequest(List.of(
                    Message.system("system prompt"),
                    Message.user("context block", List.of(new Image("image/png", new byte[] {1}))),
                    Message.user("original question", List.of(new Image("image/jpeg", new byte[] {2}))),
                    Message.assistant("history answer"),
                    Message.user("next question")), "qwen-vl-max", 128);

            provider.stream(request, ignored -> { });

            var captor = ArgumentCaptor.forClass(MultiModalConversationParam.class);
            verify(client).streamCall(captor.capture());
            var messages = captor.getValue().getMessages();
            assertEquals(4, messages.size());
            var merged = (MultiModalMessage) messages.get(1);
            assertEquals("user", merged.getRole());
            assertEquals(3, merged.getContent().size());
            assertEquals("data:image/png;base64,AQ==", merged.getContent().get(0).get("image"));
            assertEquals("data:image/jpeg;base64,Ag==", merged.getContent().get(1).get("image"));
            assertEquals("context block" + DashScopeGenerationProvider.USER_MESSAGE_BOUNDARY
                    + "original question", merged.getContent().get(2).get("text"));
            assertEquals("assistant", ((MultiModalMessage) messages.get(2)).getRole());
            assertEquals("next question",
                    ((MultiModalMessage) messages.get(3)).getContent().get(0).get("text"));
        }
    }

    @Test
    void refusesUnverifiedThinkingOptionsWithoutAnSdkCall() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var rerankers = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture", 5000);
            assertEquals(1, rerankers.constructed().size());
            var client = conversations.constructed().getFirst();
            var options = new GenerationOptions(64, null, null,
                    new ThinkingOptions(true, ReasoningEffort.MEDIUM));
            var request = new GenerationRequest(List.of(Message.user("hi")), "qwen-vl-max", options);

            var failure = assertThrows(CallFailure.class, () -> provider.stream(request, ignored -> { }));

            assertEquals("MODEL_THINKING_UNSUPPORTED", failure.errorCode());
            assertFalse(failure.sent());
            assertFalse(failure.retryable());
            verifyNoInteractions(client);
            assertTrue(provider.capabilities().supportsEnableThinking("qwen3.8-flash"));
            assertFalse(provider.capabilities().supportsEnableThinking("qwen-vl-max"));
            assertTrue(provider.capabilities().supportsReasoningEffort("qwen3.8-flash"));
            assertFalse(provider.capabilities().supportsReasoningEffort("qwen-vl-max"));
        }
    }

    @Test
    void preservesUnknownAndPartialUsageFields() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var rerankers = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture", 5000);
            assertEquals(1, rerankers.constructed().size());
            var client = conversations.constructed().getFirst();
            var partial = new MultiModalConversationUsage();
            partial.setInputTokens(30);
            var partialChunk = chunk("req-partial", "ok", null, "stop", partial);
            when(client.streamCall(any(MultiModalConversationParam.class)))
                    .thenReturn(Flowable.just(partialChunk));

            var result = provider.stream(request(), ignored -> { });

            assertEquals(new Usage(30L, null, null, null, null, null), result.usage());
            assertTrue(result.usage().hasReportedUsage());
            assertNull(result.usage().outputTokens());
            assertNull(result.usage().totalTokens());
            assertNull(result.usage().cacheHitInputTokens());
        }
    }

    @Test
    @org.junit.jupiter.api.Timeout(10)
    void silentAndStalledSdkStreamsAreIndeterminateAndNeverRetried() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var rerankers = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture", 5000, 1000, 500, 150);
            assertEquals(1, rerankers.constructed().size());
            var client = conversations.constructed().getFirst();
            var empty = Flowable.<MultiModalConversationResult>never();
            var partial = Flowable.just(chunk("req-stall", "partial", null, null, null)).concatWith(empty);
            when(client.streamCall(any(MultiModalConversationParam.class))).thenReturn(empty).thenReturn(partial);

            for (String expected : List.of("GENERATION_FIRST_RESPONSE_TIMEOUT", "GENERATION_IDLE_TIMEOUT")) {
                var failure = assertThrows(CallFailure.class, () -> provider.stream(request(), ignored -> { }));
                assertEquals(expected, failure.errorCode());
                assertTrue(failure.sent());
                assertTrue(failure.unknownOutcome());
                assertFalse(failure.retryable());
            }
        }
    }

    @Test
    void keepsMissingUsageUnknownAndRejectsIncompleteStreams() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var rerankers = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture", 5000);
            assertEquals(1, rerankers.constructed().size());
            var client = conversations.constructed().getFirst();
            var complete = Flowable.just(chunk("req-no-usage", "ok", null, "stop", null));
            var incomplete = Flowable.just(chunk("req-incomplete", "partial", null, null, null));
            when(client.streamCall(any(MultiModalConversationParam.class)))
                    .thenReturn(complete)
                    .thenReturn(incomplete);

            var result = provider.stream(request(), ignored -> { });
            assertEquals(Usage.EMPTY, result.usage());
            assertFalse(result.usage().hasReportedUsage());
            assertEquals("stop", result.finishReason());

            var missing = assertThrows(CallFailure.class, () -> provider.stream(request(), ignored -> { }));
            assertEquals("GENERATION_RESPONSE_INVALID", missing.errorCode());
            assertTrue(missing.sent());
            assertFalse(missing.unknownOutcome());
            assertFalse(missing.retryable());
            assertEquals("req-incomplete", missing.providerRequestId());
        }
    }

    @Test
    void mapsProviderFailuresAndPreservesReportedRequestMetadata() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var rerankers = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture", 5000);
            assertEquals(1, rerankers.constructed().size());
            var client = conversations.constructed().getFirst();
            var throttledUsage = new JsonObject();
            throttledUsage.addProperty("input_tokens", 30);
            throttledUsage.addProperty("output_tokens", 5);
            throttledUsage.addProperty("total_tokens", 35);
            throttledUsage.addProperty("image_tokens", 4);
            var auth = Status.builder().statusCode(401).code("InvalidApiKey")
                    .message("secret auth detail").requestId("req-auth").build();
            var throttled = Status.builder().statusCode(429).code("Throttling.RateQuota")
                    .message("secret quota detail").requestId("req-rate")
                    .usage(throttledUsage).build();
            var unavailable = Status.builder().statusCode(503).code("ServiceUnavailable")
                    .message("down").requestId("req-down").build();
            var bad = Status.builder().statusCode(400).code("InvalidParameter")
                    .message("provider secret detail").requestId("req-bad").build();
            when(client.streamCall(any(MultiModalConversationParam.class)))
                    .thenThrow(new ApiException(auth))
                    .thenThrow(new ApiException(throttled))
                    .thenThrow(new ApiException(unavailable))
                    .thenThrow(new ApiException(bad))
                    .thenThrow(new ApiException((Status) null))
                    .thenThrow(new NoApiKeyException());

            var authFailure = assertThrows(CallFailure.class,
                    () -> provider.stream(request(), ignored -> { }));
            assertEquals("GENERATION_AUTHENTICATION", authFailure.errorCode());
            assertTrue(authFailure.sent());
            assertFalse(authFailure.unknownOutcome());
            assertFalse(authFailure.retryable());
            assertEquals("req-auth", authFailure.providerRequestId());
            assertEquals(401, authFailure.httpStatusCode().intValue());
            assertFalse(authFailure.getMessage().contains("secret auth detail"));

            var rateFailure = assertThrows(CallFailure.class,
                    () -> provider.stream(request(), ignored -> { }));
            assertEquals("GENERATION_RATE_LIMITED", rateFailure.errorCode());
            assertTrue(rateFailure.retryable());
            assertTrue(rateFailure.sent());
            assertFalse(rateFailure.unknownOutcome());
            assertEquals("req-rate", rateFailure.providerRequestId());
            assertEquals(429, rateFailure.httpStatusCode().intValue());
            assertEquals(new Usage(30L, 5L, 35L, null, 4L, null), rateFailure.usage());

            var downFailure = assertThrows(CallFailure.class,
                    () -> provider.stream(request(), ignored -> { }));
            assertEquals("GENERATION_UNAVAILABLE", downFailure.errorCode());
            assertTrue(downFailure.retryable());
            assertEquals(503, downFailure.httpStatusCode().intValue());

            var badFailure = assertThrows(CallFailure.class,
                    () -> provider.stream(request(), ignored -> { }));
            assertEquals("GENERATION_PROVIDER_INVALIDPARAMETER", badFailure.errorCode());
            assertFalse(badFailure.retryable());
            assertEquals(400, badFailure.httpStatusCode().intValue());
            assertFalse(badFailure.getMessage().contains("provider secret detail"));

            var unknown = assertThrows(CallFailure.class,
                    () -> provider.stream(request(), ignored -> { }));
            assertEquals("GENERATION_RESULT_UNKNOWN", unknown.errorCode());
            assertTrue(unknown.sent());
            assertTrue(unknown.unknownOutcome());
            assertFalse(unknown.retryable());

            var missingKey = assertThrows(CallFailure.class,
                    () -> provider.stream(request(), ignored -> { }));
            assertEquals("GENERATION_AUTHENTICATION", missingKey.errorCode());
            assertFalse(missingKey.sent());
            assertFalse(missingKey.unknownOutcome());
            assertFalse(missingKey.retryable());
        }
    }

    @Test
    void failsMidStreamAfterDeliveringEarlierDeltasAndReportsUsage() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var rerankers = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture", 5000);
            assertEquals(1, rerankers.constructed().size());
            var client = conversations.constructed().getFirst();
            var partial = chunk("req-mid", "visible", null, null, null);
            var failure = mock(MultiModalConversationResult.class);
            when(failure.getRequestId()).thenReturn("req-mid");
            when(failure.getStatusCode()).thenReturn(429);
            when(failure.getCode()).thenReturn("Throttling");
            when(failure.getUsage()).thenReturn(usage(50, 10, 60, 0, 0, 0));
            when(client.streamCall(any(MultiModalConversationParam.class)))
                    .thenReturn(Flowable.just(partial, failure));
            List<GenerationDelta> deltas = new ArrayList<>();

            var thrown = assertThrows(CallFailure.class, () -> provider.stream(request(), deltas::add));
            assertEquals(List.of(new GenerationDelta(DeltaKind.CONTENT, "visible")), deltas);
            assertEquals("GENERATION_RATE_LIMITED", thrown.errorCode());
            assertTrue(thrown.retryable());
            assertEquals(new Usage(50L, 10L, 60L, 0L, 0L, 0L), thrown.usage());
            assertEquals("req-mid", thrown.providerRequestId());
            assertEquals(429, thrown.httpStatusCode().intValue());
        }
    }

    @Test
    void deliversThinkingBeforeContentForMixedFrameAndHandlesEmptyAndUsageOnlyFrames()
            throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var _ = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture", 5000);
            var client = conversations.constructed().getFirst();
            var mixed = chunk("req-mixed", "Answer", "plan ", null, null);
            var empty = emptyFrame("req-mixed");
            var usageOnly = usageFrame("req-mixed", usage(10, 5, 15, 0, 0, 0));
            var completion = chunk("req-mixed", "!", null, "stop", null);
            var lateUsage = usageFrame("req-mixed", usage(10, 5, 15, 0, 0, 0));
            when(client.streamCall(any(MultiModalConversationParam.class)))
                    .thenReturn(Flowable.just(mixed, empty, usageOnly, completion, lateUsage));
            List<GenerationDelta> deltas = new ArrayList<>();
            var request = new GenerationRequest(List.of(Message.user("hi")), "qwen3.8-flash",
                    64, null, null, true);

            var result = provider.stream(request, deltas::add);

            assertEquals(List.of(new GenerationDelta(DeltaKind.THINKING, "plan "),
                    new GenerationDelta(DeltaKind.CONTENT, "Answer"),
                    new GenerationDelta(DeltaKind.CONTENT, "!")), deltas);
            assertEquals("Answer!", result.content());
            assertEquals("plan ", result.thinking());
            assertEquals("stop", result.finishReason());
            assertEquals(new Usage(10L, 5L, 15L, 0L, 0L, 0L), result.usage());
        }
    }

    @Test
    void reconcilesNonIncrementalReceiptsWithoutDuplicateAppends() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var _ = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture", 5000);
            var client = conversations.constructed().getFirst();
            var first = chunk("req-cumulative", "A", "T", null, null);
            var second = chunk("req-cumulative", "AB", "T plan", null, null);
            var repeated = chunk("req-cumulative", "AB", "T plan", null, null);
            var last = chunk("req-cumulative", "ABC", "T plan done", "stop", null);
            when(client.streamCall(any(MultiModalConversationParam.class)))
                    .thenReturn(Flowable.just(first, second, repeated, last));
            List<GenerationDelta> deltas = new ArrayList<>();
            var request = new GenerationRequest(List.of(Message.user("hi")), "qwen3.8-flash",
                    64, null, null, true);

            var result = provider.stream(request, deltas::add);

            assertEquals(List.of(new GenerationDelta(DeltaKind.THINKING, "T"),
                    new GenerationDelta(DeltaKind.CONTENT, "A"),
                    new GenerationDelta(DeltaKind.THINKING, " plan"),
                    new GenerationDelta(DeltaKind.CONTENT, "B"),
                    new GenerationDelta(DeltaKind.THINKING, " done"),
                    new GenerationDelta(DeltaKind.CONTENT, "C")), deltas);
            assertEquals("ABC", result.content());
            assertEquals("T plan done", result.thinking());
        }
    }

    @Test
    void ignoresDuplicateFullReceiptOnFinalIncrementalFrame() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var _ = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture", 5000);
            var client = conversations.constructed().getFirst();
            var first = chunk("req-final", "Hello", "why", null, null);
            var last = chunk("req-final", "Hello", "why", "stop", null);
            when(client.streamCall(any(MultiModalConversationParam.class)))
                    .thenReturn(Flowable.just(first, last));
            List<GenerationDelta> deltas = new ArrayList<>();
            var request = new GenerationRequest(List.of(Message.user("hi")), "qwen3.8-flash",
                    64, null, null, true);

            var result = provider.stream(request, deltas::add);

            assertEquals(List.of(new GenerationDelta(DeltaKind.THINKING, "why"),
                    new GenerationDelta(DeltaKind.CONTENT, "Hello")), deltas);
            assertEquals("Hello", result.content());
            assertEquals("why", result.thinking());
        }
    }

    @Test
    void suppressesThinkingWhenExplicitlyDisabled() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var _ = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture", 5000);
            var client = conversations.constructed().getFirst();
            var frame = chunk("req-off", "Visible", "hidden", "stop", null);
            when(client.streamCall(any(MultiModalConversationParam.class)))
                    .thenReturn(Flowable.just(frame));
            List<GenerationDelta> deltas = new ArrayList<>();
            var request = new GenerationRequest(List.of(Message.user("hi")), "qwen3.8-flash",
                    64, null, null, false);

            var result = provider.stream(request, deltas::add);

            assertEquals(List.of(new GenerationDelta(DeltaKind.CONTENT, "Visible")), deltas);
            assertEquals("Visible", result.content());
            assertNull(result.thinking());
            assertEquals("", result.reasoningSummary());
            var captor = ArgumentCaptor.forClass(MultiModalConversationParam.class);
            verify(client).streamCall(captor.capture());
            assertEquals(Boolean.FALSE, captor.getValue().getEnableThinking());
        }
    }

    @Test
    void replaysExactCharactersAcrossFramesForThinkingAndContent() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var _ = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture", 5000);
            var client = conversations.constructed().getFirst();
            var frames = List.of(
                    chunk("req-replay", "Line 1\r", "先想\r\n", null, null),
                    chunk("req-replay", "\nLine 2  \n\n", null, null, null),
                    chunk("req-replay", "e", "再", null, null),
                    chunk("req-replay", "\u0301", "\u0301", null, null),
                    chunk("req-replay", "\uD83E\uDDD1\u200D\uD83D\uDCBB\n```md\r\n", "想 ",
                            null, null),
                    chunk("req-replay", "```\r\n[ci", "\uD83D\uDE00", null, null),
                    chunk("req-replay", "te:1]\n", null, "stop", null));
            when(client.streamCall(any(MultiModalConversationParam.class)))
                    .thenReturn(Flowable.fromIterable(frames));
            List<GenerationDelta> deltas = new ArrayList<>();
            var request = new GenerationRequest(List.of(Message.user("hi")), "qwen3.8-flash",
                    64, null, null, true);

            var result = provider.stream(request, deltas::add);

            assertEquals(List.of(
                    new GenerationDelta(DeltaKind.THINKING, "先想\r\n"),
                    new GenerationDelta(DeltaKind.CONTENT, "Line 1\r"),
                    new GenerationDelta(DeltaKind.CONTENT, "\nLine 2  \n\n"),
                    new GenerationDelta(DeltaKind.THINKING, "再"),
                    new GenerationDelta(DeltaKind.CONTENT, "e"),
                    new GenerationDelta(DeltaKind.THINKING, "\u0301"),
                    new GenerationDelta(DeltaKind.CONTENT, "\u0301"),
                    new GenerationDelta(DeltaKind.THINKING, "想 "),
                    new GenerationDelta(DeltaKind.CONTENT,
                            "\uD83E\uDDD1\u200D\uD83D\uDCBB\n```md\r\n"),
                    new GenerationDelta(DeltaKind.THINKING, "\uD83D\uDE00"),
                    new GenerationDelta(DeltaKind.CONTENT, "```\r\n[ci"),
                    new GenerationDelta(DeltaKind.CONTENT, "te:1]\n")), deltas);
            assertEquals("Line 1\r\nLine 2  \n\ne\u0301\uD83E\uDDD1\u200D\uD83D\uDCBB"
                    + "\n```md\r\n```\r\n[cite:1]\n", result.content());
            assertEquals("先想\r\n再\u0301想 \uD83D\uDE00", result.thinking());
        }
    }

    @Test
    void acceptsOnlyWhitelistedResponseFields() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var _ = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture", 5000);
            var client = conversations.constructed().getFirst();
            var parts = new ArrayList<Map<String, Object>>();
            parts.add(null);
            var mixed = new LinkedHashMap<String, Object>();
            mixed.put("image", "data:image/png;base64,AAAA");
            mixed.put("text", "Allowed");
            mixed.put("audio", "secret");
            parts.add(mixed);
            parts.add(Map.<String, Object>of("image", "data:image/png;base64,BBBB"));
            parts.add(Map.<String, Object>of("text", 42));
            var trailing = new LinkedHashMap<String, Object>();
            trailing.put("text", "  ");
            trailing.put("video", "ignored");
            parts.add(trailing);
            var frame = chunkWithParts("req-fields", "Reason\r\n", "stop", null, parts);
            when(client.streamCall(any(MultiModalConversationParam.class)))
                    .thenReturn(Flowable.just(frame));
            List<GenerationDelta> deltas = new ArrayList<>();
            var request = new GenerationRequest(List.of(Message.user("hi")), "qwen3.8-flash",
                    64, null, null, true);

            var result = provider.stream(request, deltas::add);

            assertEquals(List.of(new GenerationDelta(DeltaKind.THINKING, "Reason\r\n"),
                    new GenerationDelta(DeltaKind.CONTENT, "Allowed"),
                    new GenerationDelta(DeltaKind.CONTENT, "  ")), deltas);
            assertEquals("Allowed  ", result.content());
            assertEquals("Reason\r\n", result.thinking());
            assertFalse(result.content().contains("data:"));
            assertFalse(result.thinking().contains("secret"));
        }
    }

    @Test
    void returnsEmptyContentAndNullThinkingForCompletedEmptyResponse() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var _ = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture", 5000);
            var client = conversations.constructed().getFirst();
            var frame = chunk("req-empty", null, null, "stop", usage(4, 0, 4, 0, 0, 0));
            when(client.streamCall(any(MultiModalConversationParam.class)))
                    .thenReturn(Flowable.just(frame));
            List<GenerationDelta> deltas = new ArrayList<>();

            var result = provider.stream(request(), deltas::add);

            assertTrue(deltas.isEmpty());
            assertEquals("", result.content());
            assertEquals("", result.text());
            assertNull(result.thinking());
            assertEquals("", result.reasoningSummary());
            assertEquals(new Usage(4L, 0L, 4L, 0L, 0L, 0L), result.usage());
        }
    }

    @Test
    void failsMidStreamAfterDeliveringThinkingAndContentPrefixes() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var _ = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture", 5000);
            var client = conversations.constructed().getFirst();
            var prefix = chunk("req-prefix", "half\r\nline", "think\r\n", null,
                    usage(20, 2, 22, 0, 0, 1));
            var failure = mock(MultiModalConversationResult.class);
            when(failure.getRequestId()).thenReturn("req-prefix");
            when(failure.getStatusCode()).thenReturn(503);
            when(failure.getCode()).thenReturn("ServiceUnavailable");
            when(failure.getUsage()).thenReturn(usage(20, 3, 23, 0, 0, 1));
            when(client.streamCall(any(MultiModalConversationParam.class)))
                    .thenReturn(Flowable.just(prefix, failure));
            List<GenerationDelta> deltas = new ArrayList<>();
            var request = new GenerationRequest(List.of(Message.user("hi")), "qwen3.8-flash",
                    64, null, null, true);

            var thrown = assertThrows(CallFailure.class, () -> provider.stream(request, deltas::add));

            assertEquals(List.of(new GenerationDelta(DeltaKind.THINKING, "think\r\n"),
                    new GenerationDelta(DeltaKind.CONTENT, "half\r\nline")), deltas);
            assertEquals("GENERATION_UNAVAILABLE", thrown.errorCode());
            assertTrue(thrown.retryable());
            assertTrue(thrown.sent());
            assertFalse(thrown.unknownOutcome());
            assertEquals(new Usage(20L, 3L, 23L, 0L, 0L, 1L), thrown.usage());
            assertEquals("req-prefix", thrown.providerRequestId());
        }
    }

    @Test
    void propagatesCallbackFailureWithoutReclassification() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var _ = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture", 5000);
            var client = conversations.constructed().getFirst();
            var first = chunk("req-cb", "A", null, null, null);
            var second = chunk("req-cb", "B", null, "stop", null);
            when(client.streamCall(any(MultiModalConversationParam.class)))
                    .thenReturn(Flowable.just(first, second));
            var boom = new IllegalStateException("consumer stopped");
            var calls = new AtomicInteger();

            var thrown = assertThrows(IllegalStateException.class,
                    () -> provider.stream(request(), delta -> {
                        calls.incrementAndGet();
                        throw boom;
                    }));

            assertSame(boom, thrown);
            assertEquals(1, calls.get());
        }
    }

    @Test
    void classifiesMissingStatusAndNullStreamAsUnknownOutcome() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var _ = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture", 5000);
            var client = conversations.constructed().getFirst();
            var missingStatus = Status.builder().requestId("req-null-status").build();
            when(client.streamCall(any(MultiModalConversationParam.class)))
                    .thenThrow(new ApiException(missingStatus))
                    .thenReturn(null);

            var unknownStatus = assertThrows(CallFailure.class,
                    () -> provider.stream(request(), ignored -> { }));
            var nullStream = assertThrows(CallFailure.class,
                    () -> provider.stream(request(), ignored -> { }));

            assertEquals("GENERATION_RESULT_UNKNOWN", unknownStatus.errorCode());
            assertTrue(unknownStatus.sent());
            assertTrue(unknownStatus.unknownOutcome());
            assertFalse(unknownStatus.retryable());
            assertEquals("req-null-status", unknownStatus.providerRequestId());
            assertEquals("GENERATION_RESULT_UNKNOWN", nullStream.errorCode());
            assertTrue(nullStream.sent());
            assertTrue(nullStream.unknownOutcome());
            assertFalse(nullStream.retryable());
        }
    }

    @Test
    void aggregatesTerminalUsageSnapshotsWithoutDerivingFromOutputLength() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var _ = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture", 5000);
            var client = conversations.constructed().getFirst();
            var partial = new MultiModalConversationUsage();
            partial.setInputTokens(30);
            var partialDetails = new MultiModalConversationTokensDetails();
            partialDetails.setCachedTokens(4);
            partialDetails.setImageTokens(2);
            partial.setPromptTokensDetails(partialDetails);
            var frames = List.of(
                    chunk("req-usage", "0123456789", "thinking-longer-than-output-tokens",
                            null, null),
                    usageFrame("req-usage", partial),
                    chunk("req-usage", null, null, "stop", usage(30, 8, 38, 4, 2, 3)),
                    usageFrame("req-usage", usage(30, 8, 38, 4, 2, 3)));
            when(client.streamCall(any(MultiModalConversationParam.class)))
                    .thenReturn(Flowable.fromIterable(frames));
            List<GenerationDelta> deltas = new ArrayList<>();
            var request = new GenerationRequest(List.of(Message.user("hi")), "qwen3.8-flash",
                    64, null, null, true);

            var result = provider.stream(request, deltas::add);

            assertEquals("0123456789", result.content());
            assertEquals("thinking-longer-than-output-tokens", result.thinking());
            assertEquals(new Usage(30L, 8L, 38L, 4L, 2L, 3L), result.usage());
            assertNotNull(result.metadata());
        }
    }

    @Test
    void mergesPartialUsageAcrossFramesAndKeepsMissingFieldsNull() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var _ = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture", 5000);
            var client = conversations.constructed().getFirst();
            var partial = new MultiModalConversationUsage();
            partial.setInputTokens(30);
            var details = new MultiModalConversationTokensDetails();
            details.setCachedTokens(4);
            details.setImageTokens(2);
            partial.setPromptTokensDetails(details);
            var tail = new MultiModalConversationUsage();
            tail.setOutputTokens(5);
            tail.setTotalTokens(35);
            var outputDetails = new MultiModalConversationTokensDetails();
            outputDetails.setReasoningTokens(3);
            tail.setOutputTokensDetails(outputDetails);
            var partialFrame = usageFrame("req-merge-usage", partial);
            var tailFrame = chunk("req-merge-usage", "ok", null, "stop", tail);
            when(client.streamCall(any(MultiModalConversationParam.class)))
                    .thenReturn(Flowable.just(partialFrame, tailFrame));

            var result = provider.stream(request(), ignored -> { });

            assertEquals(new Usage(30L, 5L, 35L, 4L, 2L, 3L), result.usage());
            assertEquals("ok", result.content());
        }
    }

    @Test
    void inconsistentReasoningCannotCorruptTheAnswerOrItsReportedTotal() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var _ = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture", 5000);
            var client = conversations.constructed().getFirst();
            var last = chunk("req-inconsistent", "answer", null, "stop", usage(30, 5, 35, 4, 2, 6));
            when(client.streamCall(any(MultiModalConversationParam.class))).thenReturn(Flowable.just(last));
            var result = provider.stream(request(), ignored -> { });
            assertEquals("answer", result.content());
            assertEquals(new Usage(30L, 5L, 35L, 4L, 2L, null), result.usage());
        }
    }

    @Test
    void treatsStreamTransportErrorsAsUnknownOutcome() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var rerankers = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture", 5000);
            assertEquals(1, rerankers.constructed().size());
            var client = conversations.constructed().getFirst();
            when(client.streamCall(any(MultiModalConversationParam.class)))
                    .thenReturn(Flowable.<MultiModalConversationResult>error(
                            new IllegalStateException("socket closed")));

            var failure = assertThrows(CallFailure.class, () -> provider.stream(request(), ignored -> { }));
            assertEquals("GENERATION_RESULT_UNKNOWN", failure.errorCode());
            assertTrue(failure.sent());
            assertTrue(failure.unknownOutcome());
            assertFalse(failure.retryable());
            assertFalse(failure.getMessage().contains("socket closed"));
        }
    }

    @Test
    void reranksDocumentsAndMapsTotalTokensAsInputUsage() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var rerankers = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture-key", 5000);
            assertEquals(1, conversations.constructed().size());
            var client = rerankers.constructed().getFirst();
            var output = new TextReRankOutput();
            var first = new TextReRankOutput.Result();
            first.setIndex(1);
            first.setRelevanceScore(0.9);
            var second = new TextReRankOutput.Result();
            second.setIndex(0);
            second.setRelevanceScore(0.2);
            output.setResults(List.of(first, second));
            var usage = new TextReRankUsage();
            usage.setTotalTokens(321);
            var result = mock(TextReRankResult.class);
            when(result.getRequestId()).thenReturn("req-rerank");
            when(result.getUsage()).thenReturn(usage);
            when(result.getOutput()).thenReturn(output);
            when(client.call(any(TextReRankParam.class))).thenReturn(result);

            var reranked = provider.rerank(new RerankRequest("gte-rerank-v2", "query text",
                    List.of("doc a", "doc b"), 2, true, "focus"));
            assertEquals("req-rerank", reranked.providerRequestId());
            assertEquals(List.of(new RerankItem(1, 0.9), new RerankItem(0, 0.2)), reranked.items());
            assertEquals(new Usage(321L, null, 321L, null, null, null), reranked.usage());

            var captor = ArgumentCaptor.forClass(TextReRankParam.class);
            verify(client).call(captor.capture());
            var param = captor.getValue();
            assertEquals("gte-rerank-v2", param.getModel());
            assertEquals("query text", param.getQuery());
            assertEquals(List.of("doc a", "doc b"), param.getDocuments());
            assertEquals(2, param.getTopN().intValue());
            assertEquals(Boolean.TRUE, param.getReturnDocuments());
            assertEquals("focus", param.getInstruct());
        }
    }

    @Test
    void mapsRerankFailures() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var rerankers = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture", 5000);
            assertEquals(1, conversations.constructed().size());
            var client = rerankers.constructed().getFirst();
            var request = new RerankRequest("gte-rerank-v2", "query", List.of("a", "b"), 1);
            when(client.call(any(TextReRankParam.class)))
                    .thenThrow(new ApiException(Status.builder().statusCode(429).code("Throttling")
                            .requestId("req-rerank-rate").build()))
                    .thenThrow(new NoApiKeyException())
                    .thenThrow(new IllegalStateException("socket closed"));

            var rate = assertThrows(CallFailure.class, () -> provider.rerank(request));
            assertEquals("RERANK_RATE_LIMITED", rate.errorCode());
            assertTrue(rate.retryable());
            assertTrue(rate.sent());
            assertEquals("req-rerank-rate", rate.providerRequestId());

            var auth = assertThrows(CallFailure.class, () -> provider.rerank(request));
            assertEquals("RERANK_AUTHENTICATION", auth.errorCode());
            assertFalse(auth.sent());
            assertFalse(auth.retryable());

            var unknown = assertThrows(CallFailure.class, () -> provider.rerank(request));
            assertEquals("RERANK_RESULT_UNKNOWN", unknown.errorCode());
            assertTrue(unknown.sent());
            assertTrue(unknown.unknownOutcome());
            assertFalse(unknown.retryable());
            assertFalse(unknown.getMessage().contains("socket closed"));
        }
    }

    @Test
    void rejectsMalformedRerankResponses() throws Exception {
        try (var conversations = mockConstruction(MultiModalConversation.class);
                var rerankers = mockConstruction(TextReRank.class)) {
            var provider = new DashScopeGenerationProvider(ENDPOINT, "fixture", 5000);
            assertEquals(1, conversations.constructed().size());
            var client = rerankers.constructed().getFirst();
            var request = new RerankRequest("gte-rerank-v2", "query", List.of("a", "b"), 1);
            var output = new TextReRankOutput();
            var first = new TextReRankOutput.Result();
            first.setIndex(0);
            first.setRelevanceScore(0.5);
            var second = new TextReRankOutput.Result();
            second.setIndex(0);
            second.setRelevanceScore(0.4);
            output.setResults(List.of(first, second));
            var usage = new TextReRankUsage();
            usage.setTotalTokens(12);
            var result = mock(TextReRankResult.class);
            when(result.getRequestId()).thenReturn("req-bad-rerank");
            when(result.getUsage()).thenReturn(usage);
            when(result.getOutput()).thenReturn(output);
            when(client.call(any(TextReRankParam.class))).thenReturn(result);

            var invalid = assertThrows(CallFailure.class, () -> provider.rerank(request));
            assertEquals("RERANK_RESPONSE_INVALID", invalid.errorCode());
            assertTrue(invalid.sent());
            assertFalse(invalid.unknownOutcome());
            assertFalse(invalid.retryable());
            assertEquals("req-bad-rerank", invalid.providerRequestId());
            assertEquals(new Usage(12L, null, 12L, null, null, null), invalid.usage());
        }
    }

    private static GenerationRequest request() {
        return new GenerationRequest(List.of(Message.user("hi")), "qwen-vl-max", 64);
    }

    private static MultiModalConversationResult emptyFrame(String requestId) {
        var frame = mock(MultiModalConversationResult.class);
        if (requestId != null) {
            when(frame.getRequestId()).thenReturn(requestId);
        }
        return frame;
    }

    private static MultiModalConversationResult usageFrame(String requestId,
            MultiModalConversationUsage usage) {
        var frame = mock(MultiModalConversationResult.class);
        if (requestId != null) {
            when(frame.getRequestId()).thenReturn(requestId);
        }
        when(frame.getUsage()).thenReturn(usage);
        return frame;
    }

    private static MultiModalConversationResult chunkWithParts(String requestId, String reasoning,
            String finishReason, MultiModalConversationUsage usage,
            List<Map<String, Object>> parts) {
        var message = new MultiModalMessage();
        message.setRole("assistant");
        message.setContent(parts);
        message.setReasoningContent(reasoning);
        message.setAnnotations(List.of(Map.of("secret", "annotation")));
        var choice = new MultiModalConversationOutput.Choice();
        choice.setMessage(message);
        choice.setFinishReason(finishReason);
        var output = new MultiModalConversationOutput();
        output.setChoices(List.of(choice));
        var chunk = mock(MultiModalConversationResult.class);
        if (requestId != null) {
            when(chunk.getRequestId()).thenReturn(requestId);
        }
        when(chunk.getOutput()).thenReturn(output);
        if (usage != null) {
            when(chunk.getUsage()).thenReturn(usage);
        }
        return chunk;
    }

    private static MultiModalConversationResult chunk(String requestId, String text, String reasoning,
            String finishReason, MultiModalConversationUsage usage) {
        var message = new MultiModalMessage();
        message.setRole("assistant");
        message.setContent(text == null ? List.of() : List.of(Map.of("text", text)));
        message.setReasoningContent(reasoning);
        var choice = new MultiModalConversationOutput.Choice();
        choice.setMessage(message);
        choice.setFinishReason(finishReason);
        var output = new MultiModalConversationOutput();
        output.setChoices(List.of(choice));
        var chunk = mock(MultiModalConversationResult.class);
        if (requestId != null) {
            when(chunk.getRequestId()).thenReturn(requestId);
        }
        when(chunk.getOutput()).thenReturn(output);
        if (usage != null) {
            when(chunk.getUsage()).thenReturn(usage);
        }
        return chunk;
    }

    private static MultiModalConversationUsage usage(int input, int output, int total, int cached,
            int image, int reasoning) {
        var promptDetails = new MultiModalConversationTokensDetails();
        promptDetails.setCachedTokens(cached);
        promptDetails.setImageTokens(image);
        var outputDetails = new MultiModalConversationTokensDetails();
        outputDetails.setReasoningTokens(reasoning);
        var usage = new MultiModalConversationUsage();
        usage.setInputTokens(input);
        usage.setOutputTokens(output);
        usage.setTotalTokens(total);
        usage.setImageTokens(image);
        usage.setPromptTokensDetails(promptDetails);
        usage.setOutputTokensDetails(outputDetails);
        return usage;
    }
}
