package loadtest.replay;

import com.samskivert.mustache.Mustache;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

final class ReplayPrompts {
    private ReplayPrompts() { }

    static String question(String primary, String control, String question) {
        return Mustache.compiler().escapeHTML(false).compile(read("record-question.mustache"))
                .execute(Map.of("primary", primary, "control", control, "question", question));
    }

    static String read(String name) {
        try (var in = ReplayPrompts.class.getResourceAsStream("/prompts/" + name)) {
            if (in == null) {
                throw new IllegalStateException("Missing replay input: " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n").strip();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
