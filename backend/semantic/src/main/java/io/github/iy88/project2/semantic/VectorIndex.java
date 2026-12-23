package io.github.iy88.project2.semantic;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class VectorIndex {
    static final String ACTIVE = """
            p.model_generation=:generation and p.valid_from<=:revision
            and (p.valid_until is null or p.valid_until>:revision)
            """;
    private final NamedParameterJdbcTemplate sql;

    VectorIndex(org.springframework.jdbc.core.JdbcTemplate jdbc) {
        sql = new NamedParameterJdbcTemplate(jdbc);
    }

    record Value(String digest, double[] data, int count) { }

    static VectorNode node(ResultSet rs, int row) throws SQLException {
        return new VectorNode(rs.getString("node_key"), rs.getObject("course_id", UUID.class),
                rs.getObject("content_id", UUID.class), rs.getLong("publication_epoch"),
                rs.getObject("section_id", UUID.class), rs.getObject("chapter_id", UUID.class),
                rs.getString("vector_digest"));
    }

    static MapSqlParameterSource at(String generation, long revision) {
        return new MapSqlParameterSource("generation", generation).addValue("revision", revision);
    }

    List<UUID> mappedCourses(String generation, UUID after, int limit) {
        return sql.query("""
                select course_id from semantic_vector_projection
                where model_generation=:gen and valid_until is null and section_id is null
                and (cast(:after as uuid) is null or course_id>:after) order by course_id limit :size
                """, new MapSqlParameterSource("gen", generation).addValue("after", after).addValue("size", limit),
                (rs, row) -> rs.getObject(1, UUID.class));
    }

    List<VectorNode> byCourses(String generation, long revision, Collection<UUID> courses) {
        if (courses.isEmpty()) {
            return List.of();
        }
        return sql.query("select p.* from semantic_vector_projection p where " + ACTIVE
                + " and p.course_id in (:courses) order by node_key",
                at(generation, revision).addValue("courses", courses), VectorIndex::node);
    }

    List<VectorNode> page(String generation, long revision, String after, int size, boolean coursesOnly) {
        return sql.query("select p.* from semantic_vector_projection p where " + ACTIVE
                + " and node_key>:after" + (coursesOnly ? " and section_id is null" : "")
                + " order by node_key limit :size", at(generation, revision)
                .addValue("after", after).addValue("size", size), VectorIndex::node);
    }

    Map<String, double[]> load(Collection<String> digests) {
        var result = new java.util.HashMap<String, double[]>();
        if (!digests.isEmpty()) {
            sql.query("select vector_digest, embedding::text from semantic_vector_value where vector_digest in (:ids)",
                    Map.of("ids", digests), rs -> {
                        String text = rs.getString(2);
                        result.put(rs.getString(1), Arrays.stream(text.substring(1, text.length() - 1)
                                .split(",")).mapToDouble(Double::parseDouble).toArray());
                    });
        }
        return result;
    }

    // The caller owns the generation head lock. Close only this course's previous interval.
    void replace(String generation, long revision, UUID course, List<VectorNode> nodes, Collection<Value> values) {
        sql.update("""
                update semantic_vector_projection set valid_until=:revision, retired_at=now()
                where model_generation=:generation and course_id=:course and valid_until is null
                """, at(generation, revision).addValue("course", course));
        if (nodes.isEmpty()) {
            return;
        }
        if (!values.isEmpty()) {
            insertValues(generation, values);
        }
        insertNodes(generation, revision, course, nodes);
    }

    private void insertValues(String generation, Collection<Value> values) {
        sql.batchUpdate("""
                insert into semantic_vector_value(vector_digest, model_generation, dimensions, embedding, source_count)
                values (:digest, :generation, :dimensions, cast(:data as vector), :count) on conflict do nothing
                """, values.stream().map(v -> new MapSqlParameterSource("digest", v.digest())
                .addValue("generation", generation).addValue("dimensions", v.data().length)
                .addValue("data", Arrays.toString(v.data())).addValue("count", v.count()))
                .toArray(MapSqlParameterSource[]::new));
    }

    private void insertNodes(String generation, long revision, UUID course, List<VectorNode> nodes) {
        sql.batchUpdate("""
                insert into semantic_vector_projection(model_generation, valid_from, node_key, course_id,
                    content_id, publication_epoch, section_id, chapter_id, vector_digest)
                values (:generation,:revision,:key,:course,:content,:epoch,:section,:chapter,:digest)
                """, nodes.stream().map(n -> at(generation, revision).addValue("key", n.key())
                .addValue("course", course).addValue("content", n.content()).addValue("epoch", n.epoch())
                .addValue("section", n.section()).addValue("chapter", n.chapter()).addValue("digest", n.digest()))
                .toArray(MapSqlParameterSource[]::new));
    }
}
