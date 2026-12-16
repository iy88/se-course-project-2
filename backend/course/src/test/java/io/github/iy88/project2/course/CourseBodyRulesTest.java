package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class CourseBodyRulesTest {
    @Test
    void rejectsRawHtmlOutsideCode() {
        for (String body : List.of(
                "<img src=\"data:image/png;base64,…\">",
                "<div>块级</div>",
                "正文 <span>行内</span>",
                "<!-- 注释 -->",
                "<custom-element data-x=\"1\">内容</custom-element>")) {
            assertThatThrownBy(() -> CourseBodyRules.validateMarkdown(body))
                    .isInstanceOfSatisfying(CourseFailure.class,
                            failure -> assertThat(failure.code()).isEqualTo("INVALID_MARKDOWN"));
        }
    }

    @Test
    void allowsHtmlLookingCodeExamplesInInlineAndFencedCode() {
        for (String body : List.of(
                "`<script>alert(1)</script>`",
                "```html\n<iframe src=x>\n```",
                "示例：`<span>行内</span>`",
                "```html\n<div>围栏</div>\n```",
                "~~~html\n<section>波浪围栏</section>\n~~~",
                "`<img src=\"data:image/png;base64,iVBORw0KGgo=\">`",
                "```html\n<img src=\"data:image/png;base64,iVBORw0KGgo=\">\n```")) {
            assertThatCode(() -> CourseBodyRules.validateMarkdown(body)).doesNotThrowAnyException();
        }
    }

    @Test
    void allowsPlainProtocolTextOutsideLinks() {
        for (String body : List.of(
                "javascript:alert(1)",
                "vbscript:x",
                "data:text/html,x",
                "普通文字 data: 和 javascript: 不算链接")) {
            assertThatCode(() -> CourseBodyRules.validateMarkdown(body)).doesNotThrowAnyException();
        }
    }

    @Test
    void keepsOtherMarkdownSafetyConstraints() {
        for (String body : List.of(
                "<script>alert(1)</script>",
                "<iframe src=x>",
                "[x](javascript:alert(1))",
                "![x](vbscript:x)",
                "[x](data:text/html,x)",
                "x".repeat(210),
                "X-Amz-Signature=abcdefghijklmnopqrstuvwxyz")) {
            assertThatThrownBy(() -> CourseBodyRules.validateMarkdown(body))
                    .isInstanceOf(CourseFailure.class);
        }
    }

    @Test
    void rejectsUnsafeTargetsInLinksAndImages() {
        for (String body : List.of(
                "[x](javascript:alert(1))",
                "[x](JaVaScRiPt:alert(1))",
                "[x](java&#9;script:alert(1))",
                "![x](data:image/png;base64,iVBORw0KGgo=)",
                "[x][ref]\n\n[ref]: vbscript:msgbox(1)",
                "[x][ref]\n\n[ref]: data:text/html,x",
                "![x][img]\n\n[img]: javascript:alert(1)",
                "<javascript:alert(1)>",
                "<data:text/html,x>")) {
            assertThatThrownBy(() -> CourseBodyRules.validateMarkdown(body))
                    .isInstanceOfSatisfying(CourseFailure.class,
                            failure -> assertThat(failure.code()).isEqualTo("INVALID_MARKDOWN"));
        }
    }
}
