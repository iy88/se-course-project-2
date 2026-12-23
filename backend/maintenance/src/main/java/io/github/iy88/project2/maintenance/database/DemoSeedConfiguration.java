package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.contracts.semantic.SemanticEventOutbox;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.material.extraction.DefaultMaterialTextExtractor;
import io.github.iy88.project2.material.extraction.MaterialExtractionLimits;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.extraction.MaterialTextExtractor;
import io.github.iy88.project2.material.kernel.MaterialAccounts;
import io.github.iy88.project2.material.review.MaterialFeedbackRevisionRepository;
import io.github.iy88.project2.material.review.MaterialJointReviews;
import io.github.iy88.project2.material.review.MaterialReviewRepository;
import io.github.iy88.project2.material.takedown.MaterialTakedownRepository;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.upload.MaterialObjectRepository;
import io.github.iy88.project2.material.upload.MaterialObjectStorage;
import io.github.iy88.project2.material.upload.MaterialUploadTicketRepository;
import io.github.iy88.project2.material.upload.MaterialUploads;
import io.github.iy88.project2.material.version.MaterialCreateRequestRepository;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialRepository;
import io.github.iy88.project2.material.version.MaterialVersionRepository;
import io.github.iy88.project2.material.version.MaterialVersions;
import io.github.iy88.project2.notification.NotificationRegistration;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import io.github.iy88.project2.search.index.IndexExecutionStore;
import io.github.iy88.project2.search.index.IndexWorkScheduler;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

/**
 * Maintenance-only application wiring for the real course and material review services. It exposes
 * no domain shortcut: the main course seed goes through the same submit and approve services as
 * the normal application.
 */
@Configuration(proxyBeanMethods = false)
@EnableAutoConfiguration
@EnableTransactionManagement
@EntityScan(basePackages = {
        "io.github.iy88.project2.course",
        "io.github.iy88.project2.material",
        "io.github.iy88.project2.postgresql"
})
@ComponentScan(basePackages = "io.github.iy88.project2.course", useDefaultFilters = false,
        includeFilters = @ComponentScan.Filter(type = FilterType.REGEX,
                pattern = "io\\.github\\.iy88\\.project2\\.course\\."
                        + "(CourseRepository|CourseMaintenanceWorkflow)"))
final class DemoSeedConfiguration {
    @Bean
    JdbcTemplate jdbcTemplate(DataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    EntityManager entityManager(EntityManagerFactory entityManagerFactory) {
        return SharedEntityManagerCreator.createSharedEntityManager(entityManagerFactory);
    }

    @Bean
    PlatformTransactionManager transactionManager(EntityManagerFactory entityManagerFactory, DataSource dataSource) {
        var manager = new JpaTransactionManager(entityManagerFactory);
        manager.setDataSource(dataSource);
        return manager;
    }

    @Bean
    RuntimeStateStore runtimeStateStore(EntityManager entities) {
        return new JpaRuntimeStateStore(entities);
    }

    @Bean
    PostgresOutboxNotification postgresOutboxNotification(EntityManager entities) {
        return new PostgresOutboxNotification(entities);
    }

    @Bean
    OutboxStore outboxStore(EntityManager entities, PostgresOutboxNotification notifications,
            PlatformTransactionManager transactions) {
        return new JpaOutboxStore(entities, notifications, transactions);
    }

    @Bean
    SemanticEventOutbox semanticEventOutbox(OutboxStore outbox, RuntimeStateStore runtime, DemoContext context) {
        boolean enabled = Boolean.parseBoolean(context.external.values().getProperty("SEMANTIC_ENABLED", "true"));
        return new SemanticEventOutbox(outbox, runtime, enabled);
    }

    @Bean(destroyMethod = "close")
    IndexWorkScheduler indexWorkScheduler(Clock clock) {
        return new IndexWorkScheduler(clock);
    }

    @Bean
    PublicationPort publicationPort(JdbcTemplate jdbc, Clock clock, RuntimeStateStore runtime,
            IndexWorkScheduler scheduler, ApplicationEventPublisher events) {
        return new IndexExecutionStore(jdbc, clock, runtime, scheduler, events);
    }

    @Bean
    DemoAccountDirectory demoAccountDirectory(DemoContext context) {
        return new DemoAccountDirectory(context);
    }

    @Bean
    NotificationRegistration notificationRegistration(DemoContext context) {
        return intent -> context.notify(intent.subjectType(), intent.subjectId(), intent.eventKey(),
                intent.eventType(), intent.occurredAt(), intent.recipientIds(), intent.transferId());
    }

    @Bean
    FeedbackPorts.FeedbackScope feedbackScope() {
        return (feedbackId, materialId) -> {
            throw new IllegalStateException("The demo seed does not resolve feedback material scopes");
        };
    }

    @Bean
    MaterialExtractionLimits materialExtractionLimits() {
        return new MaterialExtractionLimits(104_857_600L, 268_435_456L, List.of());
    }

    @Bean
    MaterialTextExtractor materialTextExtractor(MaterialExtractionLimits limits) {
        return new DefaultMaterialTextExtractor(limits);
    }

    @Bean
    MaterialObjectStorage materialObjectStorage() {
        return new UnusedMaterialObjectStorage();
    }

    @Bean
    MaterialUploads materialUploads(MaterialObjectRepository objects, MaterialUploadTicketRepository tickets,
            MaterialFileRepository files, MaterialVersionRepository versions, MaterialRepository materials,
            MaterialObjectStorage storage, MaterialExtractions extractions, MaterialTasks tasks) {
        return new MaterialUploads(objects, tickets, files, versions, materials, storage, extractions, tasks,
                104_857_600L, 900L, 300L, 255);
    }

    @Bean
    MaterialVersions materialVersions(MaterialRepository materials, MaterialVersionRepository versions,
            MaterialFileRepository files, MaterialReviewRepository reviews,
            MaterialFeedbackRevisionRepository feedbackRevisions, MaterialTakedownRepository takedowns,
            MaterialCreateRequestRepository createRequests, MaterialUploads uploads,
            MaterialExtractions extractions, MaterialAccounts accounts, FeedbackPorts.FeedbackScope feedbackScope) {
        return new MaterialVersions(materials, versions, files, reviews, feedbackRevisions, takedowns, createRequests,
                uploads, extractions, accounts, feedbackScope, 200, 500);
    }

    private static final class UnusedMaterialObjectStorage implements MaterialObjectStorage {
        @Override
        public String allocateKey(UUID objectId) {
            throw unused();
        }

        @Override
        public SignedUpload signPut(String objectKey, String mediaType, long sizeBytes, Instant expiresAt) {
            throw unused();
        }

        @Override
        public String signDownload(String objectKey, String fileName, Instant expiresAt) {
            return signGet(objectKey, expiresAt);
        }

        @Override
        public String signGet(String objectKey, Instant expiresAt) {
            throw unused();
        }

        @Override
        public ObjectStat stat(String objectKey) throws IOException {
            throw unused();
        }

        @Override
        public void read(String objectKey, long confirmedSize, Consumer<byte[]> consumer) throws IOException {
            throw unused();
        }

        @Override
        public void delete(String objectKey) throws IOException {
            throw unused();
        }

        @Override
        public void put(String objectKey, String mediaType, byte[] content) throws IOException {
            throw unused();
        }

        private static IllegalStateException unused() {
            return new IllegalStateException("The demo seed prepares confirmed files without upload calls");
        }
    }
}
