package io.github.iy88.project2.notification.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.GetResponse;
import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.notification.NotificationEvents;
import io.github.iy88.project2.notification.NotificationFailure;
import io.github.iy88.project2.notification.NotificationInboxService;
import io.github.iy88.project2.notification.NotificationIntent;
import io.github.iy88.project2.notification.NotificationQueryService;
import io.github.iy88.project2.notification.NotificationRegistration;
import io.github.iy88.project2.notification.NotificationRoutes;
import io.github.iy88.project2.notification.NotificationViews;
import io.github.iy88.project2.postgresql.JpaConsumerReceiptStore;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresNotificationListener;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import io.github.iy88.project2.postgresql.SpringTransactionRunner;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.hibernate.jpa.HibernatePersistenceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.annotation.PersistenceExceptionTranslationPostProcessor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

/** Real PostgreSQL LISTEN/NOTIFY + RabbitMQ delivery for notification.inbox without scheduled scans. */
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
@EnabledIfSystemProperty(named = "it.testRabbitPort", matches = "[0-9]+")
class NotificationRabbitDeliveryIT {

    @Test
    void committedRegistrationEntersInboxWhileRollbackAndDuplicateDeliveryAreIdempotent() throws Exception {
        var admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        String database = "notification_outbox_it_" + UUID.randomUUID().toString().replace("-", "");
        var adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        adminJdbc.execute("CREATE DATABASE " + database);
        try {
            var source = admin.source(database);
            Flyway.configure().dataSource(source).defaultSchema("public").load().migrate();
            var jdbc = new JdbcTemplate(source);
            UUID epoch = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO public.async_runtime_state (singleton, gate_state, recovery_epoch, topology_version)
                    VALUES (true, 'OPEN', ?, 'notification-outbox-it')
                    """, epoch);
            runScenario(source, epoch);
        } finally {
            adminJdbc.execute("DROP DATABASE " + database + " WITH (FORCE)");
        }
    }

    private static void runScenario(PGSimpleDataSource source, UUID epoch) throws Exception {
        int port = Integer.getInteger("it.testRabbitPort");
        var client = new com.rabbitmq.client.ConnectionFactory();
        client.setHost("127.0.0.1");
        client.setPort(port);
        client.setUsername("guest");
        client.setPassword("guest");
        client.setAutomaticRecoveryEnabled(false);
        client.setConnectionTimeout(3000);
        try (var connection = client.newConnection(); var channel = connection.createChannel()) {
            channel.exchangeDeclare(NotificationRoutes.EXCHANGE, "direct", true);
            declareQueue(channel, NotificationRoutes.INBOX_QUEUE, NotificationRoutes.INBOX_ROUTING_KEY);
            String probe = channel.queueDeclare().getQueue();
            channel.queueBind(probe, NotificationRoutes.EXCHANGE, NotificationRoutes.INBOX_ROUTING_KEY);
            channel.queuePurge(NotificationRoutes.INBOX_QUEUE);
            try (var context = context(source)) {
                var jdbc = new JdbcTemplate(source);
                var transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
                var registration = context.getBean(NotificationRegistration.class);
                var inbox = context.getBean(NotificationInboxService.class);
                var queries = context.getBean(NotificationQueryService.class);
                var publishConnection = new CachingConnectionFactory(client);
                publishConnection.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
                publishConnection.setPublisherReturns(true);
                var consumeConnection = new CachingConnectionFactory(client);
                var messaging = new NotificationMessaging(context.getBean(OutboxStore.class),
                        context.getBean(RuntimeStateStore.class), context.getBean(ConsumerReceiptStore.class),
                        context.getBean(TransactionRunner.class), inbox, context.getBean(Clock.class),
                        publishConnection, consumeConnection, Duration.ofSeconds(5),
                        new NotificationMessaging.Limits(20, 1, 1), source);
                try {
                    messaging.start();
                    PostgresNotificationListener listener = listenerOf(messaging);
                    assertThat(listener.awaitReady(Duration.ofSeconds(5)))
                            .as("LISTEN connection did not become ready")
                            .isTrue();

                    var scenario = new Scenario(channel, probe, jdbc, transactions, registration, inbox,
                            queries, publishConnection);
                    verifyRollback(scenario);
                    SourceEvents events = verifyDelivery(scenario, epoch);
                    verifyStoredNotifications(scenario.jdbc(), events);
                    verifyReadAndReplay(scenario, events);
                } finally {
                    messaging.close();
                }
            }
        }
    }

    private record Scenario(Channel channel, String probe, JdbcTemplate jdbc,
            TransactionTemplate transactions, NotificationRegistration registration, NotificationInboxService inbox,
            NotificationQueryService queries, CachingConnectionFactory publisher) { }

    private record SourceEvents(NotificationIntent transfer, NotificationIntent feedback, UUID recipientA,
            UUID recipientB, UUID transferIntentId, UUID feedbackIntentId, List<MessageEnvelope> deliveries) { }

    private static void verifyRollback(Scenario scenario) throws Exception {
        Instant occurredAt = Instant.parse("2026-12-04T12:00:00.123456789Z");
        UUID recipientA = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
        UUID recipientB = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb");
        UUID rolledBackSubject = UUID.randomUUID();
        var rolledBack = new NotificationIntent(NotificationEvents.COURSE_MAINTENANCE_ITEM,
                rolledBackSubject, "history:1", NotificationEvents.COURSE_POOL_AVAILABLE, occurredAt,
                Set.of(recipientA, recipientB), null);
        scenario.transactions().executeWithoutResult(status -> {
            scenario.registration().register(rolledBack);
            status.setRollbackOnly();
        });
        assertThat(awaitEnvelopes(scenario.channel(), scenario.probe(), Duration.ofMillis(1200)))
                .as("rolled-back scenario.registration() was published")
                .isEmpty();
        assertThat(count(scenario.jdbc(), "SELECT count(*) FROM public.notification_outbox")).isZero();
        assertThat(count(scenario.jdbc(), "SELECT count(*) FROM public.async_outbox")).isZero();
        assertThat(count(scenario.jdbc(), "SELECT count(*) FROM public.notification")).isZero();
    }

    private static SourceEvents verifyDelivery(Scenario scenario, UUID epoch) throws Exception {
        Instant occurredAt = Instant.parse("2026-12-04T12:00:00.123456789Z");
        UUID recipientA = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
        UUID recipientB = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb");
        UUID transferId = UUID.randomUUID();
        UUID transferSubject = UUID.randomUUID();
        var transferIntent = new NotificationIntent(NotificationEvents.COURSE_MAINTENANCE_ITEM,
                transferSubject, "history:3", NotificationEvents.COURSE_TRANSFER_REQUESTED, occurredAt,
                Set.of(recipientB, recipientA), transferId);
        UUID feedbackSubject = UUID.randomUUID();
        var feedbackIntent = new NotificationIntent(NotificationEvents.FEEDBACK, feedbackSubject,
                "conclusion:3", NotificationEvents.FEEDBACK_REPLIED, occurredAt.plusSeconds(1),
                Set.of(recipientA), null);
        scenario.transactions().executeWithoutResult(status -> {
            scenario.registration().register(transferIntent);
            scenario.registration().register(feedbackIntent);
        });

        List<MessageEnvelope> delivered = new ArrayList<>();
        await("two committed notification envelopes", Duration.ofSeconds(10), () -> {
            delivered.addAll(drainEnvelopes(scenario.channel(), scenario.probe()));
            return delivered.size() >= 2;
        });
        await("inbox rows, SENT state and completed root receipts", Duration.ofSeconds(10), () ->
                count(scenario.jdbc(), "SELECT count(*) FROM public.notification") == 3
                        && count(scenario.jdbc(), """
                                SELECT count(*) FROM public.notification_outbox
                                WHERE delivery_state = 'SENT'
                                """) == 2
                        && count(scenario.jdbc(), """
                                SELECT count(*) FROM public.event_consumer_receipt
                                WHERE receipt_state = 'COMPLETED'
                                """) == 2
                        && count(scenario.jdbc(), """
                                SELECT count(*) FROM public.async_outbox
                                WHERE publish_state = 'CONFIRMED'
                                """) == 2);
        assertThat(delivered).hasSize(2);

        UUID transferIntentId = intentId(scenario.jdbc(), NotificationEvents.COURSE_MAINTENANCE_ITEM,
                transferSubject, "history:3");
        UUID feedbackIntentId = intentId(scenario.jdbc(), NotificationEvents.FEEDBACK,
                feedbackSubject, "conclusion:3");
        assertThat(delivered).extracting(MessageEnvelope::eventOrTaskId)
                .containsExactlyInAnyOrder(transferIntentId, feedbackIntentId);
        for (MessageEnvelope envelope : delivered) {
            assertThat(envelope.kind()).isEqualTo(MessageKind.TASK);
            assertThat(envelope.producer()).isEqualTo(NotificationRoutes.PRODUCER);
            assertThat(envelope.sourceType()).isEqualTo(NotificationRoutes.SOURCE_TYPE);
            assertThat(envelope.sourceId()).isEqualTo(envelope.eventOrTaskId());
            assertThat(envelope.payloadRef()).isEqualTo(envelope.eventOrTaskId().toString());
            assertThat(envelope.sourceVersion()).isEqualTo(1);
            assertThat(envelope.dispatchNo()).isEqualTo(1);
            assertThat(envelope.recoveryEpoch()).isEqualTo(epoch);
            assertThat(envelope.destination()).isEqualTo(NotificationRoutes.EXCHANGE);
            assertThat(envelope.routingKey()).isEqualTo(NotificationRoutes.INBOX_ROUTING_KEY);
        }
        return new SourceEvents(transferIntent, feedbackIntent, recipientA, recipientB,
                transferIntentId, feedbackIntentId, List.copyOf(delivered));
    }

    private static void verifyStoredNotifications(JdbcTemplate jdbc, SourceEvents events) {
        OutboxRow transferRow = outboxRow(jdbc, events.transferIntentId());
        List<UUID> sortedRecipients = List.of(events.recipientA(), events.recipientB()).stream().sorted().toList();
        assertThat(transferRow.subjectType()).isEqualTo(NotificationEvents.COURSE_MAINTENANCE_ITEM);
        assertThat(transferRow.subjectId()).isEqualTo(events.transfer().subjectId());
        assertThat(transferRow.eventKey()).isEqualTo("history:3");
        assertThat(transferRow.eventType()).isEqualTo(NotificationEvents.COURSE_TRANSFER_REQUESTED);
        assertThat(transferRow.occurredAt()).isEqualTo(events.transfer().occurredAt().truncatedTo(ChronoUnit.MICROS));
        assertThat(transferRow.recipients()).containsExactlyElementsOf(sortedRecipients);
        assertThat(transferRow.transferId()).isEqualTo(events.transfer().transferId());
        assertThat(transferRow.deliveryState()).isEqualTo("SENT");
        assertThat(transferRow.dispatchNo()).isEqualTo(1);
        assertThat(transferRow.attemptCount()).isZero();
        assertThat(transferRow.deliveredAt()).isNotNull();
        assertThat(transferRow.lastErrorCode()).isNull();

        OutboxRow feedbackRow = outboxRow(jdbc, events.feedbackIntentId());
        assertThat(feedbackRow.subjectType()).isEqualTo(NotificationEvents.FEEDBACK);
        assertThat(feedbackRow.subjectId()).isEqualTo(events.feedback().subjectId());
        assertThat(feedbackRow.eventKey()).isEqualTo("conclusion:3");
        assertThat(feedbackRow.eventType()).isEqualTo(NotificationEvents.FEEDBACK_REPLIED);
        assertThat(feedbackRow.recipients()).containsExactly(events.recipientA());
        assertThat(feedbackRow.transferId()).isNull();
        assertThat(feedbackRow.deliveryState()).isEqualTo("SENT");
        assertThat(feedbackRow.deliveredAt()).isNotNull();

        List<NotificationRow> notifications = notificationRows(jdbc);
        assertThat(notifications).hasSize(3);
        assertThat(notifications).extracting(NotificationRow::outboxId)
                .containsOnly(events.transferIntentId(), events.transferIntentId(), events.feedbackIntentId());
        assertThat(notifications).filteredOn(row -> row.outboxId().equals(events.transferIntentId()))
                .extracting(NotificationRow::recipientId)
                .containsExactlyInAnyOrder(events.recipientA(), events.recipientB());
        assertThat(notifications).filteredOn(row -> row.outboxId().equals(events.transferIntentId()))
                .extracting(NotificationRow::summary).containsOnly("收到课程维护事项移交请求");
        assertThat(notifications).filteredOn(row -> row.outboxId().equals(events.transferIntentId()))
                .extracting(NotificationRow::createdAt).containsOnly(
                        notifications.stream().filter(row -> row.outboxId().equals(events.transferIntentId()))
                                .findFirst().orElseThrow().createdAt());
        assertThat(notifications).filteredOn(row -> row.outboxId().equals(events.feedbackIntentId()))
                .extracting(NotificationRow::summary).containsOnly("你的反馈已回复");
        assertThat(notifications).allMatch(row -> row.readAt() == null);
    }

    private static void verifyReadAndReplay(Scenario scenario, SourceEvents events) throws Exception {
        var queries = scenario.queries();
        var transferIntent = events.transfer();
        UUID recipientA = events.recipientA();
        UUID recipientB = events.recipientB();
        UUID transferId = transferIntent.transferId();
        UUID transferSubject = transferIntent.subjectId();
        UUID feedbackSubject = events.feedback().subjectId();
        UUID transferIntentId = events.transferIntentId();
        List<MessageEnvelope> delivered = events.deliveries();

        NotificationViews.SiteNotificationPage pageA = queries.list(recipientA, false, 1, 20);
        NotificationViews.SiteNotificationPage pageB = queries.list(recipientB, false, 1, 20);
        assertThat(pageA.total()).isEqualTo(2);
        assertThat(pageA.items()).extracting(NotificationViews.SiteNotification::subjectId)
                .containsExactlyInAnyOrder(transferSubject, feedbackSubject);
        assertThat(pageB.total()).isEqualTo(1);
        assertThat(pageB.items()).singleElement().satisfies(item -> {
            assertThat(item.subjectId()).isEqualTo(transferSubject);
            assertThat(item.transferId()).isEqualTo(transferId);
            assertThat(item.feedbackId()).isNull();
        });
        assertThat(queries.list(UUID.randomUUID(), false, 1, 20).total()).isZero();
        assertThat(queries.unreadCount(recipientA).unreadCount()).isEqualTo(2);
        assertThat(queries.unreadCount(recipientB).unreadCount()).isEqualTo(1);
        var transferViewA = pageA.items().stream()
                .filter(item -> item.subjectId().equals(transferSubject)).findFirst().orElseThrow();
        assertThat(transferViewA.eventType()).isEqualTo(NotificationEvents.COURSE_TRANSFER_REQUESTED);
        assertThat(transferViewA.transferId()).isEqualTo(transferId);
        assertThat(transferViewA.summary()).isEqualTo("收到课程维护事项移交请求");
        assertThat(transferViewA.reason()).isEqualTo(transferViewA.summary());
        assertThat(transferViewA.read()).isFalse();
        assertThat(transferViewA.readAt()).isNull();
        var feedbackViewA = pageA.items().stream()
                .filter(item -> item.subjectId().equals(feedbackSubject)).findFirst().orElseThrow();
        assertThat(feedbackViewA.feedbackId()).isEqualTo(feedbackSubject);
        assertThat(feedbackViewA.transferId()).isNull();
        assertThat(feedbackViewA.summary()).isEqualTo("你的反馈已回复");

        assertThatThrownBy(() -> queries.markRead(recipientB, transferViewA.notificationId()))
                .isInstanceOfSatisfying(NotificationFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(404);
                    assertThat(failure.code()).isEqualTo("NOTIFICATION_NOT_FOUND");
                });
        NotificationViews.SiteNotificationRead firstRead =
                queries.markRead(recipientA, transferViewA.notificationId());
        Instant stableReadAt = firstRead.readAt();
        assertThat(stableReadAt).isNotNull();
        assertThat(queries.markRead(recipientA, transferViewA.notificationId()).readAt())
                .isEqualTo(stableReadAt);
        assertThat(queries.unreadCount(recipientA).unreadCount()).isEqualTo(1);
        assertThat(queries.list(recipientA, true, 1, 20).total()).isEqualTo(1);

        Instant stableCreatedAt = notificationRow(scenario.jdbc(), transferViewA.notificationId()).createdAt();
        Instant stableDeliveredAt = outboxRow(scenario.jdbc(), transferIntentId).deliveredAt();
        assertThat(stableCreatedAt).isNotNull();

        // Row-level redelivery repairs/inserts idempotently without touching read state or delivered_at.
        scenario.transactions().executeWithoutResult(status -> scenario.inbox().deliver(transferIntentId, 1));
        assertStableRedelivery(scenario.jdbc(), queries, transferIntentId, transferViewA.notificationId(),
                recipientA, stableReadAt, stableCreatedAt, stableDeliveredAt, 3);

        // Transport replay of the same message is absorbed by the root receipt.
        MessageEnvelope transferEnvelope = delivered.stream()
                .filter(envelope -> envelope.eventOrTaskId().equals(transferIntentId))
                .findFirst().orElseThrow();
        RabbitPublisher.Outcome replayOutcome = new RabbitPublisher(scenario.publisher()).publish(
                NotificationRoutes.EXCHANGE, NotificationRoutes.INBOX_ROUTING_KEY,
                transferEnvelope.messageId(), new MessageEnvelopeCodec().encode(transferEnvelope), Duration.ofSeconds(5));
        assertThat(replayOutcome).isEqualTo(RabbitPublisher.Outcome.CONFIRMED);
        await("replayed notification envelope routed", Duration.ofSeconds(5), () ->
                drainEnvelopes(scenario.channel(), scenario.probe()).stream()
                        .anyMatch(envelope -> envelope.messageId().equals(transferEnvelope.messageId())));
        await("notification queue drained", Duration.ofSeconds(5), () ->
                readyMessages(scenario.channel(), NotificationRoutes.INBOX_QUEUE) == 0);
        Thread.sleep(300);
        assertStableRedelivery(scenario.jdbc(), queries, transferIntentId, transferViewA.notificationId(),
                recipientA, stableReadAt, stableCreatedAt, stableDeliveredAt, 3);
        assertThat(count(scenario.jdbc(), """
                SELECT count(*) FROM public.event_consumer_receipt WHERE receipt_state = 'COMPLETED'
                """)).isEqualTo(2);

        // Re-registering the same source key leaves the committed intent and delivery untouched.
        scenario.transactions().executeWithoutResult(status -> scenario.registration().register(transferIntent));
        Thread.sleep(300);
        assertThat(count(scenario.jdbc(), "SELECT count(*) FROM public.notification_outbox")).isEqualTo(2);
        assertThat(count(scenario.jdbc(), "SELECT count(*) FROM public.async_outbox")).isEqualTo(2);
        assertThat(count(scenario.jdbc(), "SELECT count(*) FROM public.notification")).isEqualTo(3);
        assertThat(awaitEnvelopes(scenario.channel(), scenario.probe(), Duration.ofMillis(300))).isEmpty();
    }

    private static void assertStableRedelivery(JdbcTemplate jdbc, NotificationQueryService queries,
            UUID intentId, UUID notificationId, UUID recipientId, Instant stableReadAt, Instant stableCreatedAt,
            Instant stableDeliveredAt, int expectedNotifications) {
        assertThat(count(jdbc, "SELECT count(*) FROM public.notification"))
                .isEqualTo(expectedNotifications);
        NotificationRow row = notificationRow(jdbc, notificationId);
        assertThat(row.createdAt()).isEqualTo(stableCreatedAt);
        assertThat(row.readAt()).isEqualTo(stableReadAt);
        assertThat(queries.markRead(recipientId, notificationId).readAt()).isEqualTo(stableReadAt);
        NotificationViews.SiteNotificationPage page = queries.list(recipientId, false, 1, 20);
        var item = page.items().stream()
                .filter(candidate -> candidate.notificationId().equals(notificationId))
                .findFirst().orElseThrow();
        assertThat(item.read()).isTrue();
        assertThat(item.readAt()).isEqualTo(stableReadAt);
        OutboxRow intent = outboxRow(jdbc, intentId);
        assertThat(intent.deliveryState()).isEqualTo("SENT");
        assertThat(intent.dispatchNo()).isEqualTo(1);
        assertThat(intent.attemptCount()).isZero();
        assertThat(intent.lastErrorCode()).isNull();
        assertThat(intent.deliveredAt()).isEqualTo(stableDeliveredAt);
    }

    private static AnnotationConfigApplicationContext context(PGSimpleDataSource source) {
        var context = new AnnotationConfigApplicationContext();
        context.registerBean(DataSource.class, () -> source);
        context.register(NotificationItConfiguration.class);
        context.refresh();
        return context;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement(proxyTargetClass = true)
    @ComponentScan(basePackages = "io.github.iy88.project2.notification",
            excludeFilters = @ComponentScan.Filter(type = FilterType.REGEX,
                    pattern = "io[.]github[.]iy88[.]project2[.]notification[.](runtime|web)[.].*"))
    static class NotificationItConfiguration {
        @Bean
        static PersistenceExceptionTranslationPostProcessor persistenceExceptionTranslation() {
            return new PersistenceExceptionTranslationPostProcessor();
        }
        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }

        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource source) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(source);
            factory.setPersistenceProvider(new HibernatePersistenceProvider());
            factory.setPackagesToScan("io.github.iy88.project2.notification",
                    "io.github.iy88.project2.postgresql");
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of(
                    "hibernate.hbm2ddl.auto", "none",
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
    }

    private static PostgresNotificationListener listenerOf(NotificationMessaging messaging) {
        try {
            var field = NotificationMessaging.class.getDeclaredField("listener");
            field.setAccessible(true);
            return (PostgresNotificationListener) field.get(messaging);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void declareQueue(Channel channel, String queue, String routingKey) throws IOException {
        channel.queueDeclare(queue, true, false, false, null);
        channel.queueBind(queue, NotificationRoutes.EXCHANGE, routingKey);
    }

    private static List<MessageEnvelope> drainEnvelopes(Channel channel, String queue) {
        var codec = new MessageEnvelopeCodec();
        List<MessageEnvelope> messages = new ArrayList<>();
        try {
            GetResponse delivery;
            while ((delivery = channel.basicGet(queue, true)) != null) {
                messages.add(codec.decode(delivery.getBody()));
            }
        } catch (IOException failure) {
            throw new IllegalStateException("Could not read notification probe queue", failure);
        }
        return messages;
    }

    private static int readyMessages(Channel channel, String queue) {
        try {
            return channel.queueDeclarePassive(queue).getMessageCount();
        } catch (IOException failure) {
            throw new IllegalStateException("Could not inspect notification queue", failure);
        }
    }

    private static List<MessageEnvelope> awaitEnvelopes(Channel channel, String queue, Duration timeout)
            throws Exception {
        List<MessageEnvelope> messages = new ArrayList<>();
        Instant deadline = Instant.now().plus(timeout);
        while (Instant.now().isBefore(deadline)) {
            messages.addAll(drainEnvelopes(channel, queue));
            if (!messages.isEmpty()) {
                Instant quietDeadline = Instant.now().plusMillis(100);
                while (Instant.now().isBefore(quietDeadline)) {
                    List<MessageEnvelope> extra = drainEnvelopes(channel, queue);
                    if (extra.isEmpty()) {
                        Thread.sleep(20);
                    } else {
                        messages.addAll(extra);
                    }
                }
                return messages;
            }
            Thread.sleep(20);
        }
        return messages;
    }

    private static UUID intentId(JdbcTemplate jdbc, String subjectType, UUID subjectId, String eventKey) {
        return jdbc.queryForObject("""
                SELECT id FROM public.notification_outbox
                WHERE subject_type = ? AND subject_id = ? AND event_key = ?
                """, (row, index) -> UUID.fromString(row.getString(1)), subjectType, subjectId, eventKey);
    }

    private static OutboxRow outboxRow(JdbcTemplate jdbc, UUID intentId) {
        return jdbc.queryForObject("""
                SELECT subject_type, subject_id, event_key, event_type, occurred_at,
                       array_to_string(recipient_ids, ',') AS recipient_ids,
                       transfer_id, delivery_state, dispatch_no, attempt_count, delivered_at, last_error_code
                FROM public.notification_outbox WHERE id = ?
                """, (row, index) -> new OutboxRow(
                row.getString("subject_type"),
                UUID.fromString(row.getString("subject_id")),
                row.getString("event_key"),
                row.getString("event_type"),
                instant(row, "occurred_at"),
                recipientIds(row.getString("recipient_ids")),
                nullableUuid(row.getString("transfer_id")),
                row.getString("delivery_state"),
                row.getInt("dispatch_no"),
                row.getInt("attempt_count"),
                instant(row, "delivered_at"),
                row.getString("last_error_code")), intentId);
    }

    private static UUID nullableUuid(String value) {
        return value == null ? null : UUID.fromString(value);
    }

    private static NotificationRow notificationRow(JdbcTemplate jdbc, UUID notificationId) {
        return jdbc.queryForObject("""
                SELECT id, outbox_id, recipient_id, summary, created_at, read_at
                FROM public.notification WHERE id = ?
                """, (row, index) -> notificationRow(row), notificationId);
    }

    private static List<NotificationRow> notificationRows(JdbcTemplate jdbc) {
        return jdbc.query("""
                SELECT id, outbox_id, recipient_id, summary, created_at, read_at
                FROM public.notification ORDER BY created_at, id
                """, (row, index) -> notificationRow(row));
    }

    private static NotificationRow notificationRow(java.sql.ResultSet row) throws java.sql.SQLException {
        return new NotificationRow(UUID.fromString(row.getString("id")),
                UUID.fromString(row.getString("outbox_id")),
                UUID.fromString(row.getString("recipient_id")),
                row.getString("summary"),
                instant(row, "created_at"),
                instant(row, "read_at"));
    }

    private static Instant instant(java.sql.ResultSet row, String column) throws java.sql.SQLException {
        Timestamp value = row.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static List<UUID> recipientIds(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        return Arrays.stream(raw.split(",", -1)).map(UUID::fromString).toList();
    }

    private static long count(JdbcTemplate jdbc, String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        return value == null ? 0 : value;
    }

    private static void await(String description, Duration timeout, BooleanSupplier condition) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            sleep(Duration.ofMillis(25));
        }
        throw new IllegalStateException("Timed out waiting for " + description);
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Notification integration wait was interrupted", interrupted);
        }
    }

    private record OutboxRow(String subjectType, UUID subjectId, String eventKey, String eventType,
            Instant occurredAt, List<UUID> recipients, UUID transferId, String deliveryState, int dispatchNo,
            int attemptCount, Instant deliveredAt, String lastErrorCode) { }

    private record NotificationRow(UUID id, UUID outboxId, UUID recipientId, String summary, Instant createdAt,
            Instant readAt) { }

    private record AdminSettings(String url, String username, String password) {
        static AdminSettings load(Path file) throws IOException {
            var properties = new Properties();
            try (var reader = Files.newBufferedReader(file)) {
                properties.load(reader);
            }
            return new AdminSettings(properties.getProperty("DATABASE_URL"),
                    properties.getProperty("DATABASE_USERNAME"), properties.getProperty("DATABASE_PASSWORD"));
        }

        String database() {
            return url.substring(url.lastIndexOf('/') + 1);
        }

        PGSimpleDataSource source(String targetDatabase) {
            var source = new PGSimpleDataSource();
            source.setUrl(url.substring(0, url.lastIndexOf('/') + 1) + targetDatabase);
            source.setUser(username);
            source.setPassword(password);
            return source;
        }
    }
}
