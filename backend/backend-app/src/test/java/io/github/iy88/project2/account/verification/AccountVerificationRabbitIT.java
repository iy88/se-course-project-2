package io.github.iy88.project2.account.verification;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.account.testsupport.AbstractAccountRabbitIT;
import io.github.iy88.project2.account.testsupport.SessionTestFixture;
import io.github.iy88.project2.account.verification.AccountEmailCodes.Purpose;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.rabbitmq.OutboxRabbitTransport;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import io.github.iy88.project2.smtp.MailDelivery;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** Real RabbitMQ delivery for account.email-verification with a local mail substitute and isolated state. */
@EnabledIfSystemProperty(named = "it.testRabbitPort", matches = "[0-9]+")
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
@EnabledIfSystemProperty(named = "it.envFile", matches = ".+")
class AccountVerificationRabbitIT extends AbstractAccountRabbitIT {

    @Test
    void validMessageIsAcknowledgedAndDuplicateDeliverySendsMailOnce() throws Exception {
        var mail = new RecordingMail();
        try (var fixture = SessionTestFixture.accountLifecycle()) {
            var jdbc = fixture.jdbc();
            var store = fixture.bean(AccountVerificationStore.class);
            var outbox = fixture.bean(AccountVerificationOutbox.class);
            var clock = fixture.clock;
            var now = clock.instant();
            var verificationId = UUID.randomUUID();
            var email = "rabbit-" + verificationId + "@example.test";
            new TransactionTemplate(fixture.transactions()).executeWithoutResult(status -> {
                store.create(new AccountVerificationStore.Code(verificationId, email, Purpose.REGISTER,
                        "REGISTER:" + verificationId, null, null, null, null, null, null,
                        "code-digest-" + verificationId, now.plusSeconds(600), 0),
                        fixture.crypto().protect(verificationId, "123456"), now);
                outbox.record(verificationId, 1, now);
            });

            var probe = rabbitClient();
            declareTopology(probe, AccountVerificationOutbox.EXCHANGE, AccountVerificationOutbox.QUEUE,
                    AccountVerificationOutbox.ROUTING_KEY);
            var consumeConnection = new CachingConnectionFactory(probe);
            var publishConnection = publisherConnection(probe);
            var codec = new MessageEnvelopeCodec();
            var publisher = new RabbitPublisher(publishConnection);
            var delivery = new AccountVerificationDelivery(store, fixture.crypto(), outbox, mail, clock,
                    fixture.transactions(), AccountInvitationLinks.configured("http://127.0.0.1:5173",
                            "http://127.0.0.1:5174"));
            var outboxPublisher = new OutboxPublisher(outbox.store(),
                    new OutboxRabbitTransport(publisher, Duration.ofSeconds(5)), codec);
            try (var messaging = new AccountVerificationMessaging(outbox, delivery, consumeConnection,
                    new AccountVerificationRuntimeSettings(1, 1, 60_000))) {
                messaging.start();
                await("verification consumer subscribed", () -> Boolean.TRUE.equals(
                        messaging.queueSubscriptions().get(AccountVerificationOutbox.QUEUE)));
                var epoch = outbox.openEpoch().orElseThrow();
                publishOne(outboxPublisher, epoch, AccountVerificationOutbox.ROUTE, now);
                assertThat(outboxState(jdbc, verificationId, 1)).isEqualTo("CONFIRMED");

                await("verification mail side effect", () -> mail.sent().size() == 1);
                await("verification delivery state", () -> deliveredOnce(jdbc, verificationId));
                var envelope = outboxEnvelope(jdbc, verificationId, 1);
                await("verification acknowledgement", () -> probe.acknowledgements(envelope.messageId()) == 1);
                assertThat(mail.sent()).singleElement().satisfies(sent -> {
                    assertThat(sent.recipient()).isEqualTo(email);
                    assertThat(sent.subject()).contains("注册账号验证码");
                });

                assertThat(publisher.publish(AccountVerificationOutbox.EXCHANGE,
                        AccountVerificationOutbox.ROUTING_KEY, envelope.messageId(), codec.encode(envelope),
                        Duration.ofSeconds(5))).isEqualTo(RabbitPublisher.Outcome.CONFIRMED);
                await("duplicate verification acknowledgement",
                        () -> probe.acknowledgements(envelope.messageId()) == 2);
                assertThat(mail.sent()).hasSize(1);
                assertThat(deliveredOnce(jdbc, verificationId)).isTrue();
            } finally {
                publishConnection.destroy();
            }
        }
    }

    private static boolean deliveredOnce(JdbcTemplate jdbc, UUID verificationId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT delivered_at IS NOT NULL AND protected_code IS NULL AND delivery_attempts = 1
                FROM public.account_email_verification WHERE id = ?
                """, Boolean.class, verificationId));
    }

    private record SentMail(String recipient, String subject) { }

    private static final class RecordingMail implements MailDelivery {
        private final List<SentMail> sent = new CopyOnWriteArrayList<>();

        @Override
        public Result sendHtml(String recipient, String subject, String html, BooleanSupplier beginSubmission) {
            if (!beginSubmission.getAsBoolean()) {
                return Result.NOT_SENT;
            }
            sent.add(new SentMail(recipient, subject));
            return Result.ACCEPTED;
        }

        List<SentMail> sent() {
            return List.copyOf(sent);
        }
    }
}
