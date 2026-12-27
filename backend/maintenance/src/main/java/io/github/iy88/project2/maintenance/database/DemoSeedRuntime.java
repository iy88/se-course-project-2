package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.contracts.semantic.SemanticEventOutbox;
import io.github.iy88.project2.course.CourseIndexOutbox;
import io.github.iy88.project2.course.CourseReviewService;
import io.github.iy88.project2.course.PracticeService;
import io.github.iy88.project2.material.access.MaterialPortsImpl;
import io.github.iy88.project2.material.extraction.DefaultMaterialImageExtractor;
import io.github.iy88.project2.material.extraction.MaterialExtractionBlockImageRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionBlockRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionImageRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.review.MaterialFeedbackRevisionRepository;
import io.github.iy88.project2.material.review.MaterialJointReviews;
import io.github.iy88.project2.material.review.MaterialReviewRepository;
import io.github.iy88.project2.material.takedown.MaterialTakedownRepository;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.upload.MaterialObjectRepository;
import io.github.iy88.project2.material.upload.MaterialUploadTicketRepository;
import io.github.iy88.project2.material.version.MaterialCreateRequestRepository;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialRepository;
import io.github.iy88.project2.material.version.MaterialVersionRepository;

import java.util.Map;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Builds a small maintenance application context around the existing review services. */
final class DemoSeedRuntime implements AutoCloseable {
    private final AnnotationConfigApplicationContext context;

    private DemoSeedRuntime(AnnotationConfigApplicationContext context) {
        this.context = context;
    }

    static DemoSeedRuntime open(DemoContext demo) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("demo-seed", Map.of(
                "spring.flyway.enabled", "false",
                "spring.jpa.hibernate.ddl-auto", "none",
                "spring.jpa.open-in-view", "false",
                "spring.jpa.database-platform", "org.hibernate.dialect.PostgreSQLDialect",
                "spring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access", "false")));
        context.registerBean(DemoContext.class, () -> demo);
        context.registerBean(PGSimpleDataSource.class, () -> demo.dataSource);
        context.register(DemoSeedConfiguration.class, CourseReviewService.class, CourseIndexOutbox.class, PracticeService.class,
                MaterialTasks.class, MaterialExtractions.class, MaterialJointReviews.class,
                MaterialPortsImpl.class, MaterialRepository.class, MaterialVersionRepository.class,
                MaterialFileRepository.class, MaterialReviewRepository.class, MaterialExtractionRepository.class,
                MaterialExtractionBlockRepository.class, MaterialExtractionImageRepository.class,
                MaterialExtractionBlockImageRepository.class, DefaultMaterialImageExtractor.class,
                MaterialObjectRepository.class, MaterialUploadTicketRepository.class,
                MaterialFeedbackRevisionRepository.class, MaterialTakedownRepository.class,
                MaterialCreateRequestRepository.class);
        context.refresh();
        return new DemoSeedRuntime(context);
    }

    TransactionTemplate transactions() {
        return new TransactionTemplate(transactionManager());
    }

    PlatformTransactionManager transactionManager() {
        return context.getBean(PlatformTransactionManager.class);
    }

    void refreshDraft() {
        // Bulk revision increments bypass the JPA persistence context inside this single seed transaction.
        context.getBean(jakarta.persistence.EntityManager.class).clear();
    }

    CourseReviewService reviews() {
        return context.getBean(CourseReviewService.class);
    }

    PracticeService practices() {
        return context.getBean(PracticeService.class);
    }

    SemanticEventOutbox semanticEvents() {
        return context.getBean(SemanticEventOutbox.class);
    }

    @Override
    public void close() {
        context.close();
    }
}
