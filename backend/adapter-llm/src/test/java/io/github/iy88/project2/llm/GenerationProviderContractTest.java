package io.github.iy88.project2.llm;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class GenerationProviderContractTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void validatesMessagesImagesRequestsAndUsage() {
        byte[] bytes = {1, 2, 3};
        var image = new GenerationProvider.Image("image/png", bytes);
        bytes[0] = 9;
        assertArrayEquals(new byte[] {1, 2, 3}, image.data());
        var copy = image.data();
        copy[1] = 9;
        assertArrayEquals(new byte[] {1, 2, 3}, image.data());
        assertThrows(IllegalArgumentException.class,
                () -> new GenerationProvider.Image("text/plain", new byte[] {1}));
        assertThrows(IllegalArgumentException.class,
                () -> new GenerationProvider.Image("image/png", new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> GenerationProvider.Message.system(" "));
        assertThrows(IllegalArgumentException.class,
                () -> new GenerationProvider.Message(GenerationProvider.Role.SYSTEM, "system",
                        List.of(image)));
        assertThrows(IllegalArgumentException.class,
                () -> GenerationProvider.Message.user(" "));
        var user = GenerationProvider.Message.user("", List.of(image));
        assertEquals(1, user.images().size());
        var request = new GenerationProvider.GenerationRequest(
                List.of(GenerationProvider.Message.user("hi")), "qwen-vl-max", 64);
        assertEquals(1, request.messages().size());
        assertThrows(IllegalArgumentException.class,
                () -> new GenerationProvider.GenerationRequest(List.of(), "model", 64));
        assertThrows(IllegalArgumentException.class,
                () -> new GenerationProvider.GenerationRequest(List.of(user), "model", 0));
        assertThrows(IllegalArgumentException.class,
                () -> new GenerationProvider.RerankRequest("model", "query", List.of("a"), 2));
        assertThrows(IllegalArgumentException.class,
                () -> new GenerationProvider.Usage(10L, 1L, 11L, 11L, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new GenerationProvider.Usage(-1L, null, null, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new GenerationProvider.RerankItem(0, Double.NaN));
    }

    @Test
    void mapsUsageToBudgetUsageAndRemainsJacksonFriendly() throws Exception {
        var usage = new GenerationProvider.Usage(100L, 20L, 120L, 40L, 7L, 5L);
        assertTrue(usage.hasReportedUsage());
        var budget = usage.toBudgetUsage();
        assertEquals(100L, budget.tokensIn());
        assertEquals(20L, budget.tokensOut());
        assertEquals(120L, budget.totalTokens());
        assertEquals(7L, budget.imageInputTokens());
        assertEquals(40L, budget.cacheHitTokens());
        assertEquals(5L, budget.reasoningTokens());
        assertEquals(usage, JSON.readValue(JSON.writeValueAsString(usage),
                GenerationProvider.Usage.class));
        var result = new GenerationProvider.RerankResult("req-1",
                List.of(new GenerationProvider.RerankItem(0, 0.5)), usage);
        assertEquals(result, JSON.readValue(JSON.writeValueAsString(result),
                GenerationProvider.RerankResult.class));
        var empty = new GenerationProvider.RerankRequest("model", "query", List.of("a"), 1);
        assertEquals(Boolean.FALSE, empty.returnDocuments());
        assertFalse(GenerationProvider.Usage.EMPTY.hasReportedUsage());
    }

    @Test
    void validatesFrozenOptionsCapabilitiesAndCallMetadata() {
        var effort = GenerationProvider.ReasoningEffort.MEDIUM;
        var options = new GenerationProvider.GenerationOptions(64, 0.2, 0.8,
                new GenerationProvider.ThinkingOptions(true, effort));
        var request = new GenerationProvider.GenerationRequest(
                List.of(GenerationProvider.Message.user("hi")), "qwen3.8-flash", options);
        assertEquals(64, request.maxOutputTokens());
        assertEquals(0.2, request.temperature());
        assertEquals(0.8, request.topP());
        assertEquals(Boolean.TRUE, request.enableThinking());
        assertEquals(effort, request.reasoningEffort());
        assertEquals(options, request.options());
        assertThrows(IllegalArgumentException.class,
                () -> new GenerationProvider.GenerationOptions(0, null, null,
                        GenerationProvider.ThinkingOptions.NONE));
        assertThrows(IllegalArgumentException.class,
                () -> new GenerationProvider.GenerationOptions(64, null, null,
                        new GenerationProvider.ThinkingOptions(false, effort)));
        assertThrows(IllegalArgumentException.class,
                () -> new GenerationProvider.ThinkingOptions(null, effort));
        var capabilities = new GenerationProvider.ProviderCapabilities(
                Set.of("qwen3.8-flash"), Set.of());
        assertTrue(capabilities.supportsEnableThinking("qwen3.8-flash"));
        assertFalse(capabilities.supportsEnableThinking("other"));
        assertFalse(capabilities.supportsReasoningEffort("qwen3.8-flash"));
        assertThrows(IllegalArgumentException.class,
                () -> new GenerationProvider.ProviderCapabilities(Set.of(),
                        Set.of("effort-only")));
        var metadata = new GenerationProvider.CallMetadata("dashscope", "qwen3.8-flash", options,
                options, Duration.ofMillis(12));
        assertEquals(12L, metadata.elapsedMillis());
        assertThrows(IllegalArgumentException.class,
                () -> new GenerationProvider.CallMetadata("dashscope", "qwen3.8-flash", options,
                        options, Duration.ofMillis(-1)));
    }
}
