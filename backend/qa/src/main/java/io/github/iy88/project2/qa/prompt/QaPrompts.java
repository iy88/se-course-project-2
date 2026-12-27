package io.github.iy88.project2.qa.prompt;

import io.github.iy88.project2.contracts.course.PracticeSource;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** Plain-text inputs. No model, request, account or answer-key object is passed to the renderer. */
public final class QaPrompts {
    private static final String PROFILE = Arrays.stream(PromptTemplate.values())
            .map(value -> value.name() + ":" + value.source().length() + ":" + value.source())
            .collect(Collectors.joining());

    private QaPrompts() { }

    public static String system() {
        return PromptTemplate.SYSTEM.render(Map.of());
    }

    public static String attachmentOnly() {
        return PromptTemplate.ATTACHMENT_ONLY.render(Map.of());
    }

    public static String plan(int maxSubqueries) {
        return PromptTemplate.PLAN.render(Map.of("maxSubqueries", maxSubqueries));
    }

    public static String titleSystem() {
        return PromptTemplate.TITLE_SYSTEM.render(Map.of());
    }

    public static String titleTurn(String question, String answer) {
        return PromptTemplate.TITLE_TURN.render(Map.of("question", question, "answer", answer));
    }

    public static String rerankDocument(String title, String text) {
        return PromptTemplate.RERANK_DOCUMENT.render(Map.of("title", title, "text", text)).trim();
    }

    public static String practiceQuery(String question, String topic) {
        return PromptTemplate.PRACTICE_QUERY.render(Map.of("question", question, "topic", topic.stripTrailing()));
    }

    public static String practice(List<PracticeSource.Question> questions) {
        var items = questions.stream().map(item -> {
            var options = IntStream.range(0, item.options().size()).mapToObj(i ->
                    Map.of("label", Character.toString('A' + i), "text", item.options().get(i))).toList();
            return Map.of("number", item.number(), "stem", item.stem(), "options", options);
        }).toList();
        return PromptTemplate.PRACTICE.render(Map.of("questions", items));
    }

    /** Include all template edits in the existing generation options digest. */
    public static String profile() {
        return PROFILE;
    }

    public static String escape(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        StringBuilder escaped = new StringBuilder(value.length() + 16);
        for (int index = 0; index < value.length(); index++) {
            char ch = value.charAt(index);
            switch (ch) {
                case '&' -> escaped.append("&amp;");
                case '<' -> escaped.append("&lt;");
                case '>' -> escaped.append("&gt;");
                case '"' -> escaped.append("&quot;");
                case '\'' -> escaped.append("&#39;");
                default -> escaped.append(ch);
            }
        }
        return escaped.toString();
    }
}
