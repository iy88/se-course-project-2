package edu.project2.rag.model;

import com.alibaba.dashscope.common.MultiModalMessage;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DashScopeGatewayTest {
    @Test
    void forwardsSdkThinkingChunksEvenIfTheyDoNotContainAnAnswer() {
        List<String> events = new ArrayList<>();
        var reasoning = MultiModalMessage.builder().reasoningContent("available reasoning").build();
        var answer = MultiModalMessage.builder().content(List.of(Map.of("text", "answer"))).build();
        for (var message : List.of(reasoning, answer)) {
            DashScopeGateway.forwardMessage(message, text -> events.add("thinking:" + text),
                    text -> events.add("delta:" + text));
        }
        assertEquals(List.of("thinking:available reasoning", "delta:answer"), events);
    }

    @Test
    void keepsEachSourcesLabelImmediatelyBeforeItsImage() {
        var image = new ModelGateway.ImageInput("[S2] 配图", "image/png", new byte[]{1, 2, 3});
        assertEquals(List.of(Map.of("text", "提问与正文"), Map.of("text", "[S2] 配图"),
                Map.of("image", "data:image/png;base64,AQID")),
                DashScopeGateway.userContent("提问与正文", List.of(image)));
    }

    @Test
    void mapsBothIndexFieldsToTheirInputPositions() {
        var output = JsonParser.parseString("""
                {"embeddings":[{"index":1,"embedding":[0.5]},{"text_index":0,"embedding":[0.25]}]}
                """).getAsJsonObject();
        var vectors = DashScopeGateway.readEmbeddings(output, 2);
        assertArrayEquals(new float[]{0.25f}, vectors.get(0));
        assertArrayEquals(new float[]{0.5f}, vectors.get(1));
    }

    @Test
    void rejectsDuplicateIndicesInsteadOfAttachingVectorsToTheWrongDocuments() {
        var output = JsonParser.parseString("""
                {"embeddings":[{"index":0,"embedding":[0.5]},{"index":0,"embedding":[0.25]}]}
                """).getAsJsonObject();
        var error = assertThrows(IllegalStateException.class, () -> DashScopeGateway.readEmbeddings(output, 2));
        assertEquals("Embedding returned an invalid input index or missing vector", error.getMessage());
    }
}
