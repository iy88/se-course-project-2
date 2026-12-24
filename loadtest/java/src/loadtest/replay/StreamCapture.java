package loadtest.replay;

import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversation;
import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversationParam;
import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversationUsage;
import com.alibaba.dashscope.common.MultiModalMessage;
import com.alibaba.dashscope.protocol.ConnectionOptions;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.GenerationRequest;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.Usage;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;

/** The production delta callback exposes text only. Record the SDK's cumulative counters at the same frame. */
final class StreamCapture {
    private final MultiModalConversation sdk;
    private final String key;

    StreamCapture(String endpoint, String key) {
        var options = ConnectionOptions.builder().connectTimeout(Duration.ofSeconds(10))
                .readTimeout(Duration.ofSeconds(30)).writeTimeout(Duration.ofSeconds(30)).build();
        sdk = new MultiModalConversation("http", endpoint, options);
        this.key = key;
    }

    ReplayProfile.Stream capture(GenerationRequest request) {
        var messages = request.messages().stream().map(message -> MultiModalMessage.builder()
                .role(message.role().name().toLowerCase(Locale.ROOT))
                .content(java.util.List.of(Map.<String, Object>of("text", message.text()))).build()).toList();
        var params = MultiModalConversationParam.builder().apiKey(key).model(request.model())
                .incrementalOutput(true).messages(messages).maxTokens(request.maxOutputTokens())
                .enableThinking(request.enableThinking()).build();
        var chunks = new ArrayList<ReplayProfile.Chunk>();
        boolean stopped = false;
        long last = System.nanoTime();
        try {
            for (var frame : sdk.streamCall(params).blockingIterable()) {
                long now = System.nanoTime();
                if (frame.getRequestId() == null || frame.getRequestId().isBlank() || frame.getOutput() == null
                        || frame.getOutput().getChoices() == null || frame.getOutput().getChoices().size() != 1
                        || frame.getStatusCode() != null && frame.getStatusCode() >= 400
                        || frame.getCode() != null && !frame.getCode().isBlank()) {
                    throw new IllegalArgumentException("Invalid response frame");
                }
                var choice = frame.getOutput().getChoices().getFirst();
                var message = choice.getMessage();
                var text = new StringBuilder();
                if (message != null && message.getContent() != null) {
                    for (var part : message.getContent()) {
                        if (part.get("text") instanceof String value) text.append(value);
                    }
                }
                stopped = "stop".equals(choice.getFinishReason()) || "stop".equals(frame.getOutput().getFinishReason());
                chunks.add(new ReplayProfile.Chunk(Math.toIntExact((now - last) / 1_000_000),
                        text.toString(), usage(frame.getUsage())));
                last = now;
            }
        } catch (Exception failure) {
            throw new IllegalStateException("Stream capture failed", failure);
        }
        if (!stopped) throw new IllegalArgumentException("Stream ended before stop");
        return new ReplayProfile.Stream(chunks, Math.toIntExact((System.nanoTime() - last) / 1_000_000));
    }

    private static Long counter(Number n) {
        return n == null ? null : n.longValue();
    }

    private static Usage usage(MultiModalConversationUsage usage) {
        if (usage == null) throw new IllegalArgumentException("Missing cumulative usage");
        var input = usage.getInputTokensDetails();
        var prompt = usage.getPromptTokensDetails();
        var output = usage.getOutputTokensDetails();
        Long cached = prompt == null ? null : counter(prompt.getCachedTokens());
        if (cached == null && input != null) cached = counter(input.getCachedTokens());
        return new Usage(counter(usage.getInputTokens()), counter(usage.getOutputTokens()),
                counter(usage.getTotalTokens()), cached, counter(usage.getImageTokens()),
                output == null ? null : counter(output.getReasoningTokens()));
    }
}
