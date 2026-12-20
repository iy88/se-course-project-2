package io.github.iy88.project2;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.search.SearchIndex;
import io.github.iy88.project2.search.index.ElasticsearchGenerationCleanup;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class SearchConfigurationTest {
    private static final String[] SETTINGS = {
        "ELASTICSEARCH_URL=http://127.0.0.1:1", "ELASTICSEARCH_USERNAME=synthetic",
        "ELASTICSEARCH_PASSWORD=synthetic", "ELASTICSEARCH_TIMEOUT_MS=500",
        "ELASTICSEARCH_INDEX_PREFIX=rag-chunks-gtest-"
    };

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(SearchConfiguration.class)
            .withBean(javax.sql.DataSource.class, () -> org.mockito.Mockito.mock(javax.sql.DataSource.class));

    @ParameterizedTest
    @ValueSource(strings = {"ELASTICSEARCH_URL", "ELASTICSEARCH_USERNAME", "ELASTICSEARCH_PASSWORD",
        "ELASTICSEARCH_TIMEOUT_MS", "ELASTICSEARCH_INDEX_PREFIX"})
    void failsWhenRequiredSettingIsMissing(String key) {
        String[] settings = Arrays.stream(SETTINGS).filter(entry -> !entry.startsWith(key + "="))
                .toArray(String[]::new);
        runner.withPropertyValues("APP_ROLE=worker").withPropertyValues(settings).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining(key);
        });
    }

    @Test
    void reportsMalformedUrlWithoutLoggingIt() {
        runner.withPropertyValues(SETTINGS).withPropertyValues("ELASTICSEARCH_URL=https://[secret")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseMessage("ELASTICSEARCH_URL must be a valid HTTP(S) origin");
                });
    }

    @Test
    void createsSearchClientWithUnreachableElasticsearch() {
        runner.withPropertyValues(SETTINGS).run(context -> assertThat(context).hasSingleBean(SearchIndex.class));
    }

    @Test
    void createsGenerationCleanupOnlyForTheWorkerRole() {
        runner.withPropertyValues(SETTINGS).withPropertyValues("APP_ROLE=worker")
                .run(context -> assertThat(context).hasSingleBean(ElasticsearchGenerationCleanup.class));
        runner.withPropertyValues(SETTINGS).withPropertyValues("APP_ROLE=api")
                .run(context -> assertThat(context).doesNotHaveBean(ElasticsearchGenerationCleanup.class));
        runner.withPropertyValues(SETTINGS).withPropertyValues("APP_ROLE=scheduler")
                .run(context -> assertThat(context).doesNotHaveBean(ElasticsearchGenerationCleanup.class));
    }
}
