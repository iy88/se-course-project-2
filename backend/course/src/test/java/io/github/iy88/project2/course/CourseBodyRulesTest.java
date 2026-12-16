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
                "~~~html\n<section>波浪围栏</section>\n~~~")) {
            assertThatCode(() -> CourseBodyRules.validateMarkdown(body)).doesNotThrowAnyException();
        }
    }

    @Test
    void keepsOtherMarkdownSafetyConstraints() {
        for (String body : List.of(
                "<script>alert(1)</script>",
                "<iframe src=x>",
                "javascript:alert(1)",
                "vbscript:x",
                "data:text/html,x",
                "x".repeat(210),
                "X-Amz-Signature=abcdefghijklmnopqrstuvwxyz")) {
            assertThatThrownBy(() -> CourseBodyRules.validateMarkdown(body))
                    .isInstanceOf(CourseFailure.class);
        }
    }
}
