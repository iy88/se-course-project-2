package io.github.iy88.project2;

import io.github.iy88.project2.search.ElasticsearchIndex;
import java.net.URI;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
class SearchConfiguration {
    @Bean
    ElasticsearchIndex searchIndex(Environment environment) {
        String url = environment.getRequiredProperty("ELASTICSEARCH_URL");
        URI endpoint;
        try {
            endpoint = URI.create(url);
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("ELASTICSEARCH_URL must be a valid HTTP(S) origin");
        }
        return new ElasticsearchIndex(endpoint, environment.getRequiredProperty("ELASTICSEARCH_USERNAME"),
                environment.getRequiredProperty("ELASTICSEARCH_PASSWORD"),
                environment.getRequiredProperty("ELASTICSEARCH_TIMEOUT_MS", Integer.class));
    }
}
