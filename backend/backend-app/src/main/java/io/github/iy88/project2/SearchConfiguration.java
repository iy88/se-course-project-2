package io.github.iy88.project2;

import io.github.iy88.project2.search.ElasticsearchIndex;
import io.github.iy88.project2.search.ElasticsearchIndexNames;
import io.github.iy88.project2.search.ElasticsearchProjection;
import io.github.iy88.project2.search.ElasticsearchRest;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.index.ElasticsearchGenerationCleanup;
import java.net.URI;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
class SearchConfiguration {
    @Bean
    SearchProjection searchProjection(Environment environment) {
        URI endpoint = endpoint(environment);
        return new ElasticsearchProjection(endpoint, environment.getRequiredProperty("ELASTICSEARCH_USERNAME"),
                environment.getRequiredProperty("ELASTICSEARCH_PASSWORD"),
                environment.getRequiredProperty("ELASTICSEARCH_TIMEOUT_MS", Integer.class));
    }

    @Bean
    ElasticsearchIndex searchIndex(Environment environment) {
        URI endpoint = endpoint(environment);
        return new ElasticsearchIndex(endpoint, environment.getRequiredProperty("ELASTICSEARCH_USERNAME"),
                environment.getRequiredProperty("ELASTICSEARCH_PASSWORD"),
                environment.getRequiredProperty("ELASTICSEARCH_TIMEOUT_MS", Integer.class));
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
    ElasticsearchGenerationCleanup generationCleanup(Environment environment, DataSource database) {
        String prefix = ElasticsearchIndexNames.requirePrefix(
                environment.getRequiredProperty("ELASTICSEARCH_INDEX_PREFIX"));
        var rest = new ElasticsearchRest(endpoint(environment),
                environment.getRequiredProperty("ELASTICSEARCH_USERNAME"),
                environment.getRequiredProperty("ELASTICSEARCH_PASSWORD"),
                environment.getRequiredProperty("ELASTICSEARCH_TIMEOUT_MS", Integer.class));
        return new ElasticsearchGenerationCleanup(database, rest, prefix);
    }

    private static URI endpoint(Environment environment) {
        String url = environment.getRequiredProperty("ELASTICSEARCH_URL");
        URI endpoint;
        try {
            endpoint = URI.create(url);
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("ELASTICSEARCH_URL must be a valid HTTP(S) origin");
        }
        return endpoint;
    }
}
