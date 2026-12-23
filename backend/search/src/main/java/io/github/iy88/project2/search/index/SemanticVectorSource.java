package io.github.iy88.project2.search.index;

import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Search owns the exact-scope vector read. No Elasticsearch or embedding provider is used. */
public class SemanticVectorSource implements SemanticSourcePort {
    private static final int MAX_PAGE_SIZE = 1000;
    private static final String SNAPSHOT = """
            FROM search_vector_snapshot s
            WHERE s.kind = 'COURSE' AND s.subject_id = ? AND s.candidate_id = ? AND s.publication_epoch = ?
              AND s.model_generation = ? AND s.input_digest = ?
            """;

    private static final String MANIFEST_SELECT = """
            SELECT i.index_scope, i.input_digest, COALESCE(i.projection_dimensions, i.vector_dimensions) AS projection_dimensions,
                   COALESCE(i.projection_document_count, i.expected_document_count) AS expected_count,
                   COALESCE(i.projection_digest, i.verification_digest) AS verified_digest
            """;

    private final JdbcTemplate jdbc;
    private final RuntimeStateStore runtime;
    private final IndexGenerationStore generations;
    private final SemanticCourseCatalogPort courses;
    private final ActiveScopeReader scopes;

    public SemanticVectorSource(JdbcTemplate jdbc, RuntimeStateStore runtime, IndexGenerationStore generations,
            SemanticCourseCatalogPort courses, ActiveScopeReader scopes) {
        this.jdbc = jdbc;
        this.runtime = runtime;
        this.generations = generations;
        this.courses = courses;
        this.scopes = scopes;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public String currentGeneration() {
        return openEpoch().flatMap(ignored -> generations.active()).map(IndexGeneration::generation).orElse(null);
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Optional<SourceManifestRef> freezePublishedVectorManifest(UUID courseId, String modelGeneration) {
        Optional<UUID> epoch = openEpoch();
        if (epoch.isEmpty() || !activeGeneration(modelGeneration)) {
            throw new SourceManifestUnavailable();
        }
        var active = courses.readCurrent(List.of(courseId));
        if (active.isEmpty()) {
            return Optional.empty();
        }
        var course = active.getFirst();
        var expected = new ActiveScopeReader.ExpectedScope(course.contentId(), course.publicationEpoch());
        var scope = scopes.verifiedScopes(PublicationPort.Kind.COURSE, Map.of(courseId, expected)).get(courseId);
        if (scope == null || !modelGeneration.equals(scope.modelGeneration())) {
            throw new SourceManifestUnavailable();
        }
        Verified verified = findVerified(courseId, course.contentId(), course.publicationEpoch(), modelGeneration,
                scope.indexScope());
        var identity = new SourceManifestRef(courseId, course.contentId(), course.publicationEpoch(),
                modelGeneration, epoch.get() + ":" + verified.scope(), "", verified.count(), verified.dimensions());
        var summary = summarize(identity, verified);
        if (!summary.matches(verified)) {
            throw new SourceManifestUnavailable();
        }
        return Optional.of(new SourceManifestRef(courseId, course.contentId(), course.publicationEpoch(),
                modelGeneration, identity.manifestId(), summary.vectorDigest(), verified.count(),
                verified.dimensions()));
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SourcePage readFrozenVectorPage(SourceManifestRef ref, String cursor, int limit) {
        if (limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("Invalid semantic vector page size");
        }
        String lastKey = decodeCursor(ref, cursor);
        String epochPrefix = openEpoch().orElseThrow(SourceManifestUnavailable::new) + ":";
        if (!activeGeneration(ref.modelGeneration()) || !ref.manifestId().startsWith(epochPrefix)) {
            throw new SourceManifestUnavailable();
        }
        Verified verified = findVerified(ref.courseId(), ref.contentId(), ref.publicationEpoch(),
                ref.modelGeneration(), ref.manifestId().substring(epochPrefix.length()));
        if (verified.dimensions() != ref.dimensions() || verified.count() != ref.expectedChunkCount()) {
            throw new SourceManifestUnavailable();
        }
        Summary summary = summarize(ref, verified);
        if (!summary.matches(verified) || !summary.vectorDigest().equals(ref.manifestDigest())) {
            throw new SourceManifestUnavailable();
        }
        if (!lastKey.isEmpty() && !Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 " + SNAPSHOT + " AND s.chunk_key = ?)", Boolean.class,
                ref.courseId(), ref.contentId(), ref.publicationEpoch(), ref.modelGeneration(),
                verified.inputDigest(), lastKey))) {
            throw new SourceManifestUnavailable();
        }
        List<SourceChunk> rows = jdbc.query("""
                SELECT s.chunk_key, s.projection_document->>'documentKind' AS kind,
                       s.locator->>'chapterId' AS chapter, s.locator->>'sectionId' AS section,
                       s.embedding::text AS vector_text
                """ + SNAPSHOT + " AND s.chunk_key COLLATE \"C\" > ? ORDER BY s.chunk_key COLLATE \"C\" LIMIT ?",
                (row, index) -> chunk(row.getString("chunk_key"), row.getString("kind"), row.getString("chapter"),
                        row.getString("section"), row.getString("vector_text"), ref.dimensions()),
                ref.courseId(), ref.contentId(), ref.publicationEpoch(), ref.modelGeneration(), verified.inputDigest(),
                lastKey, limit + 1);
        boolean complete = rows.size() <= limit;
        List<SourceChunk> page = complete ? List.copyOf(rows) : List.copyOf(rows.subList(0, limit));
        return new SourcePage(ref, page, complete ? null : encodeCursor(ref, page.getLast().chunkKey()), complete);
    }

    private Verified findVerified(UUID courseId, UUID contentId, long publicationEpoch, String modelGeneration,
            String scope) {
        return jdbc.query(MANIFEST_SELECT + """
                FROM search_index_attempt i
                WHERE i.kind = 'COURSE' AND i.subject_id = ? AND i.candidate_id = ? AND i.publication_epoch = ?
                  AND COALESCE(i.projection_generation, i.model_generation) = ? AND i.index_scope = ? AND i.status = 'VERIFIED'
                """, (row, index) -> new Verified(row.getString("index_scope"), row.getString("input_digest"),
                row.getInt("projection_dimensions"), row.getInt("expected_count"), row.getString("verified_digest")),
                courseId, contentId, publicationEpoch, modelGeneration, scope)
                .stream().findFirst().orElseThrow(SourceManifestUnavailable::new);
    }

    private Summary summarize(SourceManifestRef ref, Verified verified) {
        // The search proof binds keys to inputs. The semantic proof also binds locators and stored vectors.
        return jdbc.queryForObject("""
                SELECT count(*) AS actual_count,
                       count(*) FILTER (WHERE s.vector_dimensions <> ?) AS incorrect_dims,
                       encode(sha256(convert_to(COALESCE(string_agg(s.chunk_key || ':' ||
                           encode(sha256(convert_to(s.text_content, 'UTF8')), 'hex'),
                           chr(10) ORDER BY s.chunk_key COLLATE "C"), ''), 'UTF8')), 'hex') AS input_digest,
                       encode(sha256(convert_to(COALESCE(string_agg(s.chunk_key || ':' ||
                           encode(sha256(convert_to(jsonb_build_array(s.locator,
                               s.projection_document->>'documentKind', s.embedding::text)::text, 'UTF8')), 'hex'),
                           chr(10) ORDER BY s.chunk_key COLLATE "C"), ''), 'UTF8')), 'hex') AS vector_digest
                """ + SNAPSHOT, (row, index) -> new Summary(row.getLong("actual_count"),
                row.getLong("incorrect_dims"), row.getString("input_digest"), row.getString("vector_digest")),
                verified.dimensions(), ref.courseId(), ref.contentId(), ref.publicationEpoch(), ref.modelGeneration(),
                verified.inputDigest());
    }

    private Optional<UUID> openEpoch() {
        return runtime.current().filter(state -> state.gateState() == AsyncRuntimeState.GateState.OPEN)
                .map(AsyncRuntimeState::recoveryEpoch);
    }

    private boolean activeGeneration(String generation) {
        return generations.active().filter(active -> active.generation().equals(generation)).isPresent();
    }

    private static SourceChunk chunk(String key, String kind, String chapter, String section, String vector,
            int dimensions) {
        List<Float> values = new ArrayList<>(dimensions);
        try {
            if (kind == null || vector == null || !vector.startsWith("[") || !vector.endsWith("]")) {
                throw new SourceManifestUnavailable();
            }
            String[] entries = vector.substring(1, vector.length() - 1).split(",", -1);
            if (entries.length != dimensions) {
                throw new SourceManifestUnavailable();
            }
            for (String entry : entries) {
                float value = Float.parseFloat(entry);
                if (!Float.isFinite(value)) {
                    throw new SourceManifestUnavailable();
                }
                values.add(value);
            }
            Locator locator = new Locator(chapter == null ? null : UUID.fromString(chapter),
                    section == null ? null : UUID.fromString(section));
            return new SourceChunk(key, kind, locator, IndexDocument.digest(vector), List.copyOf(values));
        } catch (IllegalArgumentException malformed) {
            throw new SourceManifestUnavailable();
        }
    }

    private static String encodeCursor(SourceManifestRef ref, String key) {
        String payload = IndexDocument.digest(ref.toString()) + ":" + key;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8));
    }

    private static String decodeCursor(SourceManifestRef ref, String cursor) {
        if (cursor == null) {
            return "";
        }
        try {
            String decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            String prefix = IndexDocument.digest(ref.toString()) + ":";
            if (decoded.startsWith(prefix) && decoded.length() > prefix.length()) {
                return decoded.substring(prefix.length());
            }
        } catch (IllegalArgumentException malformed) {
            throw new SourceManifestUnavailable();
        }
        throw new SourceManifestUnavailable();
    }

    private record Verified(String scope, String inputDigest, int dimensions, int count, String digest) { }

    private record Summary(long count, long incorrectDimensions, String inputDigest, String vectorDigest) {
        boolean matches(Verified verified) {
            return count == verified.count() && count > 0 && incorrectDimensions == 0
                    && inputDigest.equals(verified.digest());
        }
    }
}
