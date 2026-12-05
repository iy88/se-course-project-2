package edu.project2.rag;

import edu.project2.rag.document.ParsedDocument;
import edu.project2.rag.document.ParsedDocument.Locator;
import edu.project2.rag.model.ModelGateway;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Component
final class DocumentIndex {
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final ModelGateway models;
    private final JsonMapper json;
    private final ElasticSearchIndex search;
    private final String embeddingIdentity;
    private final String generation;

    DocumentIndex(JdbcClient jdbc, TransactionTemplate transactions, ModelGateway models, JsonMapper json,
            RagApplication.Settings settings, ElasticSearchIndex search) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.models = models;
        this.json = json;
        this.search = search;
        embeddingIdentity = settings.embeddingIdentity();
        generation = "local-documents:" + ModelGateway.DIMENSIONS + ":" + embeddingIdentity;
    }

    String generation() {
        return generation;
    }

    void createSchema() {
        for (String ddl : List.of("""
                CREATE TABLE IF NOT EXISTS rag_mvp_imports (
                    generation text NOT NULL,
                    version_id uuid NOT NULL,
                    file_name text NOT NULL,
                    source_sha text NOT NULL,
                    processing_version text NOT NULL,
                    PRIMARY KEY (generation, version_id),
                    UNIQUE (generation, file_name)
                )
                """, """
                CREATE TABLE IF NOT EXISTS rag_mvp_import_chunks (
                    generation text NOT NULL,
                    version_id uuid NOT NULL,
                    chunk_id text NOT NULL,
                    locator jsonb NOT NULL,
                    PRIMARY KEY (generation, version_id, chunk_id),
                    FOREIGN KEY (generation, version_id)
                        REFERENCES rag_mvp_imports ON DELETE CASCADE,
                    FOREIGN KEY (generation, chunk_id)
                        REFERENCES rag_mvp_chunks ON DELETE CASCADE
                )
                """, """
                CREATE TABLE IF NOT EXISTS rag_mvp_import_assets (
                    generation text NOT NULL,
                    version_id uuid NOT NULL,
                    asset_sha text NOT NULL,
                    body bytea NOT NULL,
                    PRIMARY KEY (generation, version_id, asset_sha),
                    FOREIGN KEY (generation, version_id)
                        REFERENCES rag_mvp_imports ON DELETE CASCADE
                )
                """, """
                CREATE TABLE IF NOT EXISTS rag_mvp_import_images (
                    generation text NOT NULL,
                    version_id uuid NOT NULL,
                    image_id text NOT NULL,
                    asset_sha text NOT NULL,
                    media_type text NOT NULL,
                    locator jsonb NOT NULL,
                    width integer NOT NULL,
                    height integer NOT NULL,
                    PRIMARY KEY (generation, version_id, image_id),
                    FOREIGN KEY (generation, version_id, asset_sha)
                        REFERENCES rag_mvp_import_assets ON DELETE CASCADE
                )
                """, """
                CREATE TABLE IF NOT EXISTS rag_mvp_import_links (
                    generation text NOT NULL,
                    version_id uuid NOT NULL,
                    chunk_id text NOT NULL,
                    image_id text NOT NULL,
                    ordinal integer NOT NULL,
                    relationship text NOT NULL,
                    PRIMARY KEY (generation, version_id, chunk_id, image_id),
                    FOREIGN KEY (generation, version_id, chunk_id)
                        REFERENCES rag_mvp_import_chunks ON DELETE CASCADE,
                    FOREIGN KEY (generation, version_id, image_id)
                        REFERENCES rag_mvp_import_images ON DELETE CASCADE
                )
                """, """
                CREATE INDEX IF NOT EXISTS rag_mvp_import_chunks_lookup
                    ON rag_mvp_import_chunks (generation, chunk_id)
                """, """
                CREATE INDEX IF NOT EXISTS rag_mvp_import_links_lookup
                    ON rag_mvp_import_links (generation, chunk_id, ordinal)
                """)) {
            jdbc.sql(ddl).update();
        }
    }

    ImportResult ingest(ParsedDocument document) {
        return Objects.requireNonNull(transactions.execute(status -> {
            jdbc.sql("SELECT pg_advisory_xact_lock(hashtext(:generation), hashtext(:name))")
                    .param("generation", generation).param("name", document.fileName())
                    .query((rs, row) -> true).single();
            var current = jdbc.sql("""
                    SELECT version_id, source_sha, processing_version
                    FROM rag_mvp_imports
                    WHERE generation = :generation AND file_name = :name
                    """).param("generation", generation).param("name", document.fileName())
                    .query((rs, row) -> new Current(rs.getObject("version_id", UUID.class),
                            rs.getString("source_sha"), rs.getString("processing_version"))).optional();
            if (current.isPresent() && current.get().sha().equals(document.sourceSha256())
                    && current.get().processingVersion().equals(document.processingVersion())) {
                search.publish(jdbc, generation, current.get().version());
                return result(document, current.get().version(), true);
            }

            UUID version = UUID.randomUUID();
            var chunks = document.chunks().stream()
                    .map(chunk -> new VectorChunk(key(version, chunk.id()), document.fileName(),
                            label(chunk.locator()), chunk.text())).toList();
            VectorChunk.insertAll(jdbc, models, generation, embeddingIdentity, chunks);
            current.ifPresent(previous -> delete(previous.version()));
            save(document, version);
            search.publish(jdbc, generation, version);
            return result(document, version, false);
        }));
    }

    private void delete(UUID version) {
        jdbc.sql("""
                DELETE FROM rag_mvp_chunks
                WHERE generation = :generation AND chunk_id IN (
                    SELECT chunk_id FROM rag_mvp_import_chunks
                    WHERE generation = :generation AND version_id = :version
                )
                """).param("generation", generation).param("version", version).update();
        row("DELETE FROM rag_mvp_imports WHERE generation = :generation AND version_id = :version", version).update();
    }

    private void save(ParsedDocument document, UUID version) {
        row("""
                INSERT INTO rag_mvp_imports (generation, version_id, file_name, source_sha, processing_version)
                VALUES (:generation, :version, :fileName, :sha, :processor)
                """, version).param("fileName", document.fileName()).param("sha", document.sourceSha256())
                .param("processor", document.processingVersion()).update();
        for (var chunk : document.chunks()) {
            row("""
                    INSERT INTO rag_mvp_import_chunks (generation, version_id, chunk_id, locator)
                    VALUES (:generation, :version, :chunk, CAST(:locator AS jsonb))
                    """, version).param("chunk", key(version, chunk.id()))
                    .param("locator", json.writeValueAsString(chunk.locator())).update();
        }
        for (var asset : document.assets().entrySet()) {
            row("""
                    INSERT INTO rag_mvp_import_assets (generation, version_id, asset_sha, body)
                    VALUES (:generation, :version, :sha, :body)
                    """, version).param("sha", asset.getKey()).param("body", asset.getValue(), Types.BINARY).update();
        }
        for (var image : document.images()) {
            row("""
                    INSERT INTO rag_mvp_import_images
                            (generation, version_id, image_id, asset_sha, media_type, locator, width, height)
                    VALUES (:generation, :version, :image, :sha, :type, CAST(:locator AS jsonb), :width, :height)
                    """, version).param("image", image.id()).param("sha", image.assetSha256())
                    .param("type", image.mediaType()).param("locator", json.writeValueAsString(image.locator()))
                    .param("width", image.width()).param("height", image.height()).update();
        }
        for (var link : document.links()) {
            row("""
                    INSERT INTO rag_mvp_import_links
                            (generation, version_id, chunk_id, image_id, ordinal, relationship)
                    VALUES (:generation, :version, :chunk, :image, :ordinal, :relationship)
                    """, version).param("chunk", key(version, link.chunkId())).param("image", link.imageId())
                    .param("ordinal", link.ordinal()).param("relationship", link.relationship().name()).update();
        }
    }

    List<String> activeVersionIds() {
        return jdbc.sql("SELECT version_id::text FROM rag_mvp_imports WHERE generation = :generation")
                .param("generation", generation).query(String.class).list();
    }

    Map<String, ChunkSource> sourcesForChunks(List<String> chunkIds) {
        if (chunkIds.isEmpty()) {
            return Map.of();
        }
        Map<String, ChunkSource> byChunk = new HashMap<>();
        jdbc.sql("""
                SELECT c.chunk_id, c.version_id, l.relationship, i.image_id, i.asset_sha, i.locator,
                       i.width, i.height
                FROM rag_mvp_import_chunks c
                LEFT JOIN rag_mvp_import_links l USING (generation, version_id, chunk_id)
                LEFT JOIN rag_mvp_import_images i ON i.generation = l.generation AND i.version_id = l.version_id
                    AND i.image_id = l.image_id
                WHERE c.generation = :generation AND c.chunk_id IN (:ids)
                ORDER BY c.chunk_id, l.ordinal
                """).param("generation", generation).param("ids", chunkIds)
                .query(rs -> {
                    while (rs.next()) {
                        UUID version = rs.getObject("version_id", UUID.class);
                        var source = byChunk.computeIfAbsent(rs.getString("chunk_id"),
                                ignored -> new ChunkSource(version, new ArrayList<>()));
                        String id = rs.getString("image_id");
                        if (id != null) {
                            var locator = json.readValue(rs.getString("locator"), Locator.class);
                            source.images().add(new ImageRef(version, id, rs.getString("asset_sha"), locator,
                                    rs.getInt("width"), rs.getInt("height"), rs.getString("relationship"),
                                    "/api/documents/" + version + "/images/" + id));
                        }
                    }
                    return true;
                });
        byChunk.replaceAll((id, source) -> new ChunkSource(source.versionId(), List.copyOf(source.images())));
        return Map.copyOf(byChunk);
    }

    Optional<Asset> asset(UUID version, String id, int maxBytes) {
        return row("""
                SELECT i.media_type, a.body
                FROM rag_mvp_import_images i
                JOIN rag_mvp_import_assets a USING (generation, version_id, asset_sha)
                WHERE i.generation = :generation AND i.version_id = :version AND i.image_id = :id
                      AND octet_length(a.body) <= :maxBytes
                """, version).param("id", id).param("maxBytes", maxBytes)
                .query((rs, index) -> new Asset(rs.getString("media_type"), rs.getBytes("body"))).optional();
    }

    private JdbcClient.StatementSpec row(String sql, UUID version) {
        return jdbc.sql(sql).param("generation", generation).param("version", version);
    }

    static String label(Locator locator) {
        if (locator.page() != null) {
            return "第 " + locator.page() + " 页 · " + locator.path();
        }
        if (locator.slide() != null) {
            return "第 " + locator.slide() + " 张幻灯片";
        }
        if (locator.sheet() != null) {
            return locator.sheet() + (locator.row() == null ? "" : " · 第 " + locator.row() + " 行");
        }
        return locator.path();
    }

    private static String key(UUID version, String id) {
        return version + ":" + id;
    }

    private static ImportResult result(ParsedDocument document, UUID version, boolean reused) {
        return new ImportResult(version, document.fileName(), document.chunks().size(),
                document.images().size(), document.links().size(), reused, document.warnings());
    }

    private record Current(UUID version, String sha, String processingVersion) {}

    record Asset(String mediaType, byte[] body) {}

    record ChunkSource(UUID versionId, List<ImageRef> images) {}

    record ImageRef(UUID versionId, String id, String assetSha, Locator locator, int width, int height,
            String relationship, String url) {}

    record ImportResult(UUID versionId, String fileName, int chunks, int images, int links,
            boolean reused, List<String> warnings) {}
}
