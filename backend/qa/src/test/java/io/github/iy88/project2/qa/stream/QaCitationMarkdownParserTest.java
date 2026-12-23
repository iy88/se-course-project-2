package io.github.iy88.project2.qa.stream;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class QaCitationMarkdownParserTest {
    private record Paragraph(String markdown, List<String> tokens) { }

    @Test
    void parsesMarkersAcrossDeltasCrlfAndUnterminatedFinalMarker() {
        List<Paragraph> paragraphs = new ArrayList<>();
        QaCitationMarkdownParser parser = new QaCitationMarkdownParser((markdown, tokens) -> paragraphs.add(new Paragraph(markdown, List.copyOf(tokens))));

        parser.accept("第一段。\r");
        parser.accept("\n[ci");
        parser.accept("te:1,");
        parser.accept("2]\r\n\n第二段。\n");
        parser.accept("[cite:2]");
        parser.flush();

        assertThat(paragraphs).containsExactly(
                new Paragraph("第一段。", List.of("1", "2")),
                new Paragraph("第二段。", List.of("2")));
    }

    @Test
    void preservesForgedLinesAndIgnoredFenceMarkersAsLiteralMarkdown() {
        List<Paragraph> paragraphs = new ArrayList<>();
        QaCitationMarkdownParser parser = new QaCitationMarkdownParser((markdown, tokens) -> paragraphs.add(new Paragraph(markdown, List.copyOf(tokens))));
        String forcedLines = String.join("\n",
                "行内 [cite:1]",
                "[cite:1] 后缀",
                "[cite:a]",
                "[cite:1, 2]");
        parser.accept("[cite:1]\n\n" + forcedLines + "\n\n```\n[cite:1]\n```\n");
        parser.flush();

        assertThat(paragraphs).hasSize(2);
        assertThat(paragraphs.get(0)).isEqualTo(new Paragraph(forcedLines, List.of()));
        assertThat(paragraphs.get(1))
                .isEqualTo(new Paragraph("```\n[cite:1]\n```", List.of()));
    }

    @Test
    void mergesConsecutiveMarkersForPreviousParagraphAndDropsLeadingBlankLines() {
        List<Paragraph> paragraphs = new ArrayList<>();
        QaCitationMarkdownParser parser = new QaCitationMarkdownParser((markdown, tokens) -> paragraphs.add(new Paragraph(markdown, List.copyOf(tokens))));
        parser.accept("\n\n段落\n[cite:1]\n[cite:2,3]\n\n```\n空白\n\n保留\n```\n");
        parser.flush();

        assertThat(paragraphs).containsExactly(
                new Paragraph("段落", List.of("1", "2", "3")),
                new Paragraph("```\n空白\n\n保留\n```", List.of()));
    }

    @Test
    void acceptsSentenceSuffixButPreservesExamplesAndMath() {
        String answer = "测得温差为 4.8℃。[cite:1,2]\n> 示例。[cite:3]\n"
                + "~~~\n代码。[cite:4]\n~~~\n$$\n公式。[cite:5]\n[cite:6]\n$$\n"
                + "转义。\\[cite:7]\n行内 [cite:8] 不激活。";
        assertThat(QaCitationMarkers.citedOrdinals(answer)).containsExactly(1, 2);
    }

    @Test
    void waitsForFinalPunctuationAcrossDeltasAndKeepsItInTheParagraph() {
        List<Paragraph> paragraphs = new ArrayList<>();
        QaCitationMarkdownParser parser = new QaCitationMarkdownParser(
                (markdown, tokens) -> paragraphs.add(new Paragraph(markdown, tokens)));

        parser.accept("正文 [ci");
        parser.accept("te:1,3]");
        parser.accept("。");
        parser.flush();

        assertThat(paragraphs).containsExactly(new Paragraph("正文。", List.of("1", "3")));
    }

    @Test
    void ignoresContainerContinuationsAcrossFramesAndResumesAfterBlankLine() {
        List<Paragraph> paragraphs = new ArrayList<>();
        QaCitationMarkdownParser parser = new QaCitationMarkdownParser(
                (markdown, tokens) -> paragraphs.add(new Paragraph(markdown, tokens)));
        parser.accept("> 引文\r");
        parser.accept("\n续行 [ci");
        parser.accept("te:1]。\r\n\r\n- 列表\n  续行 [cite:2]");
        parser.accept("。\n\n正文 [cite:3]。");
        parser.flush();

        assertThat(paragraphs).containsExactly(
                new Paragraph("> 引文\n续行 [cite:1]。", List.of()),
                new Paragraph("- 列表\n  续行 [cite:2]。", List.of()),
                new Paragraph("正文。", List.of("3")));
    }

    @Test
    void matchesSharedBrowserCases() throws IOException {
        try (var reader = new BufferedReader(new InputStreamReader(
                getClass().getResourceAsStream("/citation-cases.tsv"), StandardCharsets.UTF_8))) {
            for (String line : reader.lines().toList()) {
                String[] parts = line.split("\t", 2);
                List<Integer> expected = "-".equals(parts[0]) ? List.of()
                        : Arrays.stream(parts[0].split(",")).map(Integer::valueOf).toList();
                String text = parts[1].replace("\\n", "\n");
                assertThat(QaCitationMarkers.citedOrdinals(text)).as(text).containsExactlyElementsOf(expected);
            }
        }
    }

    @Test
    void detectsOnlyIndependentMarkerLines() {
        assertThat(QaCitationMarkdownParser.parseMarkerNumbers("[cite:1,2]")).containsExactly("1", "2");
        assertThat(QaCitationMarkdownParser.parseMarkerNumbers("  [cite:0] \t"))
                .isNull();
        assertThat(QaCitationMarkdownParser.parseMarkerNumbers("正文 [cite:1]"))
                .isNull();
        assertThat(QaCitationMarkdownParser.parseMarkerNumbers("[cite:1] 后缀"))
                .isNull();
        assertThat(QaCitationMarkdownParser.parseMarkerNumbers("[cite:1, 2]"))
                .isNull();
        assertThat(QaCitationMarkdownParser.parseMarkerNumbers("[cite:1,]")).isNull();
    }
}
