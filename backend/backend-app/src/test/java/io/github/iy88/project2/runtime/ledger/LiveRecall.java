package io.github.iy88.project2.runtime.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import co.elastic.clients.transport.rest5_client.low_level.Request;
import io.github.iy88.project2.search.ElasticsearchIndex;
import io.github.iy88.project2.search.ElasticsearchRest;
import io.github.iy88.project2.search.SearchIndex;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

final class LiveRecall implements AutoCloseable {
    private static final String CONTROL = "control";
    private static final String TEXT = "recoveryledger";
    private final String index;
    private final String target;
    private final ElasticsearchRest rest;
    private final ElasticsearchIndex search;
    private boolean created;

    LiveRecall(Properties settings, UUID versionId) {
        var origin = URI.create(settings.getProperty("ELASTICSEARCH_URL"));
        assertThat(origin.getHost()).isIn("127.0.0.1", "[::1]");
        String username = settings.getProperty("ELASTICSEARCH_USERNAME");
        String password = settings.getProperty("ELASTICSEARCH_PASSWORD");
        String prefix = settings.getProperty("ELASTICSEARCH_INDEX_PREFIX");
        if (prefix == null || !prefix.matches("[a-z0-9][a-z0-9_-]{1,100}-")) {
            throw new IllegalArgumentException("Expected a concrete development index prefix");
        }
        index = prefix + "recovery-it-" + UUID.randomUUID();
        target = versionId.toString();
        rest = new ElasticsearchRest(origin, username, password, 10000);
        search = new ElasticsearchIndex(origin, username, password, 10000);
    }

    void open() {
        assertThat(rest.find(new Request("GET", "/" + index)).isEmpty()).isTrue();
        search.create(index, 3);
        created = true;
        search.write(index, List.of(chunk(target), chunk(CONTROL)));
        search.refresh(index);
    }

    private static SearchIndex.Document chunk(String scope) {
        return new SearchIndex.Document(scope, Map.of("document_kind", "chunk", "chunk_id", scope,
                "scope_key", scope, "material_version_id", scope, "body", TEXT,
                "embedding", new float[]{1, 0, 0}));
    }

    void assertVisible(boolean eligible, boolean expected) {
        // Leave the stale ES document in place and keep both requests non-empty after withdrawal.
        checkBothChannels(List.of(CONTROL, target), List.of(CONTROL, target));
        checkBothChannels(eligible ? List.of(CONTROL, target) : List.of(CONTROL),
                expected ? List.of(CONTROL, target) : List.of(CONTROL));
    }

    private void checkBothChannels(List<String> scopes, List<String> expected) {
        assertThat(search.bm25(index, TEXT, scopes, 4)).extracting(SearchIndex.Hit::chunkId)
                .containsExactlyInAnyOrderElementsOf(expected);
        assertThat(search.knn(index, new float[]{1, 0, 0}, scopes, 4, 16)).extracting(SearchIndex.Hit::chunkId)
                .containsExactlyInAnyOrderElementsOf(expected);
    }

    @Override
    public void close() throws IOException {
        try (rest; search) {
            if (created) {
                assertThat(rest.send(new Request("DELETE", "/" + index)).path("acknowledged").asBoolean()).isTrue();
                assertThat(rest.find(new Request("GET", "/" + index)).isEmpty()).isTrue();
                created = false;
            }
        }
    }
}
