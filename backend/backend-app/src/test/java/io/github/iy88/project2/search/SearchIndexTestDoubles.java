package io.github.iy88.project2.search;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.embedding.EmbeddingSettings;
import io.github.iy88.project2.search.embedding.EmbeddingUnavailable;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Reusable in-memory Elasticsearch/model/domain ports for the real Rabbit and PostgreSQL tests. */
public final class SearchIndexTestDoubles implements AutoCloseable {
    private final FakeSearchProjection projection = new FakeSearchProjection();
    private final CoursePorts coursePorts = mock(CoursePorts.class);
    private final MaterialPorts materialPorts = mock(MaterialPorts.class);
    private final EmbeddingService embedding = mock(EmbeddingService.class);
    private final EmbeddingSettings settings = EmbeddingSettings.derive(
            "search-wake-model", 3, 1_000, "rag-chunks-gwake-");
    private final Map<PublicationPort.Candidate, CoursePorts.FrozenCourse> frozenCourses =
            new ConcurrentHashMap<>();
    private final Map<PublicationPort.Candidate, MaterialPorts.FrozenMaterial> frozenMaterials =
            new ConcurrentHashMap<>();
    private final AtomicInteger embedCalls = new AtomicInteger();
    private final AtomicBoolean failNextEmbedding = new AtomicBoolean();
    private volatile BlockingEmbedding blocking;

    public SearchIndexTestDoubles() {
        when(embedding.settings()).thenReturn(settings);
        when(embedding.forActiveGeneration(any())).thenReturn(embedding);
        when(embedding.embedBatch(any(), any(), anyList(), anyString())).thenAnswer(invocation -> {
            embedCalls.incrementAndGet();
            BlockingEmbedding block = blocking;
            if (block != null) {
                block.entered().countDown();
                if (!block.release().await(15, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("The blocked embedding call was not released");
                }
            }
            if (failNextEmbedding.compareAndSet(true, false)) {
                throw new EmbeddingUnavailable("EMBEDDING_TEST_UNAVAILABLE", null);
            }
            List<String> texts = invocation.getArgument(2);
            List<float[]> vectors = texts.stream()
                    .map(value -> new float[] {0.1f, 0.2f, 0.3f}).toList();
            return new EmbeddingService.Result("test-request", 1L, 2L, vectors);
        });
        when(coursePorts.frozenForIndex(any())).thenAnswer(invocation -> {
            PublicationPort.ExecutionKey key = invocation.getArgument(0);
            return frozenCourses.get(key.candidate());
        });
        when(materialPorts.frozenForIndex(any())).thenAnswer(invocation -> {
            PublicationPort.ExecutionKey key = invocation.getArgument(0);
            return frozenMaterials.get(key.candidate());
        });
    }

    public FakeSearchProjection projection() {
        return projection;
    }

    public EmbeddingSettings settings() {
        return settings;
    }

    public EmbeddingService embedding() {
        return embedding;
    }

    public CoursePorts coursePorts() {
        return coursePorts;
    }

    public MaterialPorts materialPorts() {
        return materialPorts;
    }

    public int embedCalls() {
        return embedCalls.get();
    }

    public void failNextEmbedding() {
        failNextEmbedding.set(true);
    }

    public CountDownLatch blockNextEmbedding() {
        var release = new CountDownLatch(1);
        var entered = new CountDownLatch(1);
        blocking = new BlockingEmbedding(entered, release);
        return entered;
    }

    public void releaseEmbedding() {
        BlockingEmbedding block = blocking;
        if (block != null) {
            block.release().countDown();
            blocking = null;
        }
    }

    public CourseSpec registerCourse(String label) {
        UUID courseId = UUID.randomUUID();
        UUID contentId = UUID.randomUUID();
        UUID sectionId = UUID.randomUUID();
        String digest = "sha256:course-" + courseId;
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.COURSE, courseId, contentId, 1,
                digest);
        String name = "课程 " + label + " " + courseId;
        String body = "课程正文唯一短语 " + label + " " + courseId;
        frozenCourses.put(candidate, new CoursePorts.FrozenCourse(
                new CoursePorts.ActiveCourseIdentity(courseId, contentId, 1), name, "简介 " + label, 1,
                digest, null, List.of(new CoursePorts.IndexSection(UUID.randomUUID(), "章节 " + label,
                        sectionId, "小节 " + label, body))));
        return new CourseSpec(candidate, name, body);
    }

    public MaterialSpec registerMaterial(String label) {
        UUID materialId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        String digest = "sha256:material-" + versionId;
        String fingerprint = "files-" + versionId;
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, materialId, versionId, 1,
                digest);
        String name = "资料 " + label + " " + versionId;
        String text = "资料正文唯一短语 " + label + " " + versionId;
        UUID fileId = UUID.randomUUID();
        var source = new MaterialPorts.ActiveMaterial(materialId, versionId, 1L, 1, fingerprint, name);
        frozenMaterials.put(candidate, new MaterialPorts.FrozenMaterial(source, 1L, digest,
                List.of(new MaterialPorts.Block(UUID.randomUUID(), fileId, 1, "1.1", text))));
        return new MaterialSpec(candidate, 1L, fingerprint, name, text);
    }

    public void reset() {
        releaseEmbedding();
        projection.clear();
        frozenCourses.clear();
        frozenMaterials.clear();
        embedCalls.set(0);
        failNextEmbedding.set(false);
    }

    @Override
    public void close() {
        releaseEmbedding();
    }

    private record BlockingEmbedding(CountDownLatch entered, CountDownLatch release) { }

    public record CourseSpec(PublicationPort.Candidate candidate, String name, String body) {
        public PublicationPort.Intent intent() {
            return new PublicationPort.Intent(candidate, null, null, null);
        }
    }

    public record MaterialSpec(PublicationPort.Candidate candidate, long sourceRevision,
            String fileSetFingerprint, String name, String body) {
        public PublicationPort.Intent intent() {
            return new PublicationPort.Intent(candidate, null, sourceRevision, fileSetFingerprint);
        }

        public PublicationPort.RetiredScope retired(String scope) {
            return new PublicationPort.RetiredScope(candidate, scope);
        }
    }

    public static final class FakeSearchProjection implements SearchProjection {
        private final Map<String, Map<String, Map<String, Object>>> indexes = new ConcurrentHashMap<>();

        @Override
        public synchronized void ensureIndex(String index, int dimensions) {
            indexes.computeIfAbsent(index, key -> new LinkedHashMap<>());
        }

        @Override
        public synchronized boolean exists(String index) {
            return indexes.containsKey(index);
        }

        @Override
        public synchronized void write(String index, List<SearchIndex.Document> documents) {
            Map<String, Map<String, Object>> target = indexes.computeIfAbsent(index, key -> new LinkedHashMap<>());
            for (SearchIndex.Document document : documents) {
                target.put(document.id(), new LinkedHashMap<>(document.fields()));
            }
        }

        @Override
        public void refresh(String index) {
        }

        @Override
        public List<Hit> bm25(String index, Query query) {
            return List.of();
        }

        @Override
        public List<Hit> knn(String index, Query query) {
            return List.of();
        }

        @Override
        public synchronized Manifest verify(String index, String scope) {
            Map<String, Map<String, Object>> documents = indexes.get(index);
            if (documents == null) {
                throw new SearchFailure(SearchFailure.Kind.RESPONSE, "index is missing");
            }
            List<Map<String, Object>> scoped = documents.values().stream()
                    .filter(fields -> scope.equals(fields.get("scope_key"))).toList();
            List<Map<String, Object>> manifests = scoped.stream()
                    .filter(fields -> "manifest".equals(fields.get("document_kind"))).toList();
            if (scoped.isEmpty() || manifests.size() != 1) {
                throw new SearchFailure(SearchFailure.Kind.RESPONSE, "scope requires one manifest");
            }
            Map<String, Object> manifest = manifests.getFirst();
            int chunkCount = ((Number) manifest.get("chunk_count")).intValue();
            String digest = (String) manifest.get("chunk_digest");
            if (chunkCount < 0 || digest == null || scoped.size() != chunkCount + 1) {
                throw new SearchFailure(SearchFailure.Kind.RESPONSE, "manifest and scope count differ");
            }
            List<String> lines = new ArrayList<>();
            for (Map<String, Object> fields : scoped) {
                if (!"manifest".equals(fields.get("document_kind"))) {
                    lines.add(fields.get("chunk_id") + ":" + fields.get("document_digest"));
                }
            }
            lines.sort(String::compareTo);
            if (!digestLines(lines).equals(digest)) {
                throw new SearchFailure(SearchFailure.Kind.RESPONSE, "scope document digest differs");
            }
            return new Manifest(chunkCount, digest, chunkCount);
        }

        @Override
        public synchronized int deleteScope(String index, String scope) {
            Map<String, Map<String, Object>> documents = indexes.get(index);
            if (documents == null) {
                return 0;
            }
            List<String> removed = documents.entrySet().stream()
                    .filter(entry -> scope.equals(entry.getValue().get("scope_key")))
                    .map(Map.Entry::getKey).toList();
            removed.forEach(documents::remove);
            return removed.size();
        }

        public synchronized int documentCount(String index, String scope) {
            Map<String, Map<String, Object>> documents = indexes.get(index);
            if (documents == null) {
                return 0;
            }
            return (int) documents.values().stream()
                    .filter(fields -> scope.equals(fields.get("scope_key"))).count();
        }

        public synchronized void clear() {
            indexes.clear();
        }

        private static String digestLines(List<String> lines) {
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                        .digest(String.join("\n", lines).getBytes(StandardCharsets.UTF_8)));
            } catch (NoSuchAlgorithmException failure) {
                throw new IllegalStateException(failure);
            }
        }
    }
}
