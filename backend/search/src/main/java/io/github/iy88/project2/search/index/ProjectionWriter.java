package io.github.iy88.project2.search.index;

import io.github.iy88.project2.search.SearchFailure;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.SearchIndex;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class ProjectionWriter {
    private static final int BATCH = 50;
    private final SearchProjection projection;

    public ProjectionWriter(SearchProjection projection) {
        this.projection = projection;
    }

    void requireExisting(String index) {
        if (!projection.exists(index)) {
            throw new SearchFailure(SearchFailure.Kind.UNAVAILABLE, "active projection needs recovery");
        }
    }

    public SearchProjection.Manifest write(IndexAttempt attempt, String generation, String index,
            int dimensions, String scope, List<IndexDocument> documents, List<float[]> vectors) {
        return write(attempt, generation, index, dimensions, scope, documents, vectors, () -> { });
    }

    SearchProjection.Manifest write(IndexAttempt attempt, String generation, String index,
            int dimensions, String scope, List<IndexDocument> documents, List<float[]> vectors, Runnable progress) {
        if (projection == null) {
            throw new SearchFailure(SearchFailure.Kind.UNAVAILABLE, "search projection unavailable");
        }
        if (documents.size() != vectors.size()) {
            throw new IllegalArgumentException("Projection documents and vectors differ");
        }
        progress.run();
        projection.ensureIndex(index, dimensions);
        List<SearchIndex.Document> batch = new ArrayList<>(BATCH);
        for (int position = 0; position < documents.size(); position++) {
            IndexDocument document = documents.get(position);
            batch.add(new SearchIndex.Document(document.documentId(generation, scope),
                    document.fields(attempt, generation, scope, vectors.get(position))));
            if (batch.size() == BATCH) {
                progress.run();
                projection.write(index, List.copyOf(batch));
                batch.clear();
            }
        }
        if (!batch.isEmpty()) {
            progress.run();
            projection.write(index, List.copyOf(batch));
        }
        String digest = IndexDocumentBuilder.digest(documents);
        progress.run();
        projection.write(index, List.of(manifest(attempt, generation, scope, documents.size(), digest)));
        progress.run();
        projection.refresh(index);
        progress.run();
        SearchProjection.Manifest manifest = projection.verify(index, scope);
        if (manifest.chunkCount() != documents.size() || manifest.documentCount() != documents.size()
                || !digest.equals(manifest.chunkDigest())) {
            throw new SearchFailure(SearchFailure.Kind.RESPONSE, "projection verification mismatch");
        }
        return manifest;
    }

    private static SearchIndex.Document manifest(IndexAttempt attempt, String generation, String scope,
            int count, String digest) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("document_kind", "manifest");
        fields.put("chunk_id", "manifest");
        fields.put("scope_key", scope);
        fields.put("build_attempt", attempt.attempt());
        fields.put("model_generation", generation);
        fields.put("subject_id", attempt.subjectId().toString());
        fields.put("candidate_id", attempt.candidateId().toString());
        fields.put("publication_epoch", attempt.publicationEpoch());
        fields.put("chunk_count", count);
        fields.put("chunk_digest", digest);
        return new SearchIndex.Document(IndexDocument.digest(generation + "|" + scope + "|manifest"),
                fields);
    }
}
