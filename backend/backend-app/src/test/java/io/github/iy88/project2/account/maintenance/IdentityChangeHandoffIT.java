package io.github.iy88.project2.account.maintenance;

import static io.github.iy88.project2.notification.runtime.NotificationDatabaseFixture.withIsolatedDatabase;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rabbitmq.client.Channel;
import io.github.iy88.project2.account.kernel.AccountEntity;
import io.github.iy88.project2.account.kernel.AccountIdentityChangeService;
import io.github.iy88.project2.account.kernel.AccountIdentityEvents;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.AccountStatus;
import io.github.iy88.project2.account.kernel.IdentityChangeContract;
import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.course.CourseAccountEligibility;
import io.github.iy88.project2.course.CourseAccountNames;
import io.github.iy88.project2.course.CourseFailure;
import io.github.iy88.project2.course.CourseMaintenanceService;
import io.github.iy88.project2.feedback.FeedbackActors;
import io.github.iy88.project2.feedback.FeedbackEligibility;
import io.github.iy88.project2.feedback.FeedbackHandling;
import io.github.iy88.project2.notification.ActiveAdministratorReader;
import io.github.iy88.project2.postgresql.JpaConsumerReceiptStore;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import io.github.iy88.project2.postgresql.SpringTransactionRunner;
import io.github.iy88.project2.rabbitmq.OutboxRabbitTransport;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.hibernate.jpa.HibernatePersistenceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.annotation.PersistenceExceptionTranslationPostProcessor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.support.PersistenceAnnotationBeanPostProcessor;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

/** Real PostgreSQL and RabbitMQ coverage for identity.changed.course/feedback handoff. */
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
@EnabledIfSystemProperty(named = "it.testRabbitPort", matches = "[0-9]+")
class IdentityChangeHandoffIT {
    @Test
    void rollbackPartialReplayNotificationsIndependenceRestartAndLateConvergence() throws Exception {
        withIsolatedDatabase("identity_handoff_it_", (source, epoch) -> {
            var jdbc = new JdbcTemplate(source);
            var context = context(source);
            try {
                runScenario(context, jdbc, source);
            } finally {
                context.close();
            }
        });
    }

    private static void runScenario(AnnotationConfigApplicationContext context, JdbcTemplate jdbc,
            PGSimpleDataSource source) throws Exception {
        UUID admin = UUID.randomUUID();
        UUID teacher = UUID.randomUUID();
        UUID student = UUID.randomUUID();
        insertAccount(jdbc, admin, "admin@example.test", "ADMIN", "APPROVED", "ENABLED");
        insertAccount(jdbc, teacher, "teacher@example.test", "TEACHER", "APPROVED", "ENABLED");
        insertAccount(jdbc, student, "student@example.test", "STUDENT", "NONE", "ENABLED");
        UUID courseA = UUID.fromString("00000000-0000-4000-8000-000000000010");
        UUID courseB = UUID.fromString("00000000-0000-4000-8000-000000000020");
        // The failing object sorts before the healthy one so a partial attempt always proves
        // that one object's failure does not stop the remaining objects from being processed.
        UUID itemB = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
        UUID itemA = UUID.fromString("00000000-0000-4000-8000-0000000000b2");
        insertCourse(jdbc, courseA, itemA, teacher, admin, "课程甲");
        insertCourse(jdbc, courseB, itemB, teacher, admin, "课程乙");
        UUID feedbackId = UUID.randomUUID();
        UUID sectionId = UUID.randomUUID();
        UUID contentId = UUID.randomUUID();
        insertFeedback(jdbc, feedbackId, teacher, student, courseA, contentId, sectionId);
        var evidence = context.getBean(TestEvidence.class);
        evidence.maintainers(sectionId, List.of(teacher));

        var em = context.getBean(EntityManager.class);
        var events = context.getBean(AccountIdentityEvents.class);
        var transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        verifyRollback(context, jdbc, transactions, em, events, teacher, admin);

        Instant occurredAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        transactions.executeWithoutResult(status -> {
            AccountEntity target = em.find(AccountEntity.class, teacher);
            AccountEntity actor = em.find(AccountEntity.class, admin);
            target.changeStatus(AccountStatus.DISABLED, occurredAt);
            events.statusChange(target, actor, AccountStatus.ENABLED, " 停用原因 ", occurredAt);
        });
        UUID changeId = jdbc.queryForObject("""
                SELECT change_id FROM public.identity_change WHERE account_id = ? ORDER BY occurred_at DESC LIMIT 1
                """, UUID.class, teacher);
        assertRegistered(jdbc, changeId, teacher, "ACCOUNT_DISABLED", "停用原因");

        var client = rabbitClient();
        try (var connection = client.newConnection(); var channel = connection.createChannel()) {
            declareQueues(channel);
            channel.queuePurge(IdentityChangeContract.COURSE_QUEUE);
            channel.queuePurge(IdentityChangeContract.FEEDBACK_QUEUE);
            installFailOnceCourseTrigger(jdbc, itemB);
            publishPending(context, client);
            var messaging = messaging(context, client);
            try {
                messaging.start();
                await("feedback completes while course fails partially", Duration.ofSeconds(20), () ->
                        count(jdbc, "SELECT count(*) FROM public.identity_change_delivery "
                                + "WHERE change_id = ? AND consumer = 'FEEDBACK' AND delivery_status = 'COMPLETED'",
                                changeId) == 1
                                && count(jdbc, "SELECT count(*) FROM public.feedback WHERE feedback_id = ? "
                                + "AND assignee_id IS NULL", feedbackId) == 1
                                && count(jdbc, "SELECT count(*) FROM public.course_maintenance_item "
                                + "WHERE id = ? AND assignee_id IS NULL", itemA) == 1
                                && count(jdbc, "SELECT count(*) FROM public.course_maintenance_item "
                                + "WHERE id = ? AND assignee_id = ?", itemB, teacher) == 1);
                assertThat(count(jdbc, "SELECT count(*) FROM public.identity_change_delivery "
                        + "WHERE change_id = ? AND consumer = 'COURSE' AND delivery_status = 'COMPLETED'",
                        changeId)).isZero();
                assertThat(count(jdbc, "SELECT count(*) FROM public.event_consumer_receipt "
                        + "WHERE event_or_task_id = ? AND consumer_name = 'identity.changed.feedback' "
                        + "AND scope_key = 'root' AND receipt_state = 'COMPLETED'", changeId)).isOne();
                assertThat(count(jdbc, "SELECT count(*) FROM public.event_consumer_receipt "
                        + "WHERE event_or_task_id = ? AND consumer_name = 'identity.changed.course' "
                        + "AND scope_key = ?", changeId, courseA.toString())).isOne();
                assertThat(count(jdbc, "SELECT count(*) FROM public.course_maintenance_event WHERE item_id = ?",
                        itemA)).isOne();
                assertThat(count(jdbc, "SELECT count(*) FROM public.course_maintenance_event WHERE item_id = ?",
                        itemB)).isZero();

                jdbc.execute("DROP TRIGGER sk_identity_fail_course ON public.course_maintenance_event");
                jdbc.execute("DROP FUNCTION public.sk_identity_fail_course()");
                await("course replays remaining object and completes source", Duration.ofSeconds(20), () ->
                        count(jdbc, "SELECT count(*) FROM public.identity_change_delivery "
                                + "WHERE change_id = ? AND delivery_status = 'COMPLETED'", changeId) == 2
                                && count(jdbc, "SELECT count(*) FROM public.course_maintenance_item "
                                + "WHERE id = ? AND assignee_id IS NULL", itemB) == 1);
                assertThat(count(jdbc, "SELECT count(*) FROM public.course_maintenance_event WHERE item_id = ?",
                        itemA)).isOne();
                assertThat(count(jdbc, "SELECT count(*) FROM public.course_maintenance_event WHERE item_id = ?",
                        itemB)).isOne();
                assertThat(count(jdbc, "SELECT count(*) FROM public.event_consumer_receipt "
                        + "WHERE event_or_task_id = ? AND receipt_state = 'COMPLETED'", changeId)).isEqualTo(5);
                assertThat(count(jdbc, "SELECT count(*) FROM public.notification_outbox")).isEqualTo(3);
                assertThat(count(jdbc, "SELECT count(*) FROM public.async_outbox "
                        + "WHERE source_type = 'notification_intent' AND destination = 'project2.task' "
                        + "AND routing_key = 'notification.inbox'")).isEqualTo(3);
                assertThat(count(jdbc, "SELECT count(*) FROM public.async_outbox "
                        + "WHERE source_type = 'identity_change' AND publish_state = 'CONFIRMED'")).isEqualTo(2);
            } finally {
                messaging.close();
            }
            awaitLateConvergenceAndRestart(context, jdbc, source, client);
        }
    }

    private static void awaitLateConvergenceAndRestart(AnnotationConfigApplicationContext context,
            JdbcTemplate jdbc, PGSimpleDataSource source,
            com.rabbitmq.client.ConnectionFactory client) throws Exception {
        UUID admin = UUID.randomUUID();
        insertAccount(jdbc, admin, "admin2@example.test", "ADMIN", "APPROVED", "ENABLED");
        UUID teacher = UUID.randomUUID();
        insertAccount(jdbc, teacher, "teacher2@example.test", "TEACHER", "APPROVED", "ENABLED");
        UUID student = UUID.randomUUID();
        insertAccount(jdbc, student, "student2@example.test", "STUDENT", "NONE", "ENABLED");
        UUID courseId = UUID.fromString("00000000-0000-4000-8000-000000000030");
        UUID itemId = UUID.randomUUID();
        insertCourse(jdbc, courseId, itemId, teacher, admin, "迟到课程");
        UUID feedbackId = UUID.randomUUID();
        UUID sectionId = UUID.randomUUID();
        UUID contentId = UUID.randomUUID();
        insertFeedback(jdbc, feedbackId, teacher, student, courseId, contentId, sectionId);
        context.getBean(TestEvidence.class).maintainers(sectionId, List.of(teacher));
        var em = context.getBean(EntityManager.class);
        var events = context.getBean(AccountIdentityEvents.class);
        var transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        transactions.executeWithoutResult(status -> {
            AccountEntity target = em.find(AccountEntity.class, teacher);
            AccountEntity actor = em.find(AccountEntity.class, admin);
            target.changeStatus(AccountStatus.DISABLED, Instant.now());
            events.statusChange(target, actor, AccountStatus.ENABLED, "停用后立即恢复", Instant.now());
        });
        UUID changeId = jdbc.queryForObject("""
                SELECT change_id FROM public.identity_change WHERE account_id = ? ORDER BY occurred_at DESC LIMIT 1
                """, UUID.class, teacher);
        // Simulate a later legal state change before this handoff is processed.
        jdbc.update("UPDATE public.account SET account_status = 'ENABLED' WHERE id = ?", teacher);
        publishPending(context, client);
        var messaging = messaging(context, client);
        try {
            messaging.start();
            await("restart replays pending outbox and converges current state", Duration.ofSeconds(20), () ->
                    count(jdbc, "SELECT count(*) FROM public.identity_change_delivery "
                            + "WHERE change_id = ? AND delivery_status = 'COMPLETED'", changeId) == 2);
            assertThat(jdbc.queryForObject("SELECT assignee_id FROM public.course_maintenance_item "
                    + "WHERE id = ?", UUID.class, itemId)).isEqualTo(teacher);
            assertThat(jdbc.queryForObject("SELECT assignee_id FROM public.feedback WHERE feedback_id = ?",
                    UUID.class, feedbackId)).isEqualTo(teacher);
            assertThat(count(jdbc, "SELECT count(*) FROM public.course_maintenance_event WHERE item_id = ?",
                    itemId)).isZero();
            assertThat(count(jdbc, "SELECT count(*) FROM public.notification_outbox")).isEqualTo(3);
        } finally {
            messaging.close();
        }
    }

    private static void verifyRollback(AnnotationConfigApplicationContext context, JdbcTemplate jdbc,
            TransactionTemplate transactions, EntityManager em, AccountIdentityEvents events, UUID teacher,
            UUID admin) {
        long changes = count(jdbc, "SELECT count(*) FROM public.identity_change");
        long deliveries = count(jdbc, "SELECT count(*) FROM public.identity_change_delivery");
        long outbox = count(jdbc, "SELECT count(*) FROM public.async_outbox");
        jdbc.execute("""
                CREATE FUNCTION public.sk_identity_fail_delivery() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    RAISE EXCEPTION 'synthetic delivery failure';
                END
                $$""");
        jdbc.execute("""
                CREATE TRIGGER sk_identity_fail_delivery BEFORE INSERT ON public.identity_change_delivery
                FOR EACH ROW EXECUTE FUNCTION public.sk_identity_fail_delivery()""");
        try {
            assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
                AccountEntity target = em.find(AccountEntity.class, teacher);
                AccountEntity actor = em.find(AccountEntity.class, admin);
                target.changeStatus(AccountStatus.DISABLED, Instant.now());
                events.statusChange(target, actor, AccountStatus.ENABLED, "回滚", Instant.now());
            })).isInstanceOf(RuntimeException.class);
        } finally {
            jdbc.execute("DROP TRIGGER sk_identity_fail_delivery ON public.identity_change_delivery");
            jdbc.execute("DROP FUNCTION public.sk_identity_fail_delivery()");
        }
        assertThat(jdbc.queryForObject("SELECT account_status FROM public.account WHERE id = ?", String.class,
                teacher)).isEqualTo("ENABLED");
        assertThat(count(jdbc, "SELECT count(*) FROM public.identity_change")).isEqualTo(changes);
        assertThat(count(jdbc, "SELECT count(*) FROM public.identity_change_delivery")).isEqualTo(deliveries);
        assertThat(count(jdbc, "SELECT count(*) FROM public.async_outbox")).isEqualTo(outbox);
    }

    private static void assertRegistered(JdbcTemplate jdbc, UUID changeId, UUID teacher, String changeType,
            String reason) {
        assertThat(jdbc.queryForObject("SELECT account_id FROM public.identity_change WHERE change_id = ?",
                UUID.class, changeId)).isEqualTo(teacher);
        assertThat(jdbc.queryForObject("SELECT change_type FROM public.identity_change WHERE change_id = ?",
                String.class, changeId)).isEqualTo(changeType);
        assertThat(jdbc.queryForObject("SELECT reason FROM public.identity_change WHERE change_id = ?",
                String.class, changeId)).isEqualTo(reason);
        assertThat(jdbc.queryForList("""
                SELECT consumer FROM public.identity_change_delivery WHERE change_id = ? ORDER BY consumer
                """, String.class, changeId)).containsExactly("COURSE", "FEEDBACK");
        assertThat(count(jdbc, """
                SELECT count(*) FROM public.identity_change_delivery WHERE change_id = ?
                  AND delivery_status = 'PENDING' AND dispatch_no = 1 AND execution_epoch = 0 AND attempts = 0
                """, changeId)).isEqualTo(2);
        assertThat(count(jdbc, """
                SELECT count(*) FROM public.async_outbox WHERE source_type = 'identity_change'
                  AND kind = 'EVENT' AND event_or_task_id = ? AND source_id = ?
                  AND payload_ref = ? AND dispatch_no = 1
                """, changeId, teacher, changeId.toString())).isEqualTo(2);
        assertThat(count(jdbc, """
                SELECT count(*) FROM public.async_outbox WHERE event_or_task_id = ?
                  AND destination = 'identity.changed.course' AND routing_key = 'identity.changed.course.0'
                """, changeId)).isOne();
        assertThat(count(jdbc, """
                SELECT count(*) FROM public.async_outbox WHERE event_or_task_id = ?
                  AND destination = 'identity.changed.feedback' AND routing_key = 'identity.changed.feedback.0'
                """, changeId)).isOne();
    }

    private static void publishPending(AnnotationConfigApplicationContext context,
            com.rabbitmq.client.ConnectionFactory client) throws Exception {
        var publish = new CachingConnectionFactory(client);
        publish.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        publish.setPublisherReturns(true);
        try {
            var outbox = new OutboxPublisher(context.getBean(OutboxStore.class),
                    new OutboxRabbitTransport(new RabbitPublisher(publish), Duration.ofSeconds(5)),
                    new MessageEnvelopeCodec());
            var epoch = context.getBean(RuntimeStateStore.class).current().orElseThrow().recoveryEpoch();
            for (var route : IdentityChangeContract.ROUTES) {
                outbox.publishDue(epoch, route, 20, Instant.now());
            }
        } finally {
            publish.destroy();
        }
    }

    private static IdentityChangeMessaging messaging(AnnotationConfigApplicationContext context,
            com.rabbitmq.client.ConnectionFactory client) {
        var consume = new CachingConnectionFactory(client);
        return new IdentityChangeMessaging(context.getBean(RuntimeStateStore.class),
                context.getBean(ConsumerReceiptStore.class),
                context.getBean(TransactionRunner.class), context.getBean(AccountIdentityChangeService.class),
                context.getBean(CourseMaintenanceService.class), context.getBean(FeedbackHandling.class),
                Clock.systemUTC(), consume, IdentityChangeMessaging.Limits.defaults());
    }

    private static com.rabbitmq.client.ConnectionFactory rabbitClient() {
        var client = new com.rabbitmq.client.ConnectionFactory();
        client.setHost("127.0.0.1");
        client.setPort(Integer.getInteger("it.testRabbitPort"));
        client.setUsername("guest");
        client.setPassword("guest");
        client.setAutomaticRecoveryEnabled(false);
        client.setConnectionTimeout(3000);
        return client;
    }

    private static void declareQueues(Channel channel) throws Exception {
        channel.exchangeDeclare("project2.event", "topic", true);
        for (IdentityChangeContract.Consumer consumer : IdentityChangeContract.CONSUMERS) {
            channel.queueDeclare(consumer.queue(), true, false, false, null);
            channel.queueBind(consumer.queue(), "project2.event", consumer.routingKey());
        }
    }

    private static void installFailOnceCourseTrigger(JdbcTemplate jdbc, UUID itemId) {
        jdbc.execute("""
                CREATE FUNCTION public.sk_identity_fail_course() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.item_id = '%s' THEN
                        RAISE EXCEPTION 'synthetic course failure';
                    END IF;
                    RETURN NEW;
                END
                $$""".formatted(itemId));
        jdbc.execute("""
                CREATE TRIGGER sk_identity_fail_course BEFORE INSERT ON public.course_maintenance_event
                FOR EACH ROW EXECUTE FUNCTION public.sk_identity_fail_course()""");
    }

    private static void insertAccount(JdbcTemplate jdbc, UUID id, String email, String role, String qualification,
            String accountStatus) {
        jdbc.update("""
                INSERT INTO public.account (id, email_normalized, display_name, password_hash, email_verified_at,
                    role, teacher_qualification_status, account_status)
                VALUES (?, ?, ?, 'not-used', clock_timestamp(), ?, ?, ?)
                """, id, email, email, role, qualification, accountStatus);
    }

    private static void insertCourse(JdbcTemplate jdbc, UUID courseId, UUID itemId, UUID teacherId, UUID adminId,
            String name) {
        UUID contentId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();
        jdbc.update("INSERT INTO public.course (id, name, created_by) VALUES (?, ?, ?)",
                courseId, name, adminId);
        jdbc.update("""
                INSERT INTO public.course_content (id, course_id, kind, revision, name, intro)
                VALUES (?, ?, 'DRAFT', 1, ?, '')
                """, contentId, courseId, name);
        jdbc.update("""
                INSERT INTO public.course_review_request (id, course_id, type, status, target_revision,
                    applicant_id, applicant_role, candidate_content_id)
                VALUES (?, ?, 'FIRST_PUBLISH', 'OPEN', 1, ?, 'teacher', ?)
                """, requestId, courseId, teacherId, contentId);
        jdbc.update("""
                INSERT INTO public.course_maintainer (id, course_id, account_id, granted_by)
                VALUES (?, ?, ?, ?)
                """, UUID.randomUUID(), courseId, teacherId, adminId);
        jdbc.update("""
                INSERT INTO public.course_maintenance_item (id, course_id, source_review_request_id, requirement,
                    disposition, status, assignee_id, revision, created_by)
                VALUES (?, ?, ?, '补充内容', 'ASSIGNED', 'OPEN', ?, 1, ?)
                """, itemId, courseId, requestId, teacherId, adminId);
    }

    private static void insertFeedback(JdbcTemplate jdbc, UUID feedbackId, UUID assigneeId, UUID submitterId,
            UUID courseId, UUID contentId, UUID sectionId) {
        String fingerprint = (UUID.randomUUID().toString() + UUID.randomUUID().toString())
                .replace("-", "").substring(0, 64);
        jdbc.update("""
                INSERT INTO public.feedback (feedback_id, submitter_id, target_type, target_id, target_course_id,
                    target_content_id, target_label, feedback_type, feedback_description, feedback_stage,
                    feedback_revision, assignee_id, assignee_name, assignee_role, initial_assignee_id,
                    initial_assignee_name, initial_assignee_role, evidence_fingerprint, conclusion_need_revision,
                    submitted_at, updated_at)
                VALUES (?, ?, 'SECTION', ?, ?, ?, '第一节', 'SECTION_CONTENT', '内容不一致', 'PENDING',
                    1, ?, '处理教师', 'teacher', ?, '处理教师', 'teacher', ?, false, CURRENT_TIMESTAMP,
                    CURRENT_TIMESTAMP)
                """, feedbackId, submitterId, sectionId, courseId, contentId, assigneeId, assigneeId, fingerprint);
    }

    private static AnnotationConfigApplicationContext context(PGSimpleDataSource source) {
        var context = new AnnotationConfigApplicationContext();
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.registerBean(TestEvidence.class, TestEvidence::new);
        context.registerBean(MaterialPorts.class, () -> org.mockito.Mockito.mock(MaterialPorts.class));
        context.register(ItConfiguration.class, NotificationDomainConfiguration.class,
                BusinessDomainConfiguration.class);
        context.refresh();
        return context;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement(proxyTargetClass = true)
    static class ItConfiguration {
        @Bean
        static PersistenceExceptionTranslationPostProcessor persistenceExceptionTranslation() {
            return new PersistenceExceptionTranslationPostProcessor();
        }

        @Bean
        static PersistenceAnnotationBeanPostProcessor persistenceAnnotationBeanPostProcessor() {
            return new PersistenceAnnotationBeanPostProcessor();
        }

        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }

        @Bean
        JdbcTemplate jdbcTemplate(PGSimpleDataSource source) {
            return new JdbcTemplate(source);
        }

        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(PGSimpleDataSource source) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(source);
            factory.setPersistenceProvider(new HibernatePersistenceProvider());
            factory.setPackagesToScan("io.github.iy88.project2.account", "io.github.iy88.project2.course",
                    "io.github.iy88.project2.feedback", "io.github.iy88.project2.notification",
                    "io.github.iy88.project2.postgresql");
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of(
                    "hibernate.hbm2ddl.auto", "none",
                    "hibernate.physical_naming_strategy",
                    "org.hibernate.boot.model.naming.PhysicalNamingStrategySnakeCaseImpl",
                    "hibernate.connection.provider_disables_autocommit", "false"));
            return factory;
        }

        @Bean
        @Primary
        EntityManager entityManager(EntityManagerFactory factory) {
            return SharedEntityManagerCreator.createSharedEntityManager(factory);
        }

        @Bean
        PlatformTransactionManager transactionManager(EntityManagerFactory factory) {
            return new JpaTransactionManager(factory);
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
        ConsumerReceiptStore consumerReceiptStore(EntityManager entities) {
            return new JpaConsumerReceiptStore(entities);
        }

        @Bean
        TransactionRunner transactionRunner(PlatformTransactionManager transactions) {
            return new SpringTransactionRunner(transactions);
        }

        @Bean
        AccountIdentityChangeService accountIdentityChangeService(EntityManager entities) {
            return new AccountIdentityChangeService(entities);
        }

        @Bean
        AccountIdentityEvents accountIdentityEvents(EntityManager entities, OutboxStore outbox,
                RuntimeStateStore runtime) {
            return new AccountIdentityEvents(entities, outbox, runtime);
        }

        @Bean
        DatabaseAccounts databaseAccounts(JdbcTemplate jdbc) {
            return new DatabaseAccounts(jdbc);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ComponentScan(basePackages = "io.github.iy88.project2.notification",
            excludeFilters = @ComponentScan.Filter(type = FilterType.REGEX,
                    pattern = "io[.]github[.]iy88[.]project2[.]notification[.](runtime|web)[.].*"))
    static class NotificationDomainConfiguration { }

    @Configuration(proxyBeanMethods = false)
    @ComponentScan(basePackages = {"io.github.iy88.project2.course", "io.github.iy88.project2.feedback"},
            excludeFilters = {
                @ComponentScan.Filter(type = FilterType.ANNOTATION, classes = Configuration.class),
                @ComponentScan.Filter(type = FilterType.REGEX,
                        pattern = "io[.]github[.]iy88[.]project2[.](course[.](CoursePortsAdapter|web[.].*"
                                + "|Course(Cover|Authoring|Read|Publication|Review)Service|CourseIndexOutbox"
                                + "|publication[.].*)|feedback[.]web[.].*)")
            })
    static class BusinessDomainConfiguration { }

    static final class DatabaseAccounts implements CourseAccountNames, CourseAccountEligibility, FeedbackActors,
            FeedbackEligibility, ActiveAdministratorReader {
        private final JdbcTemplate jdbc;

        DatabaseAccounts(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public Map<UUID, String> displayNames(Collection<UUID> accountIds) {
            try {
                Map<UUID, String> names = new HashMap<>();
                for (UUID accountId : accountIds) {
                    Row row = row(accountId);
                    if (row != null) {
                        names.put(accountId, row.displayName());
                    }
                }
                return names;
            } catch (DataAccessException failure) {
                throw CourseFailure.unavailable();
            }
        }

        @Override
        public boolean eligibleMaintainer(UUID accountId) {
            try {
                Row row = row(accountId);
                return row != null && row.eligibleTeaching();
            } catch (DataAccessException failure) {
                return false;
            }
        }

        @Override
        public boolean administrator(UUID accountId) {
            try {
                Row row = row(accountId);
                return row != null && row.enabled() && "ADMIN".equals(row.role());
            } catch (DataAccessException failure) {
                return false;
            }
        }

        @Override
        public boolean eligibleMaintainerOrUnavailable(UUID accountId) {
            try {
                Row row = row(accountId);
                return row != null && row.eligibleTeaching();
            } catch (DataAccessException failure) {
                throw CourseFailure.unavailable();
            }
        }

        @Override
        public boolean administratorOrUnavailable(UUID accountId) {
            try {
                Row row = row(accountId);
                return row != null && row.enabled() && "ADMIN".equals(row.role());
            } catch (DataAccessException failure) {
                throw CourseFailure.unavailable();
            }
        }

        @Override
        public Optional<Actor> find(UUID accountId) {
            Row row = row(accountId);
            if (row == null) {
                return Optional.empty();
            }
            return Optional.of(new Actor(accountId, row.displayName(), row.role().toLowerCase(),
                    accountId + "@example.test"));
        }

        @Override
        public boolean eligibleHandler(UUID accountId) {
            try {
                Row row = row(accountId);
                return row != null && row.eligibleTeaching();
            } catch (DataAccessException failure) {
                throw new FeedbackEligibility.Unavailable(failure);
            }
        }

        @Override
        public Set<UUID> listActiveAdministratorIds() {
            try {
                return Set.copyOf(jdbc.queryForList("""
                        SELECT id FROM public.account WHERE role = 'ADMIN' AND account_status = 'ENABLED' ORDER BY id
                        """, UUID.class));
            } catch (DataAccessException failure) {
                throw new ActiveAdministratorReader.Unavailable(failure);
            }
        }

        private Row row(UUID accountId) {
            return jdbc.query("""
                    SELECT role, teacher_qualification_status, account_status, display_name
                    FROM public.account WHERE id = ?
                    """, result -> result.next() ? new Row(result.getString(1), result.getString(2),
                    result.getString(3), result.getString(4)) : null, accountId);
        }

        private record Row(String role, String qualification, String accountStatus, String displayName) {
            boolean enabled() {
                return "ENABLED".equals(accountStatus);
            }

            boolean eligibleTeaching() {
                return enabled() && ("ADMIN".equals(role)
                        || "TEACHER".equals(role) && "APPROVED".equals(qualification));
            }
        }
    }

    static final class TestEvidence implements FeedbackPorts.TargetEvidence, FeedbackPorts.MaterialRevisions {
        private final Map<UUID, List<UUID>> maintainers = new HashMap<>();

        void maintainers(UUID targetId, List<UUID> ids) {
            maintainers.put(targetId, List.copyOf(ids));
        }

        @Override
        public FeedbackPorts.Evidence resolve(CoursePorts.Subject actor, FeedbackPorts.Target target,
                List<FeedbackPorts.RelatedMaterial> requestedMaterials) {
            return new FeedbackPorts.Evidence(target, "测试目标", null, List.of(),
                    maintainers.getOrDefault(target.targetId(), List.of()));
        }

        @Override
        public List<FeedbackPorts.MaterialRevision> studentVisibleRevisions(UUID feedbackId,
                List<UUID> materialIds) {
            return List.of();
        }
    }

    private static long count(JdbcTemplate jdbc, String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value;
    }

    private static void await(String description, Duration timeout, Supplier<Boolean> condition) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.get()) {
                return;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(description + " interrupted", interrupted);
            }
        }
        throw new IllegalStateException("Timed out waiting for " + description);
    }
}
