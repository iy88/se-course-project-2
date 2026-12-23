package io.github.iy88.project2.qa.attachment.oss;

import io.github.iy88.project2.qa.attachment.QaAttachmentStorage;
import io.github.iy88.project2.qa.attachment.QaAttachmentPdfInspector;
import io.github.iy88.project2.qa.attachment.QaAttachmentTasks;
import io.github.iy88.project2.runtime.outbox.SchedulerOutboxRouteContributor;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** Wires the OSS-backed storage adapter and scheduler routes used by the QA attachment slice. */
@Configuration(proxyBeanMethods = false)
public class QaAttachmentConfiguration {
    @Bean(destroyMethod = "close")
    QaAttachmentStorage qaAttachmentStorage(Environment environment) {
        return new OssQaAttachmentStorage(environment);
    }

    @Bean
    QaAttachmentPdfInspector qaAttachmentPdfInspector() {
        return new PdfBoxQaAttachmentPdfInspector();
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "scheduler")
    SchedulerOutboxRouteContributor qaAttachmentCleanupRoutes() {
        return () -> List.of(QaAttachmentTasks.CLEANUP_ROUTE);
    }
}
