package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.IndexMessageCodec;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.message.MessagePublisher;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.outbox.PublishOutcome;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.course.publication.CoursePublicationRuntimeSettings;
import io.github.iy88.project2.notification.ActiveAdministratorReader;
import io.github.iy88.project2.notification.NotificationRegistration;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresNotificationChannels;
import io.github.iy88.project2.postgresql.PostgresNotificationListener;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import io.github.iy88.project2.runtime.outbox.SchedulerOutboxRouteRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class CoursePublicationWakeIT {
    @Test
    void approvalWakesPublisherAndReceiptWakeActivatesWithoutScheduledScans() throws Exception {
        var admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String database = "course_wake_" + suffix;
        String ownerRole = "course_wake_owner_" + suffix;
        String appRole = "course_wake_app_" + suffix;
        String ownerPassword = UUID.randomUUID().toString();
        String appPassword = UUID.randomUUID().toString();
        var adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        try {
            adminJdbc.execute("CREATE ROLE " + ownerRole + " LOGIN PASSWORD '" + ownerPassword + "'");
            adminJdbc.execute("CREATE ROLE " + appRole + " LOGIN PASSWORD '" + appPassword + "'");
            adminJdbc.execute("CREATE DATABASE " + database + " OWNER " + ownerRole);
            var ownerSource = admin.source(database, ownerRole, ownerPassword);
            var owner = new JdbcTemplate(ownerSource);
            new JdbcTemplate(admin.source(database)).execute("CREATE EXTENSION IF NOT EXISTS vector");
            Flyway.configure().dataSource(ownerSource).defaultSchema("public").load().migrate();
            owner.update("""
                    INSERT INTO public.async_runtime_state (singleton, gate_state, recovery_epoch, topology_version)
                    VALUES (true, 'OPEN', ?, 'course-wake-it')
                    """, UUID.randomUUID());
            owner.execute("GRANT USAGE ON SCHEMA public TO " + appRole);
            owner.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO " + appRole);
            owner.execute("REVOKE ALL ON TABLE public.flyway_schema_history FROM " + appRole);
            var appSource = admin.source(database, appRole, appPassword);
            try (var context = context(appSource)) {
                runFlow(context, new JdbcTemplate(appSource));
            }
        } finally {
            adminJdbc.execute("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '" + database + "'");
            adminJdbc.execute("DROP DATABASE IF EXISTS " + database);
            adminJdbc.execute("DROP ROLE IF EXISTS " + appRole + ", " + ownerRole);
        }
    }

    private static void runFlow(AnnotationConfigApplicationContext context, JdbcTemplate jdbc) throws Exception {
        var authoring = context.getBean(CourseAuthoringService.class);
        var reviews = context.getBean(CourseReviewService.class);
        var port = context.getBean(RecordingPort.class);
        var publisher = context.getBean(RecordingPublisher.class);
        var outbox = context.getBean(OutboxStore.class);
        var runtime = context.getBean(RuntimeStateStore.class);
        var source = context.getBean(PGSimpleDataSource.class);
        var transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        var outboxPublisher = new OutboxPublisher(outbox, context.getBean(RecordingPublisher.class),
                new MessageEnvelopeCodec());
        Runnable publishCourse = () -> publishCourse(outboxPublisher, runtime);
        try (var listener = new PostgresNotificationListener(source,
                Map.of(PostgresNotificationChannels.OUTBOX, publishCourse), publishCourse)) {
            listener.start();
            assertThat(listener.awaitReady(Duration.ofSeconds(5))).isTrue();

            var teacher = new CourseSupport.Actor(UUID.randomUUID(), "TEACHER", false);
            var admin = new CourseSupport.Actor(UUID.randomUUID(), "ADMIN", true);
            var created = authoring.create(teacher, new CourseAuthoringService.CreateRequest("唤醒课程", "介绍"));
            UUID courseId = created.courseId();
            authoring.saveStructure(teacher, courseId, new CourseAuthoringService.StructureRequest(0,
                    List.of(new CourseAuthoringService.ChapterInput(null, 0, "第一章",
                            List.of(new CourseAuthoringService.SectionInput(null, 0, "第一节"))))));
            var submitted = reviews.submit(teacher, courseId,
                    new CourseReviewService.Submission("FIRST_PUBLISH", 1, "请审核"));
            var decision = new CourseReviewService.Decision("APPROVE", null, null, false, null);

            // A rolled back approval leaves neither an outbox row nor a notification behind.
            assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
                reviews.decide(admin, submitted.requestId(), decision);
                throw new RollbackMarker();
            })).isInstanceOf(RollbackMarker.class);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM public.async_outbox", Long.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT status FROM public.course_review_request WHERE id = ?",
                    String.class, submitted.requestId())).isEqualTo("OPEN");
            Thread.sleep(300);
            assertThat(publisher.delivered).isEmpty();

            // The committed approval wakes the course publisher through the OUTBOX notification alone.
            var approved = reviews.decide(admin, submitted.requestId(), decision);
            UUID candidateId = approved.publishedContentId();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while ((publisher.delivered.isEmpty()
                    || !"CONFIRMED".equals(publishState(jdbc, publisher.delivered.getFirst().messageId())))
                    && System.nanoTime() < deadline) {
                Thread.sleep(25);
            }
            assertThat(publisher.delivered).hasSize(1);
            MessageEnvelope envelope = publisher.delivered.getFirst();
            assertThat(envelope.kind()).isEqualTo(MessageKind.TASK);
            assertThat(envelope.destination()).isEqualTo(IndexMessageCodec.DESTINATION);
            assertThat(envelope.routingKey()).isEqualTo(IndexMessageCodec.COURSE_ROUTING_KEY);
            var intent = new IndexMessageCodec().decodeIntent(envelope);
            assertThat(intent.candidate().candidateId()).isEqualTo(candidateId);
            assertThat(intent.candidate().subjectId()).isEqualTo(courseId);
            assertThat(intent.expectedPublishedContentId()).isNull();
            assertThat(jdbc.queryForObject("SELECT publish_state FROM public.async_outbox WHERE message_id = ?",
                    String.class, envelope.messageId())).isEqualTo("CONFIRMED");

            // The search provider publishes its post-commit wake; the course slice applies the receipt.
            PublicationPort.Candidate candidate = intent.candidate();
            port.latest(candidate, new PublicationPort.Receipt(new PublicationPort.ExecutionKey(candidate, 1),
                    PublicationPort.Outcome.VERIFIED, new PublicationPort.Verification("generation-1", 1024,
                            "scope-wake", 1, 1, "sha256:verified"), null));
            // IndexPostCommit emits the wake while the completed transaction's resources are still bound.
            transactions.executeWithoutResult(status -> TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            context.publishEvent(new PublicationPort.ReceiptAvailable(candidate));
                        }
                    }));

            assertThat(jdbc.queryForObject("SELECT current_published_content_id FROM public.course WHERE id = ?",
                    UUID.class, courseId)).isEqualTo(candidateId);
            assertThat(jdbc.queryForObject("SELECT publication_epoch FROM public.course WHERE id = ?",
                    Long.class, courseId)).isEqualTo(1L);
            assertThat(publicationStatus(jdbc, candidateId)).isEqualTo("VERIFIED");
            assertThat(snapshotCount(jdbc, courseId, "FIRST_PUBLISH")).isEqualTo(1);
            assertThat(port.visibilityChanges).isEqualTo(1);

            // Replaying the wake is idempotent.
            context.publishEvent(new PublicationPort.ReceiptAvailable(candidate));
            assertThat(snapshotCount(jdbc, courseId, "FIRST_PUBLISH")).isEqualTo(1);
            assertThat(port.visibilityChanges).isEqualTo(1);
        }
    }

    private static String publishState(JdbcTemplate jdbc, UUID messageId) {
        return jdbc.queryForList("SELECT publish_state FROM public.async_outbox WHERE message_id = ?",
                String.class, messageId).stream().findFirst().orElse(null);
    }

    private static void publishCourse(OutboxPublisher publisher, RuntimeStateStore runtime) {
        try {
            var epoch = runtime.current().orElseThrow().recoveryEpoch();
            publisher.publishDue(epoch, SchedulerOutboxRouteRegistry.COURSE_SEARCH, 10, Instant.now());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static String publicationStatus(JdbcTemplate jdbc, UUID contentId) {
        return jdbc.queryForObject("SELECT status FROM public.course_publication WHERE content_id = ?",
                String.class, contentId);
    }

    private static int snapshotCount(JdbcTemplate jdbc, UUID courseId, String event) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM public.course_snapshot WHERE course_id = ? AND event = ?",
                Integer.class, courseId, event);
        return count == null ? 0 : count;
    }

    private static AnnotationConfigApplicationContext context(PGSimpleDataSource source) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("course-wake-it", Map.of(
                "spring.flyway.enabled", "false",
                "spring.jpa.hibernate.ddl-auto", "none",
                "spring.jpa.open-in-view", "false")));
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.register(JpaConfiguration.class, WakeConfiguration.class, CourseRepository.class,
                CourseAuthoringService.class, CourseReviewService.class, CoursePublicationService.class,
                CourseMaintenanceWorkflow.class, JpaRuntimeStateStore.class, PostgresOutboxNotification.class,
                JpaOutboxStore.class, CourseIndexOutbox.class, RecordingPort.class, RecordingPublisher.class);
        context.registerBean(NotificationRegistration.class, () -> mock(NotificationRegistration.class));
        context.registerBean(ActiveAdministratorReader.class, () -> mock(ActiveAdministratorReader.class));
        context.registerBean(WakeSettings.class, () -> new WakeSettings(
                new CoursePublicationRuntimeSettings(20)));
        context.registerBean(CourseAccountNames.class, () -> new CourseAccountNames() {
            @Override
            public Map<UUID, String> displayNames(Collection<UUID> accountIds) {
                Map<UUID, String> names = new HashMap<>();
                for (UUID id : accountIds) {
                    names.put(id, "用户-" + id.toString().substring(0, 8));
                }
                return names;
            }

            @Override
            public boolean eligibleMaintainer(UUID accountId) {
                return true;
            }

            @Override
            public boolean administrator(UUID accountId) {
                return false;
            }
        });
        context.registerBean(MaterialPorts.class, () -> new UnsupportedMaterialPorts());
        context.registerBean(MaterialPorts.CourseActivation.class,
                () -> (MaterialPorts.CourseActivation) targets -> Optional.of(List.of()));
        context.refresh();
        return context;
    }

    record WakeSettings(CoursePublicationRuntimeSettings settings) { }

    static final class RollbackMarker extends RuntimeException { }

    static final class RecordingPublisher implements MessagePublisher {
        final List<MessageEnvelope> delivered = new CopyOnWriteArrayList<>();

        @Override
        public PublishOutcome publish(MessageEnvelope envelope, byte[] encodedEnvelope) {
            delivered.add(envelope);
            return PublishOutcome.CONFIRMED;
        }
    }

    static final class RecordingPort implements PublicationPort {
        private final Map<UUID, Receipt> latest = new HashMap<>();
        int visibilityChanges;

        void latest(Candidate candidate, Receipt receipt) {
            latest.put(candidate.candidateId(), receipt);
        }

        @Override
        public void register(Intent intent) {
            throw new AssertionError("Approval must write the course.search outbox row instead");
        }

        @Override
        public ExecutionKey requestRetry(Candidate candidate, String idempotencyKey) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<Receipt> lockCurrentReceipt(ExecutionKey expected) {
            Receipt receipt = latest.get(expected.candidate().candidateId());
            if (receipt == null || !receipt.execution().equals(expected)) {
                return Optional.empty();
            }
            return Optional.of(receipt);
        }

        @Override
        public Optional<Receipt> lockLatestReceipt(Candidate candidate) {
            Receipt receipt = latest.get(candidate.candidateId());
            if (receipt == null || !receipt.execution().candidate().equals(candidate)) {
                return Optional.empty();
            }
            return Optional.of(receipt);
        }

        @Override
        public void visibilityChanged() {
            visibilityChanges++;
        }

        @Override
        public void retire(RetiredScope retiredScope) {
            throw new UnsupportedOperationException();
        }
    }

    static final class UnsupportedMaterialPorts implements MaterialPorts {
        @Override
        public LogicalFile resolveForDraft(CoursePorts.Subject editor, DraftContext draft, UUID logicalFileId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ConfirmedOriginal resolvePublished(CoursePorts.Subject viewer,
                CoursePorts.SectionReference reference) {
            throw new UnsupportedOperationException();
        }

        @Override
        public FrozenMaterial frozenForIndex(PublicationPort.ExecutionKey execution) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<ActiveMaterial> activeProjection(List<UUID> materialIds) {
            return List.of();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class WakeConfiguration {
        @Bean
        CourseReceiptRecovery courseReceiptRecovery(CoursePublicationService publications, WakeSettings settings) {
            return new CourseReceiptRecovery(publications, settings.settings().receiptBatch());
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackages = {"io.github.iy88.project2.course", "io.github.iy88.project2.postgresql"})
    static class JpaConfiguration {
    }

    private record AdminSettings(String url, String username, String password) {
        static AdminSettings load(Path file) throws IOException {
            var properties = new Properties();
            try (var reader = Files.newBufferedReader(file)) {
                properties.load(reader);
            }
            if (!"dev".equals(properties.getProperty("APP_ENV"))) {
                throw new IllegalArgumentException("The PostgreSQL integration file must set APP_ENV=dev");
            }
            return new AdminSettings(required(properties, "DATABASE_URL"), required(properties, "DATABASE_USERNAME"),
                    required(properties, "DATABASE_PASSWORD"));
        }

        String database() {
            return url.substring(url.lastIndexOf('/') + 1);
        }

        PGSimpleDataSource source(String targetDatabase) {
            return source(targetDatabase, username, password);
        }

        PGSimpleDataSource source(String targetDatabase, String user, String secret) {
            int slash = url.lastIndexOf('/');
            var source = new PGSimpleDataSource();
            source.setUrl(url.substring(0, slash + 1) + targetDatabase);
            source.setUser(user);
            source.setPassword(secret);
            return source;
        }

        private static String required(Properties properties, String key) {
            String value = properties.getProperty(key);
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(key + " is required");
            }
            return value;
        }
    }
}
