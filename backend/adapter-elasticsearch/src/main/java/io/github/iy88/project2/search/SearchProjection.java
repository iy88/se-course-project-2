package io.github.iy88.project2.search;

import java.util.List;
import java.util.Set;

/** Course and material projection used by index execution and hybrid retrieval. */
public interface SearchProjection {

    /** Creates the index when missing and verifies the existing vector dimension when present. */
    void ensureIndex(String index, int dimensions);

    boolean exists(String index);

    void write(String index, List<SearchIndex.Document> documents);

    void refresh(String index);

    List<Hit> bm25(String index, Query query);

    List<Hit> knn(String index, Query query);

    /** Reads the manifest and exact scope count after a refresh. */
    Manifest verify(String index, String scope);

    /** Deletes every document in one exact scope and returns the deleted count. */
    int deleteScope(String index, String scope);

    record Query(Set<String> documentKinds, List<String> scopes, String modelGeneration,
            String text, float[] vector, int limit, int candidates, String sectionId) {
        public Query(Set<String> documentKinds, List<String> scopes, String modelGeneration,
                String text, float[] vector, int limit, int candidates) {
            this(documentKinds, scopes, modelGeneration, text, vector, limit, candidates, null);
        }

        public Query {
            documentKinds = Set.copyOf(documentKinds);
            scopes = List.copyOf(scopes);
            if (documentKinds.isEmpty() || scopes.isEmpty() || modelGeneration == null
                    || modelGeneration.isBlank() || limit < 1 || candidates < limit) {
                throw new IllegalArgumentException("Search projection query fields are invalid");
            }
        }
    }

    record Hit(String documentId, String chunkId, String documentKind, String courseId, String contentId,
            String sectionId, String materialId, String materialVersionId, String title, String body,
            String sectionTitle, String sourceKind, String sourceLocator, double score) { }

    record Manifest(int chunkCount, String chunkDigest, int documentCount) { }
}
