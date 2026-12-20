package io.github.iy88.project2.course.publication;

import io.github.iy88.project2.course.CoursePublicationService;
import io.github.iy88.project2.course.CourseReceiptRecovery;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** Wires the worker-only course receipt recovery listener. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
class CoursePublicationConfiguration {
    @Bean
    CoursePublicationRuntimeSettings coursePublicationRuntimeSettings(Environment environment) {
        return CoursePublicationRuntimeSettings.from(environment);
    }

    @Bean
    CourseReceiptRecovery courseReceiptRecovery(CoursePublicationService publications,
            CoursePublicationRuntimeSettings settings) {
        return new CourseReceiptRecovery(publications, settings.receiptBatch());
    }
}
