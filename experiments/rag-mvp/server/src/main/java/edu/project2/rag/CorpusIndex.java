package edu.project2.rag;

import edu.project2.rag.model.ModelGateway;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Component
final class CorpusIndex implements DocumentRetriever, ApplicationRunner {
    static final int RECALL_LIMIT = 8;
    private static final Pattern HEADING = Pattern.compile("^## +(.+)$", Pattern.MULTILINE);
    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final ModelGateway models;
    private final DocumentIndex uploads;
    private final LexicalIndex lexical;
    private final TransactionTemplate reads;
    private final List<VectorChunk> chunks;
    private final String embeddingIdentity;
    private final String generation;
    private volatile boolean ready;

    CorpusIndex(JdbcClient jdbc, TransactionTemplate transaction, ModelGateway models,
            RagApplication.Settings settings, ResourcePatternResolver resources, DocumentIndex uploads,
            @Value("${rag.corpus-location:classpath:/corpus/*.md}")
            String corpusLocation,
            LexicalIndex lexical) throws IOException {
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.models = models;
        this.uploads = uploads;
        this.lexical = lexical;
        this.reads = new TransactionTemplate(Objects.requireNonNull(transaction.getTransactionManager()));
        this.reads.setReadOnly(true);
        this.reads.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        Resource[] files = resources.getResources(corpusLocation);
        Arrays.sort(files, Comparator.comparing(file -> Objects.requireNonNull(file).getFilename(),
                Comparator.nullsFirst(Comparator.naturalOrder())));
        List<VectorChunk> sourceChunks = new ArrayList<>();
        for (Resource file : files) {
            String markdown = file.getContentAsString(StandardCharsets.UTF_8).replace("\r\n", "\n").strip();
            String title = markdown.lines().findFirst().orElse("");
            var heading = HEADING.matcher(markdown);
            int ordinal = 0;
            while (heading.find()) {
                int start = heading.end();
                String section = heading.group(1).strip();
                int end = heading.find() ? heading.start() : markdown.length();
                heading.region(end, markdown.length());
                String text = markdown.substring(start, end).strip();
                if (!text.isEmpty()) {
                    sourceChunks.add(new VectorChunk(file.getFilename() + "#" + ++ordinal, title.replaceFirst("^# +", ""),
                            section, text));
                }
            }
        }
        if (sourceChunks.isEmpty()) {
            throw new IllegalStateException("没有可导入的本地 Markdown 语料。");
        }
        chunks = List.copyOf(sourceChunks);
        embeddingIdentity = settings.embeddingIdentity();
        generation = fingerprint(embeddingIdentity, chunks);
    }

    @Override
    public void run(ApplicationArguments args) {
        transaction.executeWithoutResult(status -> {
            jdbc.sql("SELECT pg_advisory_xact_lock(hashtext('project2.rag-mvp.corpus'))")
                    .query((rs, row) -> true).single();
            jdbc.sql("""
                    CREATE TABLE IF NOT EXISTS rag_mvp_chunks (
                        generation text NOT NULL,
                        chunk_id text NOT NULL,
                        source_title text NOT NULL,
                        section_title text NOT NULL,
                        body text NOT NULL,
                        embedding_model text NOT NULL,
                        embedding vector(1024) NOT NULL,
                        PRIMARY KEY (generation, chunk_id)
                    )
                    """).update();
            uploads.createSchema();
            int stored = jdbc.sql("SELECT count(*) FROM rag_mvp_chunks WHERE generation = :generation")
                    .param("generation", generation).query(Integer.class).single();
            if (stored != chunks.size()) {
                VectorChunk.insertAll(jdbc, models, generation, embeddingIdentity, chunks);
            }
            lexical.publish(jdbc, generation, null);
            lexical.publish(jdbc, uploads.generation(), null);
        });
        ready = true;
    }

    @Override
    public List<Document> retrieve(Query query) {
        return timedRetrieve(query).documents();
    }

    Retrieval timedRetrieve(Query query) {
        if (!ready) {
            throw new IllegalStateException("语料索引正在初始化。");
        }
        long embeddingStart = System.nanoTime();
        var embedding = models.embed(List.of(query.text()), true).getFirst();
        long embeddingNanos = System.nanoTime() - embeddingStart;
        String vector = VectorChunk.asVector(embedding);
        return Objects.requireNonNull(reads.execute(status -> {
            long searchStart = System.nanoTime();
            var documents = jdbc.sql("""
                    SELECT chunk_id, source_title, section_title, body,
                           1 - (embedding <=> CAST(:vector AS vector)) AS similarity
                    FROM rag_mvp_chunks
                    WHERE generation IN (:generation, :documentGeneration)
                    ORDER BY embedding <=> CAST(:vector AS vector), chunk_id
                    LIMIT :limit
                    """)
                    .param("vector", vector).param("generation", generation)
                    .param("documentGeneration", uploads.generation()).param("limit", RECALL_LIMIT)
                    .query((rs, row) -> Document.builder()
                            .id(rs.getString("chunk_id")).text(rs.getString("body"))
                            .metadata(Map.of("title", rs.getString("source_title"),
                                    "section", rs.getString("section_title")))
                            .score(rs.getDouble("similarity")).build()).list();
            var candidates = new HashMap<String, Document>();
            for (var document : documents) {
                candidates.put(document.getId(), document);
            }
            var keyword = lexical.find(query.text(), generation, uploads.generation(),
                    uploads.activeVersionIds(), RECALL_LIMIT);
            for (var document : keyword) {
                candidates.putIfAbsent(document.getId(), document);
            }
            var scores = new HashMap<String, Double>();
            for (var list : List.of(keyword, documents)) {
                for (int i = 0; i < list.size(); i++) {
                    scores.merge(list.get(i).getId(), 1.0 / (61 + i), Double::sum);
                }
            }
            documents = scores.entrySet().stream()
                    .sorted(Map.Entry.<String, Double>comparingByValue(Comparator.reverseOrder())
                            .thenComparing(Map.Entry.comparingByKey()))
                    .limit(RECALL_LIMIT)
                    .map(entry -> {
                        var source = candidates.get(entry.getKey());
                        return Document.builder().id(source.getId()).text(source.getText())
                                .metadata(source.getMetadata()).score(entry.getValue() * 30.5).build();
                    }).toList();
            long searchNanos = System.nanoTime() - searchStart;
            var sources = uploads.sourcesForChunks(documents.stream()
                    .map(document -> Objects.requireNonNull(document).getId()).toList());
            return new Retrieval(documents, sources, embeddingNanos, searchNanos);
        }));
    }

    boolean isReady() {
        return ready;
    }

    long chunkCount() {
        return ready ? chunks.size() + jdbc.sql("SELECT count(*) FROM rag_mvp_chunks WHERE generation = :generation")
                .param("generation", uploads.generation()).query(Long.class).single() : 0;
    }

    private static String fingerprint(String model, List<VectorChunk> chunks) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update((model + "\0" + ModelGateway.DIMENSIONS).getBytes(StandardCharsets.UTF_8));
            for (var chunk : chunks) {
                digest.update(("\0" + chunk.id() + "\0" + chunk.material()).getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(digest.digest());
        }
        catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    record Retrieval(List<Document> documents, Map<String, DocumentIndex.ChunkSource> sources,
            long embeddingNanos, long searchNanos) {}
}
