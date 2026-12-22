package io.github.iy88.project2.course.contracts.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.course.contracts.model.GenerationProvider.DeltaKind;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.GenerationDelta;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.GenerationResult;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.Usage;
import org.junit.jupiter.api.Test;

class GenerationProviderContractFreezeTest {
    @Test
    void providerDeltasExposeContentAndThinkingChannels() {
        GenerationDelta content = new GenerationDelta(DeltaKind.CONTENT, "正文\r\n");
        GenerationDelta thinking = new GenerationDelta(DeltaKind.THINKING, "思考");
        assertThat(content.kind()).isEqualTo(DeltaKind.CONTENT);
        assertThat(content.channel()).isEqualTo("CONTENT");
        assertThat(content.textAppend()).isEqualTo("正文\r\n");
        assertThat(thinking.channel()).isEqualTo("THINKING");
        assertThat(new GenerationDelta("THINKING", "r").kind()).isEqualTo(DeltaKind.THINKING);
        assertThat(new GenerationDelta(DeltaKind.THINKING, "r").isThinking()).isTrue();
        assertThatThrownBy(() -> new GenerationDelta(DeltaKind.CONTENT, ""))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new GenerationDelta("OTHER", "x"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void generationResultKeepsThinkingNullWhenMissingAndContentAsString() {
        Usage usage = new Usage(10L, 5L, 15L, 0L);
        GenerationResult missing = new GenerationResult("req", "stop", usage, "正文\r\n", null);
        assertThat(missing.content()).isEqualTo("正文\r\n");
        assertThat(missing.text()).isEqualTo("正文\r\n");
        assertThat(missing.thinking()).isNull();
        assertThat(missing.reasoningSummary()).isEmpty();
        assertThat(missing.usage()).isSameAs(usage);

        GenerationResult present = new GenerationResult("req", "stop", usage, "正文", "思考\r\n", null);
        assertThat(present.content()).isEqualTo("正文");
        assertThat(present.thinking()).isEqualTo("思考\r\n");
        assertThat(present.reasoningSummary()).isEqualTo("思考\r\n");

        GenerationResult emptyThinking = new GenerationResult("req", "stop", usage, null, "");
        assertThat(emptyThinking.content()).isEmpty();
        assertThat(emptyThinking.thinking()).isNull();
    }
}
