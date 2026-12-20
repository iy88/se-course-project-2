package io.github.iy88.project2.qa;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class QaGenerationOptionsJsonTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void bindsOldAndNewRequestsWithDefaultsAndExactWireNames() throws Exception {
        QaGenerationOptions.Request omitted = mapper.readValue("{}", QaGenerationOptions.Request.class);
        assertThat(omitted.queryRewriteEnabled()).isFalse();
        assertThat(omitted.thinkingLevel()).isNull();

        QaGenerationOptions.Request explicit = mapper.readValue(
                "{\"queryRewriteEnabled\":true,\"thinkingLevel\":\"OFF\"}",
                QaGenerationOptions.Request.class);
        assertThat(explicit.queryRewriteEnabled()).isTrue();
        assertThat(explicit.thinkingLevel()).isEqualTo(QaGenerationOptions.ThinkingLevel.OFF);
    }

    @Test
    void serializesFrozenViewsAndCapabilitiesWithRequestedEffectiveAndVersion() throws Exception {
        QaGenerationOptions.Resolved resolved = QaGenerationOptions.resolve(
                new QaGenerationOptions.Request(true, null),
                QaGenerationOptions.Policy.dashScopeVerified());
        JsonNode view = mapper.readTree(mapper.writeValueAsString(QaGenerationOptions.view(resolved)));
        assertThat(view.at("/requested/queryRewriteEnabled").asBoolean()).isTrue();
        assertThat(view.at("/requested/thinkingLevel").isNull()).isTrue();
        assertThat(view.at("/effective/thinkingLevel").asText()).isEqualTo("PROVIDER_DEFAULT");
        assertThat(view.at("/version").asText()).isEqualTo("qa-generation-options-v1");
        JsonNode capabilities = mapper.readTree(mapper.writeValueAsString(
                QaGenerationOptions.capabilities(QaGenerationOptions.Policy.dashScopeVerified())));
        assertThat(capabilities.at("/supportedThinkingLevels").toString()).isEqualTo("[\"OFF\",\"LOW\",\"MEDIUM\",\"HIGH\"]");
        assertThat(capabilities.at("/defaultThinkingLevel").asText()).isEqualTo("PROVIDER_DEFAULT");
        assertThat(capabilities.at("/queryRewriteEnabledDefault").asBoolean()).isFalse();
    }

    @Test
    void legacyAssistantMessageWithoutOptionsStillSerializes() throws Exception {
        QaViews.AssistantMessageView legacy = new QaViews.AssistantMessageView(
                java.util.UUID.randomUUID(), null, "COMPLETED", java.util.List.of(),
                QaViews.QueryTokenUsage.unknown(), null, null, null);
        JsonNode json = mapper.readTree(mapper.writeValueAsString(legacy));
        assertThat(json.at("/generationOptions").isNull()).isTrue();
        assertThat(json.at("/role").asText()).isEqualTo("ASSISTANT");
    }
}
