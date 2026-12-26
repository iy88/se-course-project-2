package io.github.iy88.project2.qa.prompt;

import com.samskivert.mustache.Mustache;
import com.samskivert.mustache.Template;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Compiled once from the packaged, closed set of prompt resources. */
enum PromptTemplate {
    SYSTEM("generation/system"),
    ATTACHMENT_ONLY("generation/attachment-only"),
    PLAN("retrieval/plan"),
    RERANK_DOCUMENT("retrieval/rerank-document"),
    PRACTICE_QUERY("retrieval/practice-query"),
    TITLE_SYSTEM("title/system"),
    TITLE_TURN("title/turn"),
    PRACTICE("context/practice", false, true),
    MESSAGE("context/message"),
    ORIGIN("context/origin", true, true),
    ATTACHMENTS("context/attachments", true, true),
    RAG("context/rag", true, true);

    private final String source;
    private final Template template;

    PromptTemplate(String name) {
        this(name, false, false);
    }

    PromptTemplate(String name, boolean xml, boolean keepFinalNewline) {
        String text = read(name).replace("\r\n", "\n");
        source = !keepFinalNewline && text.endsWith("\n") ? text.substring(0, text.length() - 1) : text;
        var compiler = Mustache.compiler().strictSections(true).emptyStringIsFalse(true);
        template = (xml ? compiler.withEscaper(QaPrompts::escape) : compiler.escapeHTML(false)).compile(source);
    }

    private static String read(String name) {
        String path = "/prompts/" + name + ".mustache";
        try (var input = PromptTemplate.class.getResourceAsStream(path)) {
            String content = input == null ? "" : new String(input.readAllBytes(), StandardCharsets.UTF_8);
            if (content.isBlank() || content.contains("{{{") || content.contains("{{&")
                    || content.contains("{{=") || content.contains("{{>")) {
                throw new IllegalStateException("Missing or unsupported prompt template: " + path);
            }
            return content;
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot load prompt template: " + path, failure);
        }
    }

    String source() {
        return source;
    }

    String render(Map<String, ?> values) {
        return template.execute(values);
    }
}
