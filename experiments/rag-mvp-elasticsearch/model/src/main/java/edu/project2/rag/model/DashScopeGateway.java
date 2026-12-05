package edu.project2.rag.model;

import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversation;
import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversationParam;
import com.alibaba.dashscope.api.SynchronizeHalfDuplexApi;
import com.alibaba.dashscope.common.Function;
import com.alibaba.dashscope.common.MultiModalMessage;
import com.alibaba.dashscope.common.OutputMode;
import com.alibaba.dashscope.common.Task;
import com.alibaba.dashscope.common.TaskGroup;
import com.alibaba.dashscope.embeddings.TextEmbeddingParam;
import com.alibaba.dashscope.exception.InputRequiredException;
import com.alibaba.dashscope.exception.NoApiKeyException;
import com.alibaba.dashscope.exception.UploadFileException;
import com.alibaba.dashscope.protocol.ApiServiceOption;
import com.alibaba.dashscope.protocol.ConnectionConfigurations;
import com.alibaba.dashscope.protocol.HttpMethod;
import com.alibaba.dashscope.protocol.Protocol;
import com.alibaba.dashscope.protocol.StreamingMode;
import com.alibaba.dashscope.rerank.TextReRank;
import com.alibaba.dashscope.rerank.TextReRankParam;
import com.alibaba.dashscope.utils.Constants;
import com.alibaba.dashscope.utils.JsonUtils;
import com.google.gson.JsonObject;
import com.google.gson.annotations.SerializedName;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

public final class DashScopeGateway implements ModelGateway {
    private static final int THINKING_BUDGET = 768;
    private static final int ANSWER_BUDGET = 1800;
    private final String apiKey;
    private final String chatModel;
    private final String embeddingModel;
    private final String rerankModel;
    private final boolean thinkingEnabled;
    private final SynchronizeHalfDuplexApi<TextEmbeddingParam> embedding;
    private final TextReRank ranking;
    private final MultiModalConversation conversation;

    public DashScopeGateway(String apiKey, String baseUrl, String chatModel, String embeddingModel, String rerankModel,
            boolean thinkingEnabled) {
        this.apiKey = apiKey;
        this.chatModel = chatModel;
        this.embeddingModel = embeddingModel;
        this.rerankModel = rerankModel;
        this.thinkingEnabled = thinkingEnabled;
        Constants.baseHttpApiUrl = baseUrl;
        Constants.connectionConfigurations = ConnectionConfigurations.builder()
                .connectTimeout(Duration.ofSeconds(10))
                .readTimeout(Duration.ofSeconds(60))
                .writeTimeout(Duration.ofSeconds(10))
                .connectionIdleTimeout(Duration.ofSeconds(30))
                .connectionPoolSize(16)
                .maximumAsyncRequests(8)
                .maximumAsyncRequestsPerHost(8)
                .build();
        // The SDK's typed TextEmbedding result drops the Flash model's `index` field.
        embedding = new SynchronizeHalfDuplexApi<>(ApiServiceOption.builder()
                .baseHttpUrl(baseUrl).protocol(Protocol.HTTP).httpMethod(HttpMethod.POST)
                .streamingMode(StreamingMode.NONE).outputMode(OutputMode.DIVIDE)
                .taskGroup(TaskGroup.EMBEDDINGS.getValue()).task(Task.TEXT_EMBEDDING.getValue())
                .function(Function.TEXT_EMBEDDING.getValue()).build());
        ranking = new TextReRank();
        conversation = new MultiModalConversation();
    }

    @Override
    public List<float[]> embed(List<String> texts, boolean query) {
        var parameter = TextEmbeddingParam.builder()
                .apiKey(apiKey).model(embeddingModel).texts(texts)
                .textType(query ? TextEmbeddingParam.TextType.QUERY : TextEmbeddingParam.TextType.DOCUMENT)
                .parameter("dimension", DIMENSIONS)
                .build();
        try {
            Object output = embedding.call(parameter).getOutput();
            if (!(output instanceof JsonObject json)) {
                throw new IllegalStateException("Embedding returned no output object");
            }
            return readEmbeddings(json, texts.size());
        }
        catch (NoApiKeyException e) {
            throw new IllegalStateException("DashScope API key is unavailable", e);
        }
    }

    static List<float[]> readEmbeddings(JsonObject json, int inputCount) {
        EmbeddingOutput output = JsonUtils.fromJson(json, EmbeddingOutput.class);
        if (output.embeddings() == null || output.embeddings().size() != inputCount) {
            throw new IllegalStateException("Embedding returned an incomplete result");
        }
        var vectors = new float[inputCount][];
        for (var item : output.embeddings()) {
            Integer index = item.index();
            if (index == null || index < 0 || index >= vectors.length || vectors[index] != null
                    || item.embedding() == null) {
                throw new IllegalStateException("Embedding returned an invalid input index or missing vector");
            }
            vectors[index] = item.embedding();
        }
        return Arrays.asList(vectors);
    }

    @Override
    public List<RankedIndex> rerank(String query, List<String> documents) {
        var parameter = TextReRankParam.builder()
                .apiKey(apiKey).model(rerankModel)
                .query(query).documents(documents).topN(documents.size())
                .build();
        try {
            return ranking.call(parameter).getOutput().getResults().stream()
                    .map(item -> new RankedIndex(item.getIndex(), item.getRelevanceScore()))
                    .toList();
        }
        catch (NoApiKeyException | InputRequiredException e) {
            throw new IllegalStateException("DashScope rerank request is incomplete", e);
        }
    }

    @Override
    public void streamAnswer(String systemPrompt, String userPrompt, List<ImageInput> images,
            Consumer<String> onThinking, Consumer<String> onText) {
        var request = MultiModalConversationParam.builder()
                .apiKey(apiKey).model(chatModel).incrementalOutput(true).enableThinking(thinkingEnabled)
                .maxTokens(thinkingEnabled ? ANSWER_BUDGET + THINKING_BUDGET : ANSWER_BUDGET)
                .messages(List.of(message("system", List.of(Map.of("text", systemPrompt))),
                        message("user", userContent(userPrompt, images))));
        if (thinkingEnabled) {
            request.thinkingBudget(THINKING_BUDGET);
        }
        Consumer<String> emitThinking = thinkingEnabled ? onThinking : ignored -> {};
        try {
            conversation.streamCall(request.build()).blockingForEach(result -> {
                if (result.getOutput() == null || result.getOutput().getChoices() == null) {
                    return;
                }
                for (var choice : result.getOutput().getChoices()) {
                    forwardMessage(choice.getMessage(), emitThinking, onText);
                }
            });
        }
        catch (NoApiKeyException | UploadFileException e) {
            throw new IllegalStateException("DashScope generation request is incomplete", e);
        }
    }

    static void forwardMessage(MultiModalMessage message, Consumer<String> onThinking, Consumer<String> onText) {
        if (message == null) {
            return;
        }
        String thinking = message.getReasoningContent();
        if (thinking != null && !thinking.isEmpty()) {
            onThinking.accept(thinking);
        }
        if (message.getContent() != null) {
            for (var part : message.getContent()) {
                if (part.get("text") instanceof String text && !text.isEmpty()) {
                    onText.accept(text);
                }
            }
        }
    }

    static List<Map<String, Object>> userContent(String userPrompt, List<ImageInput> images) {
        List<Map<String, Object>> content = new ArrayList<>();
        content.add(Map.of("text", userPrompt));
        for (var image : images) {
            content.add(Map.of("text", image.sourceLabel()));
            content.add(Map.of("image", "data:" + image.mediaType() + ";base64,"
                    + Base64.getEncoder().encodeToString(image.bytes())));
        }
        return List.copyOf(content);
    }

    private static MultiModalMessage message(String role, List<Map<String, Object>> content) {
        return MultiModalMessage.builder().role(role).content(content).build();
    }

    private record EmbeddingOutput(List<EmbeddingItem> embeddings) {}

    private record EmbeddingItem(@SerializedName(value = "index", alternate = "text_index") Integer index,
            float[] embedding) {}
}
