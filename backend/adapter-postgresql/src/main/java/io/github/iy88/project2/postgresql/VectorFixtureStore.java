package io.github.iy88.project2.postgresql;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.jdbc.core.JdbcTemplate;

public final class VectorFixtureStore {

    private final JdbcTemplate jdbc;

    public VectorFixtureStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean insertIfAbsent(UUID id, List<Float> embedding) {
        // The vector cast and atomic conflict handling use PostgreSQL-specific syntax.
        return jdbc.update("""
                INSERT INTO sk02_vector_fixture (id, embedding) VALUES (?, CAST(? AS vector))
                ON CONFLICT (id) DO NOTHING
                """, id, encode(embedding)) == 1;
    }

    public Optional<List<Float>> find(UUID id) {
        return jdbc.query("SELECT embedding FROM sk02_vector_fixture WHERE id = ?",
                (row, index) -> decode(row.getString(1)), id).stream().findFirst();
    }

    public Optional<Double> distance(UUID id, List<Float> query) {
        return jdbc.query("SELECT embedding <-> CAST(? AS vector) FROM sk02_vector_fixture WHERE id = ?",
                (row, index) -> row.getDouble(1), encode(query), id).stream().findFirst();
    }

    private static String encode(List<Float> embedding) {
        if (embedding.size() != 3 || embedding.stream().anyMatch(value -> value == null || !Float.isFinite(value))) {
            throw new IllegalArgumentException("Fixture vectors require three finite coordinates");
        }
        return embedding.stream().map(String::valueOf).collect(Collectors.joining(",", "[", "]"));
    }

    private static List<Float> decode(String value) {
        return Stream.of(value.substring(1, value.length() - 1).split(",")).map(Float::valueOf).toList();
    }
}
