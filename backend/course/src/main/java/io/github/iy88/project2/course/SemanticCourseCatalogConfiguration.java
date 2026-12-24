package io.github.iy88.project2.course;

import io.github.iy88.project2.contracts.semantic.SemanticAccountPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class SemanticCourseCatalogConfiguration {
    @Bean
    SemanticCourseCatalog semanticCourseCatalog(CourseRepository repo, SemanticAccountPort accounts) {
        return new SemanticCourseCatalog(repo, accounts);
    }
}
