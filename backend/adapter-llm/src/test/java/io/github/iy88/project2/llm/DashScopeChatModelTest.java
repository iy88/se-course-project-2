package io.github.iy88.project2.llm;

import java.util.List;
import java.util.Map;

import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversation;
import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversationParam;
import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversationOutput;
import com.alibaba.dashscope.common.Status;
import com.alibaba.dashscope.exception.ApiException;
import com.alibaba.dashscope.exception.NoApiKeyException;
import io.reactivex.Flowable;
import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversationResult;
import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversationUsage;
import com.alibaba.dashscope.common.MultiModalMessage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DashScopeChatModelTest {
    private static final String ENDPOINT = "https://dashscope.aliyuncs.com/api/v1";

    @Test
    void validatesEndpointAndCredentialsBeforeOpeningAnSdkClient() {
        for (String invalid : List.of("http://dashscope.aliyuncs.com/api/v1", "/api/v1",
                "https://example.org/api/v1", "https://dashscope.aliyuncs.com/other",
                "https://user@dashscope.aliyuncs.com/api/v1", "https://dashscope.aliyuncs.com:443/api/v1",
                ENDPOINT + "?mode=test", ENDPOINT + "#fragment")) {
            assertThrows(IllegalArgumentException.class, () -> new DashScopeChatModel(invalid, "fixture", "test"));
        }
        assertThrows(IllegalArgumentException.class, () -> new DashScopeChatModel(ENDPOINT, " ", "test"));
        assertThrows(IllegalArgumentException.class, () -> new DashScopeChatModel(ENDPOINT, "fixture", " "));
    }

    @Test
    void sendsIncrementalRequestAndMapsTheMockStream() throws Exception {
        try (var clients = mockConstruction(MultiModalConversation.class)) {
            var model = new DashScopeChatModel(ENDPOINT, "fixture", "test-model");
            var client = clients.constructed().getFirst();
            var usage = new MultiModalConversationUsage();
            usage.setInputTokens(3);
            usage.setOutputTokens(2);
            var statistics = mock(MultiModalConversationResult.class);
            when(statistics.getUsage()).thenReturn(usage);
            var chunks = Flowable.just(chunk("", ""), chunk("OK", "stop"), statistics);
            when(client.streamCall(any(MultiModalConversationParam.class))).thenReturn(chunks);

            var text = new StringBuilder();
            assertEquals(new ChatModel.Completion("stop", 3, 2), model.stream("test prompt", text::append));
            assertEquals("OK", text.toString());
            var request = ArgumentCaptor.forClass(MultiModalConversationParam.class);
            verify(client).streamCall(request.capture());
            assertEquals("test-model", request.getValue().getModel());
            var user = (MultiModalMessage) request.getValue().getMessages().getFirst();
            assertEquals("user", user.getRole());
            assertEquals("test prompt", user.getContent().getFirst().get("text"));
        }
    }

    @Test
    void mapsSdkFailuresWithoutPropagatingProviderMessages() throws Exception {
        try (var clients = mockConstruction(MultiModalConversation.class)) {
            var model = new DashScopeChatModel(ENDPOINT, "fixture", "test-model");
            var client = clients.constructed().getFirst();
            var throttled = Status.builder().statusCode(429).message("provider detail").build();
            when(client.streamCall(any(MultiModalConversationParam.class)))
                    .thenThrow(new ApiException(throttled))
                    .thenThrow(new ApiException((Status) null))
                    .thenThrow(new NoApiKeyException());
            assertEquals("DashScope request failed (HTTP 429)", rejected(model).getMessage());
            assertEquals("DashScope request failed", rejected(model).getMessage());
            assertEquals("DashScope streaming request failed", rejected(model).getMessage());
        }
    }

    private static IllegalStateException rejected(DashScopeChatModel model) {
        return assertThrows(IllegalStateException.class, () -> model.stream("test prompt", ignored -> {}));
    }

    @Test
    void joinsIncrementalTextAndReadsUsageFromAFinalPacket() {
        var text = new StringBuilder();
        var stream = new DashScopeChatModel.StreamResult(text::append);
        stream.accept(chunk("O", "null"));
        stream.accept(chunk("K", "stop"));
        assertThrows(IllegalStateException.class, stream::complete);
        var statistics = mock(MultiModalConversationResult.class);
        var usage = new MultiModalConversationUsage();
        usage.setInputTokens(8);
        usage.setOutputTokens(1);
        when(statistics.getUsage()).thenReturn(usage);
        stream.accept(statistics);
        assertEquals("OK", text.toString());
        assertEquals(new ChatModel.Completion("stop", 8, 1), stream.complete());
    }

    @Test
    void recognizesAuthenticationFailureWithoutRevealingTheServerMessage() {
        var stream = new DashScopeChatModel.StreamResult(ignored -> {});
        var error = mock(MultiModalConversationResult.class);
        when(error.getStatusCode()).thenReturn(401);
        assertEquals("DashScope rejected authentication",
                assertThrows(DashScopeChatModel.AuthenticationRejected.class, () -> stream.accept(error)).getMessage());
    }

    private static MultiModalConversationResult chunk(String text, String reason) {
        var part = new MultiModalConversationOutput.Choice();
        part.setMessage(MultiModalMessage.builder().content(List.of(Map.of("text", text))).build());
        part.setFinishReason(reason);
        var output = new MultiModalConversationOutput();
        output.setChoices(List.of(part));
        var chunk = mock(MultiModalConversationResult.class);
        when(chunk.getOutput()).thenReturn(output);
        return chunk;
    }
}
