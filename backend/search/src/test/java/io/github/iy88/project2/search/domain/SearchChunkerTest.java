package io.github.iy88.project2.search.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class SearchChunkerTest {
    private final SearchChunker chunker = new SearchChunker();

    @Test
    void countsTheTitlePrefixAndNewlineInsideTheLimit() {
        String title = "标题";
        int available = 1_200 - title.codePointCount(0, title.length()) - 1;
        List<SearchChunk> exact = chunker.chunks("body:s", title, SourceText.MARKDOWN, "a".repeat(available), 1_200);
        assertThat(exact).hasSize(1);
        assertThat(codePoints(exact.getFirst().text())).isEqualTo(1_200);

        List<SearchChunk> tooLong = chunker.chunks("body:s", title, SourceText.MARKDOWN, "a".repeat(available + 1),
                1_200);
        assertThat(tooLong).hasSize(2);
        assertThat(tooLong).allSatisfy(chunk -> assertThat(codePoints(chunk.text())).isLessThanOrEqualTo(1_200));
        assertThat(tooLong.get(1).text()).endsWith("a");
        assertThat(tooLong.get(0).end()).isEqualTo(available);
        assertThat(tooLong.get(1).start()).isEqualTo(available);
    }

    @Test
    void keepsSupplementalCodePointsAndTheTail() {
        String body = "😀".repeat(2_401) + "尾词";
        List<SearchChunk> chunks = chunker.chunks("body:emoji", "题", SourceText.MARKDOWN, body, 1_200);
        assertThat(chunks).isNotEmpty();
        assertThat(chunks).allSatisfy(chunk -> assertThat(codePoints(chunk.text())).isLessThanOrEqualTo(1_200));
        assertThat(chunks.getLast().text()).contains("尾词");
        int covered = chunks.stream().mapToInt(chunk -> chunk.end() - chunk.start()).sum();
        assertThat(covered).isEqualTo(body.codePointCount(0, body.length()));
    }

    @Test
    void prefersSentenceBoundariesAndNeverLosesText() {
        String body = "甲".repeat(700) + "。" + "乙".repeat(700) + "，尾词";
        List<SearchChunk> chunks = chunker.chunks("body:sentence", "", SourceText.MARKDOWN, body, 1_200);
        assertThat(chunks).hasSizeGreaterThan(1);
        assertThat(chunks.getFirst().text()).endsWith("。");
        assertThat(chunks.getLast().text()).contains("尾词");
    }

    @Test
    void producesTheSameOrderAndLocationsForTheSameInput() {
        String body = "第一段。\n\n第二段，仍然保留。尾词";
        List<SearchChunk> first = chunker.chunks("body:stable", "标题", SourceText.MARKDOWN, body, 64);
        List<SearchChunk> second = chunker.chunks("body:stable", "标题", SourceText.MARKDOWN, body, 64);
        assertThat(second).isEqualTo(first);
    }

    @Test
    void removesMaterialMarkersAndMarkdownSyntaxBeforeSending() {
        String body = "## 标题\n::material{ref=\"r1\"}\n正文仍然保留";
        List<SearchChunk> chunks = chunker.chunks("body:markdown", "", SourceText.MARKDOWN, body, 1_200);
        assertThat(chunks.getFirst().text()).doesNotContain("::material", "##");
        assertThat(chunks.getFirst().text()).contains("正文仍然保留");
        assertThat(body.substring(chunks.getFirst().start(), chunks.getFirst().end())).contains("正文仍然保留");
    }

    @Test
    void keepsParenthesesAndComparisonsOfMarkdown() {
        assertThat(markdown("Fourier (FFT) 变换，f(x) = (x+1)")).isEqualTo("Fourier (FFT) 变换，f(x) = (x+1)");
        assertThat(markdown("(gradient descent)")).isEqualTo("(gradient descent)");
        assertThat(markdown("x < y 且 y > 0")).isEqualTo("x < y 且 y > 0");
    }

    @Test
    void keepsEveryVisibleCharacterOfPlainText() {
        String body = "#1 a_b *x* <y> |z| (f) [x](https://e) `c` ::material{ref=\"r\"}";
        assertThat(text(SourceText.PLAIN_TEXT, body)).isEqualTo(body);
    }

    @Test
    void keepsChunkRangesAlignedWithSupplementaryCharacters() {
        String body = "😀 **粗体😀** 尾词 (FFT) 😀";
        List<SearchChunk> chunks = chunker.chunks("body:emoji", "", SourceText.MARKDOWN, body, 1_200);
        assertThat(chunks).hasSize(1);
        assertThat(chunks.getFirst().text()).isEqualTo("😀   粗体😀   尾词 (FFT) 😀");
        assertThat(chunks.getFirst().start()).isZero();
        assertThat(chunks.getFirst().end()).isEqualTo(body.codePointCount(0, body.length()));
    }

    private String markdown(String body) {
        return text(SourceText.MARKDOWN, body);
    }

    private String text(SourceText source, String body) {
        return chunker.chunks("body:test", "", source, body, 1_200).getFirst().text();
    }

    private static int codePoints(String value) {
        return value.codePointCount(0, value.length());
    }
}
