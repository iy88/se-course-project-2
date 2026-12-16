package io.github.iy88.project2.acceptance;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.embedding.EmbeddingSettings;
import io.github.iy88.project2.search.index.ActiveScopeReader;
import io.github.iy88.project2.search.index.GenerationReader;
import io.github.iy88.project2.search.index.IndexWorker;
import java.nio.file.Path;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

// TODO(#78, #79): Remove the test-only CoursePorts and MaterialPorts beans after the integrated
// provider modules expose their production implementations for the acceptance environment.
@Configuration(proxyBeanMethods = false)
@Profile("acceptance")
public class AcceptanceConfiguration {
    @Bean
    AcceptanceFixtureStore acceptanceFixtureStore(JdbcTemplate jdbc) {
        return new AcceptanceFixtureStore(jdbc);
    }

    @Bean
    CoursePorts acceptanceCoursePorts(AcceptanceFixtureStore store) {
        return new AcceptanceCoursePorts(store);
    }

    @Bean
    MaterialPorts acceptanceMaterialPorts(AcceptanceFixtureStore store) {
        return new AcceptanceMaterialPorts(store);
    }

    @Bean
    AcceptanceState acceptanceState() {
        return new AcceptanceState();
    }

    @Bean
    AcceptanceBootstrap acceptanceBootstrap(AcceptanceFixtureStore store, PublicationPort publications,
            IndexWorker worker, JdbcTemplate jdbc, AcceptanceState state,
            ObjectProvider<EmbeddingSettings> embeddingSettings) {
        String directory = System.getenv().getOrDefault("I0203_ACCEPTANCE_DIR",
                "/Users/iy88/Work/SE/issue-81-search-acceptance");
        return new AcceptanceBootstrap(store, publications, worker, jdbc, state, embeddingSettings,
                Path.of(directory));
    }



    @Bean
    AcceptanceBranchController acceptanceBranchController(AcceptanceFixtureStore store,
            ActiveScopeReader scopes, GenerationReader generations,
            ObjectProvider<SearchProjection> projections, ObjectProvider<EmbeddingService> embeddings) {
        return new AcceptanceBranchController(store, scopes, generations, projections, embeddings);
    }
}
