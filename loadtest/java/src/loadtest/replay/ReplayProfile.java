package loadtest.replay;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.Usage;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

record ReplayProfile(int version, Stream answer, Stream plan, Stream title,
        Ranking ranking, Embedding document, Embedding query) {
    static final Gson JSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final int MAX_DELAY = 120_000;

    ReplayProfile {
        if (version != 2) {
            throw new IllegalArgumentException("Unsupported replay fixture version");
        }
        List.of(answer, plan, title, ranking, document, query);
        if (document.vector().size() != query.vector().size()) {
            throw new IllegalArgumentException("Replay embedding dimensions disagree");
        }
    }

    static ReplayProfile load() {
        try (var stream = ReplayProfile.class.getResourceAsStream("/replay/profile.json")) {
            if (stream == null) {
                throw new IllegalStateException("Missing classpath /replay/profile.json");
            }
            var reader = new InputStreamReader(stream, StandardCharsets.UTF_8);
            return Objects.requireNonNull(JSON.fromJson(reader, ReplayProfile.class));
        } catch (IOException | RuntimeException failure) {
            throw new IllegalStateException("Cannot read replay fixture", failure);
        }
    }

    record Chunk(int delayMs, String text, Usage usage) {
        Chunk {
            delay(delayMs);
            if (text == null || text.length() > 4096 || usage == null || usage.inputTokens() == null
                    || usage.inputTokens() < 1 || usage.outputTokens() == null || usage.totalTokens() == null) {
                throw new IllegalArgumentException("Invalid replay chunk or missing usage");
            }
        }
    }

    record Stream(List<Chunk> chunks, int finishMs) {
        Stream {
            chunks = List.copyOf(chunks);
            delay(finishMs);
            if (chunks.isEmpty() || chunks.size() > 512 || chunks.stream().allMatch(c -> c.text().isEmpty())
                    || chunks.getLast().usage().outputTokens() < 1) {
                throw new IllegalArgumentException("Invalid replay stream");
            }
            long previous = 0;
            for (Chunk chunk : chunks) {
                if (chunk.usage().outputTokens() < previous) throw new IllegalArgumentException("Decreasing token count");
                previous = chunk.usage().outputTokens();
            }
        }

        Usage usage() {
            return chunks.getLast().usage();
        }
    }

    record Ranking(int delayMs, long tokens, List<Double> scores) {
        Ranking {
            delay(delayMs);
            scores = List.copyOf(scores);
            if (tokens < 1 || scores.isEmpty()
                    || scores.stream().anyMatch(score -> !Double.isFinite(score) || score < 0 || score > 1)) {
                throw new IllegalArgumentException("Invalid replay scores");
            }
        }
    }

    record Embedding(int delayMs, long tokens, List<Float> vector) {
        Embedding {
            delay(delayMs);
            vector = List.copyOf(vector);
            if (tokens < 1 || vector.isEmpty() || vector.stream().anyMatch(v -> !Float.isFinite(v))
                    || vector.stream().allMatch(v -> v == 0)) {
                throw new IllegalArgumentException("Invalid replay embedding");
            }
        }
    }

    private static void delay(int value) {
        if (value < 0 || value > MAX_DELAY) {
            throw new IllegalArgumentException("Invalid replay delay");
        }
    }
}
