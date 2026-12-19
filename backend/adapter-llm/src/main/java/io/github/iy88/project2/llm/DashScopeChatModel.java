package io.github.iy88.project2.llm;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversation;
import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversationOutput;
import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversationParam;
import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversationResult;
import com.alibaba.dashscope.common.MultiModalMessage;
import com.alibaba.dashscope.exception.ApiException;
import com.alibaba.dashscope.exception.NoApiKeyException;
import com.alibaba.dashscope.exception.UploadFileException;

public final class DashScopeChatModel implements ChatModel {
    private final MultiModalConversation conversation;
    private final String apiKey;
    private final String model;

    public DashScopeChatModel(String endpoint, String apiKey, String model) {
        var uri = URI.create(endpoint);
        String host = uri.getHost();
        if (!"https".equals(uri.getScheme()) || host == null
                || !(host.matches("dashscope(-intl|-us)?\\.aliyuncs\\.com") || host.endsWith(".maas.aliyuncs.com"))
                || !"/api/v1".equals(uri.getPath()) || uri.getRawUserInfo() != null
                || uri.getPort() != -1 || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("Expected an Alibaba Cloud DashScope HTTPS /api/v1 endpoint");
        }
        if (apiKey == null || apiKey.isBlank() || model == null || model.isBlank()) {
            throw new IllegalArgumentException("DashScope chat requires an API key and model");
        }
        this.conversation = new MultiModalConversation("http", endpoint);
        this.apiKey = apiKey;
        this.model = model;
    }

    @Override
    public Completion stream(String prompt, Consumer<String> onText) {
        var request = MultiModalConversationParam.builder().apiKey(apiKey).model(model)
                .incrementalOutput(true).maxTokens(64)
                .messages(List.of(MultiModalMessage.builder().role("user")
                        .content(List.of(Map.of("text", prompt))).build())).build();
        var stream = new StreamResult(onText);
        try {
            conversation.streamCall(request).blockingForEach(stream::accept);
        } catch (ApiException failure) {
            var status = failure.getStatus();
            throw serviceError(status == null ? null : status.getStatusCode(),
                    status == null ? null : status.getCode());
        } catch (NoApiKeyException | UploadFileException failure) {
            throw new IllegalStateException("DashScope streaming request failed");
        }
        return stream.complete();
    }

    private static IllegalStateException serviceError(Integer status, String code) {
        if (Integer.valueOf(401).equals(status) || "InvalidApiKey".equals(code)) {
            return new AuthenticationRejected();
        }
        return new IllegalStateException("DashScope request failed" + (status == null ? "" : " (HTTP " + status + ")"));
    }

    public static final class AuthenticationRejected extends IllegalStateException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        private AuthenticationRejected() {
            super("DashScope rejected authentication");
        }
    }

    static final class StreamResult {
        private final Consumer<String> onText;
        private String finishReason;
        private Integer inputTokens;
        private Integer outputTokens;
        private Integer cacheHitTokens;

        StreamResult(Consumer<String> onText) {
            this.onText = onText;
        }

        void accept(MultiModalConversationResult result) {
            if ((result.getStatusCode() != null && result.getStatusCode() >= 400)
                    || (result.getCode() != null && !result.getCode().isBlank())) {
                throw serviceError(result.getStatusCode(), result.getCode());
            }
            var usage = result.getUsage();
            if (usage != null && usage.getInputTokens() != null && usage.getOutputTokens() != null) {
                inputTokens = usage.getInputTokens();
                outputTokens = usage.getOutputTokens();
                var details = usage.getPromptTokensDetails();
                if (details == null || details.getCachedTokens() == null) {
                    details = usage.getInputTokensDetails();
                }
                cacheHitTokens = details == null ? null : details.getCachedTokens();
            }
            var output = result.getOutput();
            if (output != null && output.getChoices() != null) {
                output.getChoices().forEach(this::acceptChoice);
            }
        }

        private void acceptChoice(MultiModalConversationOutput.Choice choice) {
            var message = choice.getMessage();
            if (message != null && message.getContent() != null) {
                for (var part : message.getContent()) {
                    if (part.get("text") instanceof String text && !text.isEmpty()) {
                        onText.accept(text);
                    }
                }
            }
            String reason = choice.getFinishReason();
            if (reason != null && !reason.isBlank() && !"null".equals(reason)) {
                finishReason = reason;
            }
        }

        Completion complete() {
            if (finishReason == null || inputTokens == null || outputTokens == null
                    || inputTokens < 0 || outputTokens < 0) {
                throw new IllegalStateException("DashScope stream ended without completion and usage");
            }
            return new Completion(finishReason, inputTokens, outputTokens, cacheHitTokens);
        }
    }
}
