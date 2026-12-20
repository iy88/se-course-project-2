package io.github.iy88.project2.account.profile;

import io.github.iy88.project2.account.testsupport.SessionTestFixture;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess.Identity;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.postgresql.PostgresNotificationChannels;
import io.github.iy88.project2.postgresql.PostgresNotificationListener;
import io.github.iy88.project2.rabbitmq.OutboxRabbitTransport;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** Set it.avatarVhost to an empty loopback vhost with a matching username, it.avatarPasswordFile
 * to its password file, it.envFile to the development configuration and it.dbInitEnvFile to the
 * PostgreSQL test administrator configuration. The caller owns the disposable vhost. */
@EnabledIfSystemProperty(named = "it.avatarVhost", matches = "avatar[0-9]*_[a-zA-Z0-9_]+")
class AccountAvatarLiveIT {
    private record Result(ReceivedMessage message, DeliveryDisposition disposition) {}

    @Test
    void rebindReturnsBeforeRabbitDeliveryAndDuplicatePreservesCurrentAvatar() throws Exception {
        List<String> keys = new ArrayList<>();
        try (var storage = storage(); var fixture = SessionTestFixture.accountLifecycle(storage)) {
            try {
                verifyDelivery(fixture, storage, keys);
            } finally {
                keys.forEach(storage::delete);
                for (String key : keys) {
                    assertThatThrownBy(() -> storage.readBounded(key, 1024)).isInstanceOf(FileNotFoundException.class);
                }
            }
        }
    }

    private static void verifyDelivery(SessionTestFixture fixture, OssAccountAvatarStorage storage,
            List<String> keys) throws Exception {
        var publishConnection = connection();
        var consumeConnection = connection();
        var deliveries = new LinkedBlockingQueue<Result>();
        var runtime = fixture.bean(RuntimeStateStore.class);
        var outboxPublisher = new OutboxPublisher(fixture.bean(OutboxStore.class),
                new OutboxRabbitTransport(new RabbitPublisher(publishConnection), Duration.ofSeconds(5)),
                new MessageEnvelopeCodec());
        Runnable publishDue = () -> {
            try {
                var epoch = runtime.current().orElseThrow().recoveryEpoch();
                outboxPublisher.publishDue(epoch, AccountAvatarCleanupTasks.ROUTE, 10, Instant.now());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        };
        try (var messaging = new AccountAvatarMessaging(fixture.bean(AccountAvatarCleanupTasks.class),
                fixture.bean(AccountAvatarCleanup.class), consumeConnection,
                AccountAvatarMessaging.Limits.defaults()) {
            @Override
            DeliveryDisposition process(ReceivedMessage message) {
                var result = super.process(message);
                deliveries.add(new Result(message, result));
                return result;
            }
        }; var listener = new PostgresNotificationListener(fixture.jdbc().getDataSource(),
                Map.of(PostgresNotificationChannels.OUTBOX, publishDue), publishDue)) {
            var admin = new RabbitAdmin(publishConnection);
            var exchange = new DirectExchange(AccountAvatarCleanupTasks.EXCHANGE);
            var queue = new Queue(AccountAvatarCleanupTasks.QUEUE);
            admin.declareExchange(exchange);
            admin.declareQueue(queue);
            admin.declareBinding(BindingBuilder.bind(queue).to(exchange).with(AccountAvatarCleanupTasks.ROUTING_KEY));
            listener.start();
            assertThat(listener.awaitReady(Duration.ofSeconds(5))).isTrue();
            String old = bind(fixture, storage, keys);
            String current = bind(fixture, storage, keys);
            assertThat(storage.readBounded(old, 1024)).isNotEmpty();
            byte[] expected = storage.readBounded(current, 1024);
            assertThat(expected).isNotEmpty();
            messaging.startConsumer();
            var first = deliveries.poll(20, TimeUnit.SECONDS);
            assertThat(first).isNotNull();
            assertThat(first.disposition()).isEqualTo(DeliveryDisposition.PROCESSED);
            assertThatThrownBy(() -> storage.readBounded(old, 1024)).isInstanceOf(FileNotFoundException.class);
            replay(publishConnection, first.message());
            var duplicate = deliveries.poll(20, TimeUnit.SECONDS);
            assertThat(duplicate).isNotNull();
            assertThat(duplicate.message().messageId()).isEqualTo(first.message().messageId());
            assertThat(duplicate.disposition()).isIn(DeliveryDisposition.DUPLICATE, DeliveryDisposition.STALE);
            assertThat(storage.readBounded(current, 1024)).isEqualTo(expected);
        }
    }

    private static void replay(CachingConnectionFactory publisher, ReceivedMessage message) throws Exception {
        assertThat(new RabbitPublisher(publisher).publish(AccountAvatarCleanupTasks.EXCHANGE,
                AccountAvatarCleanupTasks.ROUTING_KEY, message.messageId(), message.body(), Duration.ofSeconds(5)))
                .isEqualTo(RabbitPublisher.Outcome.CONFIRMED);
    }

    private static String bind(SessionTestFixture fixture, OssAccountAvatarStorage storage, List<String> keys)
            throws Exception {
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 3, BufferedImage.TYPE_INT_ARGB), "png", output);
        byte[] image = output.toByteArray();
        var avatars = fixture.bean(AvatarUploads.class);
        var ticket = avatars.begin(fixture.id, new AvatarUploads.UploadRequest(UUID.randomUUID(), image.length,
                "image/png", "SHA-256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(image))));
        String staging = "account/avatar/staging/" + ticket.uploadId();
        String processed = "account/avatar/processed/" + ticket.uploadId() + ".png";
        keys.add(staging);
        keys.add(processed);
        storage.putPng(staging, image);
        var receipt = avatars.confirm(fixture.id, ticket.uploadId());
        var profiles = fixture.bean(OwnAccountProfile.class);
        var mvc = MockMvcBuilders.standaloneSetup(new OwnAccountProfileController(profiles, avatars)).build();
        mvc.perform(put("/api/v1/account/profile/avatar")
                .requestAttr(ApiAccess.IDENTITY, new Identity(fixture.id, AccessLevel.STUDENT))
                .contentType("application/json")
                .content("""
                        {"uploadReceiptId":"%s","expectedRevision":%d}
                        """.formatted(receipt.uploadReceiptId(), profiles.get(fixture.id).revision())))
                .andExpect(status().isOk());
        return processed;
    }

    private static CachingConnectionFactory connection() throws Exception {
        var factory = new CachingConnectionFactory("127.0.0.1", 5672);
        factory.setVirtualHost(System.getProperty("it.avatarVhost"));
        factory.setUsername(System.getProperty("it.avatarVhost"));
        factory.setPassword(Files.readString(Path.of(System.getProperty("it.avatarPasswordFile"))).strip());
        factory.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        factory.setPublisherReturns(true);
        return factory;
    }

    private static OssAccountAvatarStorage storage() throws Exception {
        var values = new Properties();
        try (var reader = Files.newBufferedReader(Path.of(System.getProperty("it.envFile")))) {
            values.load(reader);
        }
        if (!"dev".equals(values.getProperty("APP_ENV")) || !"kejian/dev".equals(values.getProperty("OSS_PREFIX"))) {
            throw new IllegalArgumentException("Expected development OSS prefix");
        }
        var env = new MockEnvironment();
        for (String key : List.of("OSS_REGION", "OSS_ENDPOINT", "OSS_ACCESS_KEY_ID", "OSS_ACCESS_KEY_SECRET",
                "OSS_MATERIAL_BUCKET")) {
            env.setProperty(key, values.getProperty(key));
        }
        env.setProperty("OSS_PREFIX", "kejian/dev/avatar-it-" + UUID.randomUUID());
        return new OssAccountAvatarStorage(env);
    }
}
