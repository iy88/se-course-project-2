package io.github.iy88.project2.feedback;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort.SectionRef;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.feedback.bridge.FeedbackQaBridgeConfiguration;
import io.github.iy88.project2.http.PaginationLimits;
import io.github.iy88.project2.notification.ActiveAdministratorReader;
import io.github.iy88.project2.notification.NotificationInboxService;
import io.github.iy88.project2.notification.NotificationQueryService;
import io.github.iy88.project2.notification.NotificationRegistration;
import io.github.iy88.project2.notification.NotificationRegistrationService;
import io.github.iy88.project2.notification.NotificationViews;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import io.github.iy88.project2.qa.QaFeedbackService;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.stream.JpaAnswerBasisRepository;
import io.github.iy88.project2.qa.stream.JpaContentReader;
import io.github.iy88.project2.qa.stream.StreamPayloadCodec;

import jakarta.persistence.EntityManager;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Shared PostgreSQL fixture and test doubles for the feedback bridge integration test. */
final class Fixture implements AutoCloseable {
    final PGSimpleDataSource source;
    final JdbcTemplate jdbc;
    final AnnotationConfigApplicationContext context;
    final PausingContentReader reader;
    final TestAdmins admins;
    final TestEligibility eligibility;
    final TestActors actors;
    final TransactionTemplate transactions;

    private Fixture(PGSimpleDataSource source, JdbcTemplate jdbc,
            AnnotationConfigApplicationContext context, PausingContentReader reader,
            TestAdmins admins, TestEligibility eligibility, TestActors actors) {
        this.source = source;
        this.jdbc = jdbc;
        this.context = context;
        this.reader = reader;
        this.admins = admins;
        this.eligibility = eligibility;
        this.actors = actors;
        this.transactions = new TransactionTemplate(
                context.getBean(PlatformTransactionManager.class));
    }

    static Fixture open(PGSimpleDataSource source) {
        JdbcTemplate jdbc = new JdbcTemplate(source);
        jdbc.update("INSERT INTO public.async_runtime_state "
                + "(singleton, gate_state, recovery_epoch, topology_version) "
                + "VALUES (true, 'OPEN', ?, 'feedback-bridge-it')", UUID.randomUUID());
        var pausing = new PausingContentReader();
        var admins = new TestAdmins();
        var eligibility = new TestEligibility();
        var actors = new TestActors();
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource(
                "feedback-bridge-it", Map.of(
                        "spring.flyway.enabled", "false",
                        "spring.jpa.hibernate.ddl-auto", "none",
                        "spring.jpa.open-in-view", "false",
                        "spring.jpa.database-platform",
                        "org.hibernate.dialect.PostgreSQLDialect",
                        "spring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access",
                        "false")));
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.registerBean(Clock.class, () -> Clock.systemUTC());
        context.registerBean(StreamPayloadCodec.class, () -> new StreamPayloadCodec());
        context.registerBean(PaginationLimits.class, () -> new PaginationLimits(20));
        context.registerBean(QaPorts.ContentReader.class, () -> pausing);
        context.registerBean(ActiveAdministratorReader.class, () -> admins);
        context.registerBean(FeedbackEligibility.class, () -> eligibility);
        context.registerBean(FeedbackActors.class, () -> actors);
        context.registerBean(FeedbackPorts.TargetEvidence.class,
                () -> (subject, target, materials) -> {
                    throw FeedbackFailure.targetNotFound();
                });
        context.registerBean(FeedbackPorts.TargetDescriptions.class,
                () -> (target, materials) -> new FeedbackPorts.TargetDescription(List.of(), List.of()));
        context.registerBean(FeedbackPorts.MaterialRevisions.class,
                () -> (feedbackId, materialIds) -> List.of());
        context.register(JpaIntegrationConfiguration.class);
        registerByName(context, "io.github.iy88.project2.qa.QaRepository");
        context.register(QaFeedbackService.class, FeedbackQaBridgeConfiguration.class,
                FeedbackRepository.class, FeedbackTargets.class, FeedbackSubmissions.class,
                FeedbackSubmissionStore.class, FeedbackSubmissionWriter.class,
                FeedbackHandling.class, FeedbackQueries.class, QaEvidenceScope.class,
                JpaRuntimeStateStore.class, PostgresOutboxNotification.class, JpaOutboxStore.class);
        registerByName(context, "io.github.iy88.project2.notification.NotificationOutboxRepository");
        context.register(NotificationRegistrationService.class,
                NotificationInboxService.class, NotificationQueryService.class);
        context.refresh();
        EntityManager em = context.getBean(EntityManager.class);
        pausing.delegate(new JpaContentReader(em,
                new JpaAnswerBasisRepository(em, context.getBean(StreamPayloadCodec.class)), mock(MaterialSourcePorts.class)));
        return new Fixture(source, jdbc, context, pausing, admins, eligibility, actors);
    }

    FeedbackSubmissions submissions() {
        return context.getBean(FeedbackSubmissions.class);
    }

    FeedbackHandling handling() {
        return context.getBean(FeedbackHandling.class);
    }

    FeedbackQueries queries() {
        return context.getBean(FeedbackQueries.class);
    }

    QaPorts.FeedbackEvidencePort qaPort() {
        return context.getBean(QaPorts.FeedbackEvidencePort.class);
    }

    QaFeedbackEvidence bridge() {
        return context.getBean(QaFeedbackEvidence.class);
    }

    QaPorts.FeedbackAuthorizer authorizer() {
        return context.getBean(QaPorts.FeedbackAuthorizer.class);
    }

    NotificationRegistration registration() {
        return context.getBean(NotificationRegistration.class);
    }

    NotificationInboxService inbox() {
        return context.getBean(NotificationInboxService.class);
    }

    NotificationQueryService notifications() {
        return context.getBean(NotificationQueryService.class);
    }

    QaSeed seed(UUID owner, String questionText, String answerContent, int citations,
            String state) {
        UUID session = UUID.randomUUID();
        UUID question = UUID.randomUUID();
        UUID answer = UUID.randomUUID();
        jdbc.update("INSERT INTO public.qa_session (id, owner_id, origin_type, origin_snapshot) "
                + "VALUES (?, ?, 'DIRECT', jsonb_build_object('type','DIRECT','titleSnapshots','{}'::jsonb))", session, owner);
        jdbc.update("INSERT INTO public.qa_question_version (id, session_id, question_id, "
                + "version_no, prompt_markdown) VALUES (?, ?, ?, 1, ?)",
                question, session, question, questionText);
        jdbc.update("INSERT INTO public.qa_answer_version (id, session_id, question_version_id, "
                + "version_no, state, failure_code, ended_at) VALUES (?, ?, ?, 1, ?, ?, "
                + "CASE WHEN ? IN ('COMPLETED', 'FAILED') THEN clock_timestamp() ELSE NULL END)",
                answer, session, question, state, "FAILED".equals(state) ? "MODEL_FAILURE" : null,
                state);
        String messageStatus = switch (state) {
            case "COMPLETED" -> "COMPLETED";
            case "FAILED" -> "FAILED";
            default -> "STREAMING";
        };
        jdbc.update("INSERT INTO public.qa_llm_message (message_id, role, message_status, "
                + "content, thinking, source, answer_version_id, sealed_at) "
                + "VALUES (?, 'ASSISTANT', ?, ?, ?, 'ASSISTANT_OUTPUT', ?, "
                + "CASE WHEN ? IN ('COMPLETED', 'FAILED') THEN clock_timestamp() ELSE NULL END)",
                answer, messageStatus, answerContent, "内部思考：先核对定义。", answer, state);
        List<CitationSeed> citationSeeds = new ArrayList<>();
        for (int index = 0; index < citations; index++) {
            CitationSeed citation = insertCitation(answer, index);
            citationSeeds.add(citation);
        }
        return new QaSeed(session, question, answer, List.copyOf(citationSeeds),
                questionText, answerContent);
    }

    private CitationSeed insertCitation(UUID answer, int ordinal) {
        UUID owner = UUID.randomUUID();
        UUID material = UUID.randomUUID();
        UUID version = UUID.randomUUID();
        UUID file = UUID.randomUUID();
        UUID citation = UUID.randomUUID();
        int storedOrdinal = ordinal * 2;
        jdbc.update("INSERT INTO public.material (id, name, current_maintainer_id, created_by) "
                + "VALUES (?, ?, ?, ?)", material, "示例资料 " + ordinal, owner, owner);
        jdbc.update("INSERT INTO public.material_version (id, material_id, version_no, "
                + "version_status, created_by) VALUES (?, ?, 1, 'EDITING', ?)",
                version, material, owner);
        jdbc.update("INSERT INTO public.material_file (id, version_id, upload_id, file_name, "
                + "media_type, size_bytes, upload_status, extraction_status) "
                + "VALUES (?, ?, ?, 'notes.pdf', 'application/pdf', 0, 'CONFIRMED', 'READY')",
                file, version, UUID.randomUUID());
        jdbc.update("INSERT INTO public.qa_citation (citation_id, answer_version_id, material_id, "
                + "material_version_id, material_file_id, title_snapshot, file_name_snapshot, "
                + "course_title_snapshot, locator_snapshot, ordinal) VALUES (?, ?, ?, ?, ?, ?, "
                + "'notes.pdf', '示例课程', CAST(? AS jsonb), ?)", citation, answer, material,
                version, file, "示例资料 " + ordinal,
                "[{\"unitRef\":\"PAGE/p=3\",\"start\":null,\"end\":null}]", storedOrdinal);
        jdbc.update("INSERT INTO public.qa_answer_basis (answer_version_id, material_version_id, "
                + "material_id) VALUES (?, ?, ?)", answer, version, material);
        return new CitationSeed(citation, material, version, file);
    }

    long revision(UUID feedbackId) {
        Long revision = jdbc.queryForObject("SELECT feedback_revision FROM public.feedback "
                + "WHERE feedback_id = ?", Long.class, feedbackId);
        return revision == null ? 0 : revision;
    }

    int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    UUID outbox(UUID feedbackId, String eventKey) {
        return jdbc.queryForObject("SELECT id FROM public.notification_outbox "
                + "WHERE subject_type = 'FEEDBACK' AND subject_id = ? AND event_key = ?",
                UUID.class, feedbackId, eventKey);
    }

    List<UUID> recipients(UUID outboxId) {
        String raw = jdbc.queryForObject("SELECT array_to_string(recipient_ids, ',') "
                + "FROM public.notification_outbox WHERE id = ?", String.class, outboxId);
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        return java.util.Arrays.stream(raw.split(",")).map(UUID::fromString).toList();
    }

    void deliver(UUID outboxId, int dispatchNo) {
        transactions.executeWithoutResult(status -> inbox().deliver(outboxId, dispatchNo));
    }

    NotificationViews.SiteNotification notification(UUID recipientId, UUID feedbackId,
            String eventType) {
        return notifications().list(recipientId, false, 1, 100).items().stream()
                .filter(item -> item.subjectId().equals(feedbackId)
                        && eventType.equals(item.eventType()))
                .findFirst().orElseThrow();
    }

    void awaitBlockedLockedUpdate(String like) throws InterruptedException {
        awaitBlocked("wait_event_type = 'Lock' AND query LIKE ?", like);
    }

    void awaitBlockedLockedQuery(String like) throws InterruptedException {
        awaitBlocked("wait_event_type = 'Lock' AND query ILIKE ?", like);
    }

    private void awaitBlocked(String condition, String like) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            Integer blocked = jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity "
                    + "WHERE datname = current_database() AND state = 'active' AND "
                    + condition, Integer.class, like);
            if (blocked != null && blocked > 0) {
                return;
            }
            TimeUnit.MILLISECONDS.sleep(20);
        }
        throw new AssertionError("Expected a blocked statement matching " + like);
    }

    @Override
    public void close() {
        reader.clearPause();
        context.close();
    }
    private static void registerByName(AnnotationConfigApplicationContext context, String name) {
        try {
            context.register(Class.forName(name));
        } catch (ClassNotFoundException failure) {
            throw new IllegalStateException(failure);
        }
    }
}

record QaSeed(UUID session, UUID question, UUID answer, List<CitationSeed> citations,
        String questionText, String answerContent) { }

record CitationSeed(UUID citationId, UUID materialId, UUID versionId, UUID fileId) { }

final class TestAdmins implements ActiveAdministratorReader {
    final Set<UUID> active = ConcurrentHashMap.newKeySet();
    volatile boolean unavailable;

    @Override
    public Set<UUID> listActiveAdministratorIds() {
        if (unavailable) {
            throw new Unavailable(null);
        }
        return Set.copyOf(active);
    }
}

final class TestEligibility implements FeedbackEligibility {
    final Set<UUID> eligible = ConcurrentHashMap.newKeySet();
    volatile boolean unavailable;

    @Override
    public boolean eligibleHandler(UUID accountId) {
        if (unavailable) {
            throw new Unavailable(null);
        }
        return eligible.contains(accountId);
    }
}

final class TestActors implements FeedbackActors {
    final Map<UUID, Actor> actors = new ConcurrentHashMap<>();

    void put(UUID accountId, String name, String role) {
        actors.put(accountId, new Actor(accountId, name, role, accountId + "@example.test"));
    }

    @Override
    public Optional<Actor> find(UUID accountId) {
        return Optional.ofNullable(actors.get(accountId));
    }
}

final class PausingContentReader implements QaPorts.ContentReader {
    private volatile QaPorts.ContentReader delegate;
    private volatile CountDownLatch entered;
    private volatile CountDownLatch release;

    void delegate(QaPorts.ContentReader next) {
        this.delegate = next;
    }

    void pauseOnCitationsByAnswer(CountDownLatch entered, CountDownLatch release) {
        this.entered = entered;
        this.release = release;
    }

    void clearPause() {
        this.entered = null;
        this.release = null;
    }

    private QaPorts.ContentReader target() {
        QaPorts.ContentReader current = delegate;
        if (current == null) {
            throw new IllegalStateException("Content reader is not ready");
        }
        return current;
    }

    @Override
    public List<QaPorts.CitationRecord> citationsByAnswer(UUID answerVersionId) {
        CountDownLatch gate = entered;
        CountDownLatch open = release;
        if (gate != null) {
            entered = null;
            release = null;
            gate.countDown();
            try {
                if (!open.await(15, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Paused binding was not released");
                }
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(failure);
            }
        }
        return target().citationsByAnswer(answerVersionId);
    }

    @Override
    public List<SectionRef> sentCourseSources(List<UUID> ids) {
        return target().sentCourseSources(ids);
    }

    @Override
    public List<QaPorts.CitationRecord> sentSources(UUID answerVersionId) {
        return target().sentSources(answerVersionId);
    }

    @Override
    public Optional<QaPorts.CitationRecord> citation(UUID citationId) {
        return target().citation(citationId);
    }

    @Override
    public List<QaPorts.CitationRecord> citationsByIds(Collection<UUID> citationIds) {
        return target().citationsByIds(citationIds);
    }

    @Override
    public QaPorts.AnswerContent readAnswerContent(UUID answerVersionId) {
        return target().readAnswerContent(answerVersionId);
    }

}

@TestConfiguration(proxyBeanMethods = false)
@EnableAutoConfiguration
@EntityScan(basePackages = {"io.github.iy88.project2.qa",
        "io.github.iy88.project2.feedback", "io.github.iy88.project2.notification",
        "io.github.iy88.project2.postgresql"})
class JpaIntegrationConfiguration {
}

record AdminSettings(String url, String username, String password) {
    static AdminSettings load(Path file) throws IOException {
        var properties = new Properties();
        try (var reader = Files.newBufferedReader(file)) {
            properties.load(reader);
        }
        if (!"dev".equals(properties.getProperty("APP_ENV"))) {
            throw new IllegalArgumentException("The PostgreSQL integration file must set APP_ENV=dev");
        }
        return new AdminSettings(required(properties, "DATABASE_URL"),
                required(properties, "DATABASE_USERNAME"),
                required(properties, "DATABASE_PASSWORD"));
    }

    String database() {
        return url.substring(url.lastIndexOf('/') + 1);
    }

    PGSimpleDataSource source(String targetDatabase) {
        int slash = url.lastIndexOf('/');
        var source = new PGSimpleDataSource();
        source.setUrl(url.substring(0, slash + 1) + targetDatabase);
        source.setUser(username);
        source.setPassword(password);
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
