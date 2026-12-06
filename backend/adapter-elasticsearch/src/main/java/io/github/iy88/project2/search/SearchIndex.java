package io.github.iy88.project2.search;

import java.util.List;
import java.util.Map;

/** Search projection used by material publishing and Q&A recall. */
public interface SearchIndex {
    /** Creates one concrete index. An existing index is reported as a request failure. */
    void create(String index, int dimensions);

    /**
     * Upserts one batch using caller-assigned stable IDs and the mapped projection fields.
     * An item failure can leave successful items written. Retrying the same batch uses the same IDs.
     */
    void write(String index, List<Document> documents);

    void refresh(String index);

    List<Hit> bm25(String index, String text, List<String> scopes, int limit);

    List<Hit> knn(String index, float[] vector, List<String> scopes, int limit, int candidates);

    record Document(String id, Map<String, ?> fields) {
    }

    record Hit(String documentId, String chunkId, double score) {
    }
}
