package io.github.iy88.project2.search;

/** Shared validation for the deployment-owned Elasticsearch index namespace. */
public final class ElasticsearchIndexNames {
    private static final String PREFIX_PATTERN = "rag-chunks-g[a-z0-9][a-z0-9_-]{0,62}-";
    private static final String GENERATION_PATTERN = "[a-z0-9][a-z0-9_-]{0,63}";

    private ElasticsearchIndexNames() {}

    public static String requirePrefix(String prefix) {
        if (prefix == null || !prefix.matches(PREFIX_PATTERN)) {
            throw new IllegalArgumentException(
                    "ELASTICSEARCH_INDEX_PREFIX requires a deployment-specific rag-chunks-g prefix ending in '-'");
        }
        return prefix;
    }

    public static String forGeneration(String prefix, String generation) {
        String validatedPrefix = requirePrefix(prefix);
        if (generation == null || !generation.matches(GENERATION_PATTERN)) {
            throw new IllegalArgumentException("Elasticsearch index generation is invalid");
        }
        String indexName = validatedPrefix + generation;
        if (!indexName.matches("[a-z0-9][a-z0-9_-]{0,199}")) {
            throw new IllegalArgumentException("Elasticsearch index name is invalid");
        }
        return indexName;
    }
}
