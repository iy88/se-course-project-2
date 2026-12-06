package io.github.iy88.project2.llm;

import java.util.List;
import java.util.Map;

import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversationOutput;
import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversationResult;
import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversationUsage;
import com.alibaba.dashscope.common.MultiModalMessage;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DashScopeChatModelTest {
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
