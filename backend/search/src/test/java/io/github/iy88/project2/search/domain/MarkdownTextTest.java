package io.github.iy88.project2.search.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MarkdownTextTest {
    @Test
    void keepsEveryKeptCharacterAtItsSourceOffset() {
        String body = "## 😀 标题\r\n[链接](https://example.com \"说明\") <br> ::material{ref=\"r42\"}\r正文";
        String text = MarkdownText.sanitize(body);
        assertThat(text).hasSameSizeAs(body);
        for (String kept : new String[] {"😀 标题", "链接", "正文"}) {
            assertThat(text.indexOf(kept)).isEqualTo(body.indexOf(kept));
        }
        assertThat(text.replace("😀 标题", "").replace("链接", "").replace("正文", "")).isBlank();
    }

    @Test
    void treatsCarriageReturnsAsLineEnds() {
        assertThat(MarkdownText.sanitize("甲\r\n乙\r丙")).isEqualTo("甲 \n乙\n丙");
    }

    @Test
    void removesBareAddressesAndRealHtmlOnly() {
        assertThat(MarkdownText.sanitize("见 https://example.com/a 页"))
                .isEqualTo("见 " + " ".repeat(21) + " 页");
        assertThat(MarkdownText.sanitize("x <br> y<br/>z </b> w 与 a<b 且 c>d"))
                .isEqualTo("x " + " ".repeat(4) + " y" + " ".repeat(5) + "z " + " ".repeat(4) + " w 与 a<b 且 c>d");
        assertThat(MarkdownText.sanitize("前 <!-- 注释 --> 后<!DOCTYPE html>"))
                .isEqualTo("前 " + " ".repeat(11) + " 后" + " ".repeat(15));
    }

    @Test
    void keepsMathematicsGenericsAndLiteralBrackets() {
        String body = "$a*b*c$ 与 $x_1 + y_2$ 与 List<String> 与 a<b>c 与 x[1](2) 与 [未定义][ref] 与 |x| 与 a * b";
        assertThat(MarkdownText.sanitize(body)).isEqualTo(body);
    }

    @Test
    void keepsDisplayFormulasAcrossLines() {
        String body = "$$\na * b\n$$\n后文 **强调**";
        assertThat(MarkdownText.sanitize(body)).isEqualTo("$$\na * b\n$$\n后文   强调  ");
    }

    @Test
    void keepsAnUnclosedMaterialMarkerAsText() {
        String body = "说明 ::material 语法 和 ::material{ref=\"a\"\n} 后文";
        assertThat(MarkdownText.sanitize(body)).isEqualTo(body);
    }

    @Test
    void keepsLinkTextsAndRemovesTheirTargets() {
        String body = "[课程主页](https://example.com \"说明\") ![配图](https://example.com/a.png) [术语][r]\n"
                + "<https://auto.link>\n\n[r]: https://example.com/ref \"定义\"";
        String text = MarkdownText.sanitize(body);
        assertThat(text.replaceAll("\\s+", " ").strip()).isEqualTo("课程主页 配图 术语");
        assertThat(text.indexOf("课程主页")).isEqualTo(1);
        assertThat(text.indexOf("术语")).isEqualTo(body.indexOf("[术语][r]") + 1);
    }

    @Test
    void keepsCodeContentVerbatimAndRemovesStructureMarkers() {
        String body = "# 标题\n\n> 引用\n\n- **要点** `代码`\n\n| 甲 | 乙 |\n| --- | --- |\n\n```java\n"
                + "::material{x}\nSystem.out.println(\"*\");\n```\n\n    缩进 *原样*";
        assertThat(collapsed(MarkdownText.sanitize(body))).isEqualTo(
                "标题 引用 要点 代码 甲 乙 ::material{x} System.out.println(\"*\"); 缩进 *原样*");
    }

    @Test
    void removesPairedSingleLetterTagsButKeepsComparisonsAndTypeParameters() {
        String body = "前 <b>粗体</b> 与 <i>斜体</i> 后 a<b>c List<T>";
        String text = MarkdownText.sanitize(body);
        assertThat(collapsed(text)).isEqualTo("前 粗体 与 斜体 后 a<b>c List<T>");
        assertThat(text.indexOf("粗体")).isEqualTo(body.indexOf("粗体"));
    }

    @Test
    void distinguishesEmptyFencesFromAnUnclosedBlockWithAShorterFence() {
        assertThat(MarkdownText.sanitize("~~~java\n~~~")).isBlank();
        assertThat(collapsed(MarkdownText.sanitize("~~~~\n~~~"))).isEqualTo("~~~");
    }

    private static String collapsed(String value) {
        return value.replaceAll("\\s+", " ").strip();
    }
}
