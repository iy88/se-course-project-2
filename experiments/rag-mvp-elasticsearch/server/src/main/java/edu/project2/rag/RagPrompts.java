package edu.project2.rag;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.ai.chat.prompt.PromptTemplate;

final class RagPrompts {
    static final String SYSTEM = read("system.txt").strip();
    private static final String EMPTY = read("empty.txt").strip();
    private static final PromptTemplate QUESTION = new PromptTemplate(read("question.st"));
    private static final PromptTemplate MATERIAL = template("material.st");
    private static final PromptTemplate MARKER = template("marker.st");
    private static final PromptTemplate PASSAGE = template("passage.st");
    private static final PromptTemplate IMAGE = template("image.st");

    private RagPrompts() {}

    static String question(String question, String context) {
        return QUESTION.render(Map.of("question", question, "context", context.isEmpty() ? EMPTY : context));
    }

    static String material(String title, String section, String text) {
        return MATERIAL.render(Map.of("title", title, "section", section, "text", text));
    }

    static String marker(String reference, String nonce) {
        return MARKER.render(Map.of("reference", reference, "nonce", nonce));
    }

    static String passage(String marker, String material) {
        return PASSAGE.render(Map.of("marker", marker, "material", material));
    }

    static String image(String markers, String locator) {
        return IMAGE.render(Map.of("markers", markers, "locator", locator));
    }

    private static PromptTemplate template(String name) {
        return new PromptTemplate(read(name).strip());
    }

    private static String read(String name) {
        try (var in = RagPrompts.class.getResourceAsStream("/prompts/" + name)) {
            if (in == null) {
                throw new IllegalStateException("Missing prompt resource: " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
