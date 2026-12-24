package io.github.iy88.project2.semantic;

import io.github.iy88.project2.semantic.NetworkPlan.Family;
import io.github.iy88.project2.semantic.NetworkPlan.Edge;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Load a pinned revision without keeping the database connection during matrix work. */
@Repository
class NetworkBuildStore {
    static final String ALGORITHM = "ejml-f32-v1";
    static final int MAX_PAGE_SIZE = 2048;
    private static final int WRITE_BATCH = 2048;
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate sql;
    private final SemanticSettings settings;
    private final Corpora corpora;

    NetworkBuildStore(JdbcTemplate template, SemanticSettings settings, Corpora corpora) {
        this.settings = settings;
        this.corpora = corpora;
        jdbc = new JdbcTemplate(Objects.requireNonNull(template.getDataSource()));
        jdbc.setFetchSize(128);
        sql = new NamedParameterJdbcTemplate(jdbc);
    }

    record Snapshot(List<VectorNode> current, Map<String, float[]> vectors,
            List<VectorNode> previous, List<Edge> prior) { }

    private record Size(long nodes, long elements, long edges) {
        // Float values, matrix blocks, node metadata and ranked neighbor bookkeeping.
        long bytes() { return 12 * elements + 1536 * nodes + 256 * edges; }
        long priorBytes() { return 1024 * nodes + 512 * edges; }
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Optional<Snapshot> load(String gen, long revision) {
        timeout();
        var size = size(gen, revision);
        long tiles = (long) settings.computeThreads * settings.blockSize * settings.blockSize * Float.BYTES;
        long remaining = settings.networkMemoryMb * 1024L * 1024 - tiles - size.bytes();
        if (remaining < 0) {
            return Optional.empty();
        }
        var head = corpora.findById(gen).orElseThrow();
        boolean reuse = head.canReuseNetwork(revision, settings, ALGORITHM)
                && size(gen, head.networkRevision).priorBytes() <= remaining;
        var current = nodes(gen, revision);
        if (reuse && head.networkRevision == revision) {
            // A recovery sweep can request the identical pinned revision.
            return Optional.of(new Snapshot(current, Map.of(), current, edges(head.networkProjectionId)));
        }
        var previous = reuse ? nodes(gen, head.networkRevision) : List.<VectorNode>of();
        var prior = reuse ? edges(head.networkProjectionId) : List.<Edge>of();
        return Optional.of(new Snapshot(current, vectors(gen, revision), previous, prior));
    }

    private Size size(String gen, long revision) {
        return sql.queryForObject("""
                select count(*), coalesce(sum(v.dimensions),0),
                       count(*) filter (where p.section_id is null) * :courses
                       + count(p.section_id) * :sections
                from semantic_vector_projection p join semantic_vector_value v using(vector_digest) where
                """ + VectorIndex.ACTIVE, VectorIndex.at(gen, revision).addValue("courses", settings.courseK)
                .addValue("sections", settings.localK + settings.crossK),
                (rs, row) -> new Size(rs.getLong(1), rs.getLong(2), rs.getLong(3)));
    }

    record Row(VectorNode node, float[] vector) { }

    @Transactional(readOnly = true)
    public int pageSize(String gen, long revision) {
        timeout();
        int dimensions = sql.queryForObject("""
                select min(v.dimensions), max(v.dimensions)
                from semantic_vector_projection p join semantic_vector_value v using(vector_digest) where
                """ + VectorIndex.ACTIVE, VectorIndex.at(gen, revision), (rs, row) -> {
                    if (rs.getInt(1) != rs.getInt(2)) {
                        throw new IllegalStateException("Mixed vector dimensions in one semantic generation");
                    }
                    return rs.getInt(1);
                });
        // Two vector pages, JDBC buffers, packed/transposed blocks and metadata for retained hits.
        long neighbors = Math.max(settings.courseK, settings.localK + settings.crossK);
        long perRow = 32L * dimensions + 4096 + 768 * neighbors;
        // Each in-flight tile has at most min(pageSize, blockSize) rows and blockSize columns.
        perRow += (long) settings.computeThreads * settings.blockSize * Float.BYTES;
        return (int) Math.clamp(settings.networkMemoryMb * 1024L * 1024 / perRow, 1, MAX_PAGE_SIZE);
    }

    @Transactional(readOnly = true)
    public List<Row> page(String gen, long revision, String after, int limit) {
        timeout();
        return sql.query("""
                select p.*, v.dimensions, vector_send(v.embedding) as embedding_bytes
                from semantic_vector_projection p join semantic_vector_value v using(vector_digest) where
                """ + VectorIndex.ACTIVE + " and p.node_key>:after order by p.node_key limit :size",
                VectorIndex.at(gen, revision).addValue("after", after).addValue("size", limit),
                (rs, i) -> new Row(VectorIndex.node(rs, i), unitVector(rs.getBytes("embedding_bytes"),
                        rs.getInt("dimensions"))));
    }

    private List<VectorNode> nodes(String gen, long revision) {
        return sql.query("select p.* from semantic_vector_projection p where " + VectorIndex.ACTIVE
                + " and p.vector_digest is not null order by p.node_key", VectorIndex.at(gen, revision), VectorIndex::node);
    }

    private Map<String, float[]> vectors(String gen, long revision) {
        var values = new HashMap<String, float[]>();
        sql.query("""
                select v.vector_digest, v.dimensions, vector_send(v.embedding)
                from semantic_vector_value v join (
                    select distinct p.vector_digest from semantic_vector_projection p where
                """ + VectorIndex.ACTIVE + ") d using(vector_digest)", VectorIndex.at(gen, revision), rs -> {
                    values.put(rs.getString(1), unitVector(rs.getBytes(3), rs.getInt(2)));
                });
        if (values.values().stream().mapToInt(vector -> vector.length).distinct().limit(2).count() > 1) {
            throw new IllegalStateException("Mixed vector dimensions in one semantic generation");
        }
        return values;
    }

    // pgvector binary format is a dimension, a reserved short and big-endian float32 values.
    private static float[] unitVector(byte[] raw, int dimensions) {
        var input = ByteBuffer.wrap(raw);
        if (input.getShort() != dimensions || input.getShort() != 0 || input.remaining() != dimensions * Float.BYTES) {
            throw new IllegalStateException("Invalid binary vector");
        }
        float[] values = new float[dimensions];
        input.asFloatBuffer().get(values);
        double squared = 0;
        for (float value : values) {
            squared += (double) value * value;
        }
        if (squared == 0 || !Double.isFinite(squared)) {
            throw new IllegalStateException("Invalid vector norm");
        }
        double norm = Math.sqrt(squared);
        for (int i = 0; i < dimensions; i++) {
            values[i] /= norm;
        }
        return values;
    }

    private List<Edge> edges(UUID projection) {
        return jdbc.query("""
                select neighbor_family, source_node_key, target_node_key, rank, similarity
                from semantic_network_neighbor where network_projection_id=?
                """, (rs, row) -> new Edge(Family.valueOf(rs.getString(1)), rs.getString(2),
                        rs.getString(3), rs.getInt(4), rs.getDouble(5)), projection);
    }

    private void timeout() {
        jdbc.queryForObject("select set_config('statement_timeout',?,true)", String.class,
                Integer.toString(settings.timeoutMs));
    }

    // Called only inside the worker's fenced commit. All chunks and the head switch roll back together.
    void write(UUID batch, List<Edge> edges) {
        timeout();
        for (int offset = 0; offset < edges.size(); offset += WRITE_BATCH) {
            var chunk = edges.subList(offset, Math.min(offset + WRITE_BATCH, edges.size()));
            jdbc.update("""
                    insert into semantic_network_neighbor(network_projection_id,neighbor_family,
                        source_node_key,target_node_key,rank,similarity)
                    select ?, * from unnest(?::text[], ?::text[], ?::text[], ?::int[], ?::float8[])
                    """, ps -> {
                        ps.setObject(1, batch);
                        ps.setObject(2, chunk.stream().map(e -> e.family().name()).toArray(String[]::new));
                        ps.setObject(3, chunk.stream().map(Edge::source).toArray(String[]::new));
                        ps.setObject(4, chunk.stream().map(Edge::target).toArray(String[]::new));
                        ps.setObject(5, chunk.stream().mapToInt(Edge::rank).toArray());
                        ps.setObject(6, chunk.stream().mapToDouble(Edge::score).toArray());
                    });
        }
    }
}
