package io.github.iy88.project2.acceptance;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.index.ActiveScopeReader;
import io.github.iy88.project2.search.index.GenerationReader;
import io.github.iy88.project2.search.index.IndexWorker;
import java.nio.file.Path;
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
            IndexWorker worker, JdbcTemplate jdbc, AcceptanceState state) {
        String directory = System.getenv("I0203_ACCEPTANCE_DIR");
        if (directory == null || directory.isBlank()) {
            throw new IllegalStateException("Set I0203_ACCEPTANCE_DIR to the prepared acceptance directory");
        }
        return new AcceptanceBootstrap(store, publications, worker, jdbc, state, Path.of(directory));
    }



    @Bean
    AcceptanceBranchController acceptanceBranchController(AcceptanceFixtureStore store,
            ActiveScopeReader scopes, GenerationReader generations,
            SearchProjection projection, EmbeddingService embedding) {
        return new AcceptanceBranchController(store, scopes, generations, projection, embedding);
    }
}
