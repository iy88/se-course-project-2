package io.github.iy88.project2.account.profile;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.testsupport.SessionTestFixture;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.outbox.PublishOutcome;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresNotificationChannels;
import io.github.iy88.project2.postgresql.PostgresNotificationListener;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs committed avatar changes through PostgreSQL notification, the outbox publisher, and the
 * account messaging consumer, and verifies recovery-gate and multi-connection cleanup concurrency.
 */
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
@EnabledIfSystemProperty(named = "it.envFile", matches = ".+")
class AccountAvatarCleanupIT {

    @Test
    void committedChangesWakeTheWorkerWhileRollbackFutureAndFailureRemainSafe() throws Exception {
        byte[] image = samplePng();
        var storage = new RecordingStorage(image);
        try (var fixture = SessionTestFixture.accountLifecycle(storage);
                var messaging = messaging(fixture);
                var worker = new AvatarWorker(fixture.bean(OutboxStore.class), epoch(fixture), messaging);
                var listener = new PostgresNotificationListener(fixture.jdbc().getDataSource(),
                        Map.of(PostgresNotificationChannels.OUTBOX, worker::wake))) {
            listener.start();
            assertThat(listener.awaitReady(Duration.ofSeconds(5))).isTrue();
            var rig = new Rig(fixture, fixture.bean(AvatarUploads.class), fixture.bean(OwnAccountProfile.class),
                    fixture.bean(AccountAvatarCleanup.class), storage, fixture.jdbc(), messaging, worker);
            var first = upload(fixture.id, rig.avatars(), image);
            assertInitialAvatarAndFutureCleanup(rig, first);
            var second = upload(fixture.id, rig.avatars(), image);
            assertRollbackAndEventDrivenDeletion(rig, first, second);
            assertDuplicateAndCurrentAvatarSafety(rig, processedKey(first), processedKey(second));
            assertFailureRetry(rig, second);
            assertConcurrentRebind(rig, image);
            assertRecoveryScan(rig);
        } finally {
            storage.allowAll();
        }
    }

    @Test
    void recoveryGateFencesOldEpochsAndSerializesInFlightDeletion() throws Exception {
        byte[] image = samplePng();
        var storage = new RecordingStorage(image);
        try (var fixture = SessionTestFixture.accountLifecycle(storage);
                var messaging = messaging(fixture)) {
            assertClosedGateStopsScanAndRecoveryAllowsNewEpoch(fixture, storage, messaging);
            assertCachedOldEpochConsumeSeesCommittedRecovery(fixture, storage);
            assertOldEpochMessageWaitingForCleanupRowLock(fixture, storage, messaging);
            assertRecoveryGateUpdateWaitsForInFlightDeletion(fixture, storage);
        } finally {
            storage.allowAll();
        }
    }

    private static void assertClosedGateStopsScanAndRecoveryAllowsNewEpoch(SessionTestFixture fixture, RecordingStorage storage, AccountAvatarMessaging messaging) throws Exception {
        byte[] image = samplePng();
        var cleanup = fixture.bean(AccountAvatarCleanup.class);
        UUID oldEpoch = epoch(fixture);
        UUID cleanupId = UUID.randomUUID();
        String key = processedKey(UUID.randomUUID());
        storage.putPng(key, image);
        fixture.jdbc().update("""
                INSERT INTO public.account_avatar_cleanup (id, object_key, available_at) VALUES (?, ?, ?)
                """, cleanupId, key, Timestamp.from(Instant.now().minusSeconds(1)));
        fixture.jdbc().update("""
                UPDATE public.async_runtime_state SET gate_state = 'FENCED' WHERE singleton
                """);

        cleanup.cleanupOne();
        assertThat(storage.deleteAttempts(key)).isZero();
        assertThat(storage.hasObject(key)).isTrue();
        assertThat(cleanupCount(fixture.jdbc(), key)).isEqualTo(1);
        assertThat(cleanupAttempts(fixture.jdbc(), key)).isZero();
        assertThat(outboxRows(fixture.jdbc(), cleanupId, 1)).isZero();
        assertThat(cleanup.consume(cleanupId, key, oldEpoch)).isEqualTo(DeliveryDisposition.DEFERRED);
        var blocked = cleanupEnvelope(cleanupId, oldEpoch, key);
        assertThat(messaging.process(new ReceivedMessage(blocked.messageId(), false,
                new MessageEnvelopeCodec().encode(blocked)))).isEqualTo(DeliveryDisposition.DEFERRED);
        assertThat(storage.deleteAttempts(key)).isZero();

        UUID newEpoch = UUID.randomUUID();
        fixture.jdbc().update("""
                UPDATE public.async_runtime_state
                SET gate_state = 'OPEN', recovery_epoch = ?
                WHERE singleton
                """, newEpoch);
        assertThat(cleanup.consume(cleanupId, key, oldEpoch)).isEqualTo(DeliveryDisposition.STALE);
        var stale = cleanupEnvelope(cleanupId, oldEpoch, key);
        assertThat(messaging.process(new ReceivedMessage(stale.messageId(), false,
                new MessageEnvelopeCodec().encode(stale)))).isEqualTo(DeliveryDisposition.STALE);
        var valid = cleanupEnvelope(cleanupId, newEpoch, key);
        assertThat(messaging.process(new ReceivedMessage(valid.messageId(), false,
                new MessageEnvelopeCodec().encode(valid)))).isEqualTo(DeliveryDisposition.PROCESSED);
        assertThat(storage.deleteAttempts(key)).isEqualTo(1);
        assertThat(cleanupCount(fixture.jdbc(), key)).isZero();
        assertThat(storage.hasObject(key)).isFalse();

        String scanKey = processedKey(UUID.randomUUID());
        storage.putPng(scanKey, image);
        UUID scanCleanup = UUID.randomUUID();
        fixture.jdbc().update("""
                INSERT INTO public.account_avatar_cleanup (id, object_key, available_at) VALUES (?, ?, ?)
                """, scanCleanup, scanKey, Timestamp.from(Instant.now().minusSeconds(1)));
        cleanup.cleanupOne();
        assertThat(storage.deleteAttempts(scanKey)).isZero();
        assertThat(storage.hasObject(scanKey)).isTrue();
        assertThat(cleanupCount(fixture.jdbc(), scanKey)).isEqualTo(1);
        assertThat(outboxRows(fixture.jdbc(), scanCleanup, 1)).isEqualTo(1);
        assertThat(cleanup.consume(scanCleanup, scanKey, newEpoch)).isEqualTo(DeliveryDisposition.PROCESSED);
        assertThat(storage.deleteAttempts(scanKey)).isEqualTo(1);
        assertThat(cleanupCount(fixture.jdbc(), scanKey)).isZero();
        assertThat(storage.hasObject(scanKey)).isFalse();
    }

    private static void assertCachedOldEpochConsumeSeesCommittedRecovery(SessionTestFixture fixture, RecordingStorage storage) throws Exception {
        byte[] image = samplePng();
        var cleanup = fixture.bean(AccountAvatarCleanup.class);
        UUID cleanupId = UUID.randomUUID();
        String key = processedKey(UUID.randomUUID());
        storage.putPng(key, image);
        fixture.jdbc().update("""
                INSERT INTO public.account_avatar_cleanup (id, object_key, available_at) VALUES (?, ?, ?)
                """, cleanupId, key, Timestamp.from(Instant.now().minusSeconds(1)));
        var transactions = new TransactionTemplate(fixture.transactions());
        transactions.executeWithoutResult(status -> {
            // Warm the first-level cache with the old epoch inside this transaction.
            UUID oldEpoch = epoch(fixture);
            // Commit a new epoch from another connection while the old value stays cached here.
            UUID newEpoch = UUID.randomUUID();
            CompletableFuture.runAsync(() -> fixture.jdbc().update("""
                    UPDATE public.async_runtime_state
                    SET recovery_epoch = ?
                    WHERE singleton
                    """, newEpoch)).join();

            assertThat(cleanup.consume(cleanupId, key, oldEpoch)).isEqualTo(DeliveryDisposition.STALE);
            assertThat(storage.deleteAttempts(key)).isZero();
            assertThat(storage.hasObject(key)).isTrue();
            assertThat(cleanupCount(fixture.jdbc(), key)).isEqualTo(1);
            assertThat(cleanupAttempts(fixture.jdbc(), key)).isZero();
        });
        fixture.jdbc().update("DELETE FROM public.account_avatar_cleanup WHERE id = ?", cleanupId);
    }

    private static void assertOldEpochMessageWaitingForCleanupRowLock(SessionTestFixture fixture, RecordingStorage storage, AccountAvatarMessaging messaging) throws Exception {
        byte[] image = samplePng();
        UUID oldEpoch = epoch(fixture);
        UUID cleanupId = UUID.randomUUID();
        String key = processedKey(UUID.randomUUID());
        storage.putPng(key, image);
        fixture.jdbc().update("""
                INSERT INTO public.account_avatar_cleanup (id, object_key, available_at) VALUES (?, ?, ?)
                """, cleanupId, key, Timestamp.from(Instant.now().minusSeconds(1)));
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var envelope = cleanupEnvelope(cleanupId, oldEpoch, key);
        var received = new ReceivedMessage(envelope.messageId(), false,
                new MessageEnvelopeCodec().encode(envelope));
        try (var pool = Executors.newFixedThreadPool(3)) {
            var holder = pool.submit(() -> holdCleanupRowLock(fixture.jdbc(), cleanupId, locked, release));
            try {
                assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
                var consuming = pool.submit(() -> messaging.process(received));
                awaitTrue(Duration.ofSeconds(5),
                        () -> lockWaiters(fixture.jdbc(), "account_avatar_cleanup") > 0);
                UUID newEpoch = UUID.randomUUID();
                var recovering = pool.submit(() -> fixture.jdbc().update("""
                        UPDATE public.async_runtime_state
                        SET gate_state = 'FENCED', recovery_epoch = ?
                        WHERE singleton
                        """, newEpoch));
                assertThat(recovering.get(5, TimeUnit.SECONDS)).isEqualTo(1);
                release.countDown();
                holder.get(5, TimeUnit.SECONDS);
                assertThat(consuming.get(5, TimeUnit.SECONDS)).isEqualTo(DeliveryDisposition.STALE);
                assertThat(storage.deleteAttempts(key)).isZero();
                assertThat(storage.hasObject(key)).isTrue();
                assertThat(cleanupCount(fixture.jdbc(), key)).isEqualTo(1);
                assertThat(cleanupAttempts(fixture.jdbc(), key)).isZero();

                fixture.jdbc().update("""
                        UPDATE public.async_runtime_state SET gate_state = 'OPEN' WHERE singleton
                        """);
                var recovered = cleanupEnvelope(cleanupId, newEpoch, key);
                assertThat(messaging.process(new ReceivedMessage(recovered.messageId(), false,
                        new MessageEnvelopeCodec().encode(recovered))))
                        .isEqualTo(DeliveryDisposition.PROCESSED);
                assertThat(storage.deleteAttempts(key)).isEqualTo(1);
                assertThat(cleanupCount(fixture.jdbc(), key)).isZero();
                assertThat(storage.hasObject(key)).isFalse();
            } finally {
                release.countDown();
                storage.allowAll();
            }
        }
    }

    private static void assertRecoveryGateUpdateWaitsForInFlightDeletion(SessionTestFixture fixture, RecordingStorage storage) throws Exception {
        byte[] image = samplePng();
        var cleanup = fixture.bean(AccountAvatarCleanup.class);
        String objectKey = processedKey(UUID.randomUUID());
        storage.putPng(objectKey, image);
        fixture.jdbc().update("""
                INSERT INTO public.account_avatar_cleanup (id, object_key, available_at) VALUES (?, ?, ?)
                """, UUID.randomUUID(), objectKey, Timestamp.from(Instant.now().minusSeconds(1)));
        storage.blockDelete(objectKey);
        try (var pool = Executors.newFixedThreadPool(2)) {
            try {
                var id = cleanupId(fixture.jdbc(), objectKey);
                var currentEpoch = epoch(fixture);
                var consuming = pool.submit(() -> cleanup.consume(id, objectKey, currentEpoch));
                assertThat(storage.awaitDeleteStarted(objectKey, Duration.ofSeconds(5))).isTrue();
                UUID newEpoch = UUID.randomUUID();
                var recovering = pool.submit(() -> fixture.jdbc().update("""
                        UPDATE public.async_runtime_state
                        SET gate_state = 'FENCED', recovery_epoch = ?
                        WHERE singleton
                        """, newEpoch));
                awaitTrue(Duration.ofSeconds(5),
                        () -> lockWaiters(fixture.jdbc(), "async_runtime_state") > 0);
                assertThatThrownBy(() -> recovering.get(200, TimeUnit.MILLISECONDS))
                        .isInstanceOf(TimeoutException.class);
                storage.allowDelete(objectKey);
                assertThat(consuming.get(5, TimeUnit.SECONDS)).isEqualTo(DeliveryDisposition.PROCESSED);
                assertThat(recovering.get(5, TimeUnit.SECONDS)).isEqualTo(1);
                assertThat(storage.deleteAttempts(objectKey)).isEqualTo(1);
                assertThat(storage.hasObject(objectKey)).isFalse();
                assertThat(cleanupCount(fixture.jdbc(), objectKey)).isZero();
                assertThat(fixture.jdbc().queryForObject(
                        "SELECT gate_state FROM public.async_runtime_state", String.class)).isEqualTo("FENCED");
            } finally {
                storage.allowAll();
            }
        }
    }

    private static void assertInitialAvatarAndFutureCleanup(Rig rig, AvatarUploads.Receipt first) {
        String stagingKey = "account/avatar/staging/" + first.uploadReceiptId();
        UUID stagingCleanup = cleanupId(rig.jdbc(), stagingKey);
        assertThat(rig.cleanup().consume(stagingCleanup, stagingKey, epoch(rig.fixture())))
                .isEqualTo(DeliveryDisposition.STALE);
        assertThat(rig.storage().deleteAttempts(stagingKey)).isZero();
        rig.avatars().bind(rig.fixture().id, first.uploadReceiptId(), rig.profiles().get(rig.fixture().id).revision());
        assertThat(rig.avatars().read(rig.fixture().id).url()).contains(first.uploadReceiptId() + ".png");
        assertThat(avatarOutboxCount(rig.jdbc())).isZero();
    }

    private static void assertRollbackAndEventDrivenDeletion(Rig rig, AvatarUploads.Receipt first,
            AvatarUploads.Receipt second) throws Exception {
        String firstKey = processedKey(first);
        String secondKey = processedKey(second);
        var transactions = new TransactionTemplate(rig.fixture().transactions());
        long revision = rig.profiles().get(rig.fixture().id).revision();
        transactions.executeWithoutResult(status -> {
            rig.avatars().bind(rig.fixture().id, second.uploadReceiptId(), revision);
            status.setRollbackOnly();
        });
        Thread.sleep(250);
        assertThat(rig.profiles().get(rig.fixture().id).revision()).isEqualTo(revision);
        assertThat(cleanupCount(rig.jdbc(), firstKey)).isZero();
        assertThat(avatarOutboxCount(rig.jdbc())).isZero();
        assertThat(rig.storage().deleteAttempts(firstKey)).isZero();
        assertThat(rig.worker().history()).isEmpty();

        rig.storage().blockDelete(firstKey);
        long started = System.nanoTime();
        rig.avatars().bind(rig.fixture().id, second.uploadReceiptId(), revision);
        long elapsed = System.nanoTime() - started;
        assertThat(elapsed).isLessThan(Duration.ofSeconds(1).toNanos());
        assertThat(rig.storage().awaitDeleteStarted(firstKey, Duration.ofSeconds(5))).isTrue();
        assertThat(rig.avatars().read(rig.fixture().id).url()).contains(second.uploadReceiptId() + ".png");
        assertThat(rig.storage().hasObject(secondKey)).isTrue();
        rig.storage().allowDelete(firstKey);
        awaitTrue(Duration.ofSeconds(5),
                () -> cleanupCount(rig.jdbc(), firstKey) == 0 && rig.storage().deleteAttempts(firstKey) == 1);
        assertThat(rig.storage().hasObject(secondKey)).isTrue();
        assertThat(rig.avatars().read(rig.fixture().id).url()).contains(second.uploadReceiptId() + ".png");
    }

    private static void assertDuplicateAndCurrentAvatarSafety(Rig rig, String firstKey, String secondKey)
            throws Exception {
        var original = rig.worker().history().stream()
                .filter(envelope -> envelope.payloadRef().equals(firstKey)).findFirst().orElseThrow();
        var duplicate = new ReceivedMessage(original.messageId(), true, new MessageEnvelopeCodec().encode(original));
        try (var pool = Executors.newFixedThreadPool(2)) {
            var firstReplay = pool.submit(() -> rig.messaging().process(duplicate));
            var secondReplay = pool.submit(() -> rig.messaging().process(duplicate));
            assertThat(List.of(firstReplay.get(10, TimeUnit.SECONDS), secondReplay.get(10, TimeUnit.SECONDS)))
                    .allMatch(disposition -> disposition == DeliveryDisposition.DUPLICATE
                            || disposition == DeliveryDisposition.STALE);
        }
        assertThat(rig.storage().deleteAttempts(firstKey)).isEqualTo(1);

        UUID currentCleanup = UUID.randomUUID();
        rig.jdbc().update("""
                INSERT INTO public.account_avatar_cleanup (id, object_key, available_at) VALUES (?, ?, ?)
                """, currentCleanup, secondKey, Timestamp.from(Instant.now().minusSeconds(1)));
        assertThat(rig.cleanup().consume(currentCleanup, secondKey, epoch(rig.fixture())))
                .isEqualTo(DeliveryDisposition.PROCESSED);
        assertThat(rig.storage().deleteAttempts(secondKey)).isZero();
        assertThat(cleanupAttempts(rig.jdbc(), secondKey)).isEqualTo(1);
        rig.jdbc().update("DELETE FROM public.account_avatar_cleanup WHERE id = ?", currentCleanup);
    }

    private static void assertFailureRetry(Rig rig, AvatarUploads.Receipt second) throws Exception {
        String secondKey = processedKey(second);
        rig.storage().failNextDelete(secondKey);
        rig.avatars().delete(rig.fixture().id, rig.profiles().get(rig.fixture().id).revision());
        awaitTrue(Duration.ofSeconds(5),
                () -> cleanupAttempts(rig.jdbc(), secondKey) == 1 && cleanupCount(rig.jdbc(), secondKey) == 1);
        UUID retryCleanup = cleanupId(rig.jdbc(), secondKey);
        assertThat(outboxRows(rig.jdbc(), retryCleanup, 2)).isEqualTo(1);
        assertThat(rig.storage().deleteAttempts(secondKey)).isEqualTo(1);

        Timestamp due = Timestamp.from(Instant.now().minusSeconds(1));
        rig.jdbc().update("UPDATE public.account_avatar_cleanup SET available_at = ? WHERE id = ?", due, retryCleanup);
        rig.jdbc().update("""
                UPDATE public.async_outbox SET available_at = ?, next_publish_at = ?
                WHERE source_id = ? AND dispatch_no = 2
                """, due, due, retryCleanup);
        rig.worker().wake();
        awaitTrue(Duration.ofSeconds(5),
                () -> cleanupCount(rig.jdbc(), secondKey) == 0 && rig.storage().deleteAttempts(secondKey) == 2);
        assertThat(rig.storage().hasObject(secondKey)).isFalse();
    }

    private static void assertConcurrentRebind(Rig rig, byte[] image) throws Exception {
        var base = upload(rig.fixture().id, rig.avatars(), image);
        rig.avatars().bind(rig.fixture().id, base.uploadReceiptId(), rig.profiles().get(rig.fixture().id).revision());
        String baseKey = processedKey(base);
        var left = upload(rig.fixture().id, rig.avatars(), image);
        var right = upload(rig.fixture().id, rig.avatars(), image);
        long racingRevision = rig.profiles().get(rig.fixture().id).revision();
        var raceStart = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<BindAttempt> firstAttempt = () -> {
                raceStart.await();
                return bind(rig.avatars(), rig.fixture().id, left, racingRevision);
            };
            Callable<BindAttempt> secondAttempt = () -> {
                raceStart.await();
                return bind(rig.avatars(), rig.fixture().id, right, racingRevision);
            };
            var firstFuture = pool.submit(firstAttempt);
            var secondFuture = pool.submit(secondAttempt);
            raceStart.countDown();
            var attempts = List.of(firstFuture.get(10, TimeUnit.SECONDS), secondFuture.get(10, TimeUnit.SECONDS));
            var winners = attempts.stream().map(BindAttempt::uploadId).filter(Objects::nonNull).toList();
            assertThat(winners).hasSize(1);
            assertThat(attempts).filteredOn(attempt -> attempt.uploadId() == null)
                    .extracting(BindAttempt::errorCode).containsExactly("REVISION_CONFLICT");
            UUID winner = winners.getFirst();
            awaitTrue(Duration.ofSeconds(5),
                    () -> cleanupCount(rig.jdbc(), baseKey) == 0 && rig.storage().deleteAttempts(baseKey) == 1);
            assertThat(rig.storage().hasObject(processedKey(winner))).isTrue();
            assertThat(rig.avatars().read(rig.fixture().id).url()).contains(winner + ".png");
        }
    }

    private static void assertRecoveryScan(Rig rig) throws Exception {
        String recoveryKey = processedKey(UUID.randomUUID());
        UUID recoveryId = UUID.randomUUID();
        rig.jdbc().update("""
                INSERT INTO public.account_avatar_cleanup (id, object_key, available_at) VALUES (?, ?, ?)
                """, recoveryId, recoveryKey, Timestamp.from(Instant.now().minusSeconds(1)));
        rig.cleanup().cleanupOne();
        assertThat(rig.storage().deleteAttempts(recoveryKey)).isZero();
        assertThat(outboxRows(rig.jdbc(), recoveryId, 1)).isEqualTo(1);
        rig.worker().wake();
        awaitTrue(Duration.ofSeconds(5),
                () -> cleanupCount(rig.jdbc(), recoveryKey) == 0
                        && rig.storage().deleteAttempts(recoveryKey) == 1);
        assertThat(rig.storage().hasObject(recoveryKey)).isFalse();
    }

    private static AccountAvatarMessaging messaging(SessionTestFixture fixture) {
        return new AccountAvatarMessaging(fixture.bean(AccountAvatarCleanupTasks.class),
                fixture.bean(AccountAvatarCleanup.class), mock(CachingConnectionFactory.class),
                AccountAvatarMessaging.Limits.defaults());
    }

    private static UUID epoch(SessionTestFixture fixture) {
        return fixture.bean(RuntimeStateStore.class).current().orElseThrow().recoveryEpoch();
    }

    private static MessageEnvelope cleanupEnvelope(UUID cleanupId, UUID epoch, String objectKey) {
        return new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.TASK, "1",
                AccountAvatarCleanupTasks.PRODUCER, AccountAvatarCleanupTasks.TASK_TYPE, cleanupId, 1, cleanupId,
                AccountAvatarCleanupTasks.EXCHANGE, AccountAvatarCleanupTasks.ROUTING_KEY, 1, objectKey, null, null);
    }

    private static int lockWaiters(JdbcTemplate jdbc, String relation) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM pg_stat_activity
                WHERE datname = current_database() AND wait_event_type = 'Lock' AND query ILIKE ?
                """, Integer.class, "%" + relation + "%");
    }

    private static void holdCleanupRowLock(JdbcTemplate jdbc, UUID cleanupId, CountDownLatch locked,
            CountDownLatch release) {
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            boolean previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                try (var statement = connection.prepareStatement(
                        "SELECT id FROM public.account_avatar_cleanup WHERE id = ? FOR UPDATE")) {
                    statement.setObject(1, cleanupId);
                    try (var rows = statement.executeQuery()) {
                        if (!rows.next()) {
                            throw new IllegalStateException("Avatar cleanup row was not found");
                        }
                    }
                }
                locked.countDown();
                await(release);
            } finally {
                connection.rollback();
                connection.setAutoCommit(previousAutoCommit);
            }
            return null;
        });
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for avatar cleanup test latch");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Avatar cleanup test latch wait was interrupted", interrupted);
        }
    }

    private static AvatarUploads.Receipt upload(UUID accountId, AvatarUploads avatars, byte[] image) {
        var request = new AvatarUploads.UploadRequest(UUID.randomUUID(), image.length, "image/png", "SHA-256",
                checksum(image));
        var ticket = avatars.begin(accountId, request);
        return avatars.confirm(accountId, ticket.uploadId());
    }

    private static BindAttempt bind(AvatarUploads avatars, UUID accountId, AvatarUploads.Receipt receipt,
            long revision) {
        try {
            avatars.bind(accountId, receipt.uploadReceiptId(), revision);
            return new BindAttempt(receipt.uploadReceiptId(), null);
        } catch (AccountLifecycleFailure failure) {
            return new BindAttempt(null, failure.code());
        }
    }

    private static String processedKey(AvatarUploads.Receipt receipt) {
        return processedKey(receipt.uploadReceiptId());
    }

    private static String processedKey(UUID uploadId) {
        return "account/avatar/processed/" + uploadId + ".png";
    }

    private static int avatarOutboxCount(JdbcTemplate jdbc) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM public.async_outbox WHERE routing_key = 'account.avatar-cleanup'
                """, Integer.class);
    }

    private static UUID cleanupId(JdbcTemplate jdbc, String objectKey) {
        return jdbc.queryForObject("SELECT id FROM public.account_avatar_cleanup WHERE object_key = ?",
                UUID.class, objectKey);
    }

    private static int cleanupCount(JdbcTemplate jdbc, String objectKey) {
        return jdbc.queryForObject("SELECT count(*) FROM public.account_avatar_cleanup WHERE object_key = ?",
                Integer.class, objectKey);
    }

    private static int cleanupAttempts(JdbcTemplate jdbc, String objectKey) {
        return jdbc.queryForObject("SELECT attempts FROM public.account_avatar_cleanup WHERE object_key = ?",
                Integer.class, objectKey);
    }

    private static int outboxRows(JdbcTemplate jdbc, UUID cleanupId, int dispatchNo) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM public.async_outbox
                WHERE source_id = ? AND routing_key = 'account.avatar-cleanup' AND dispatch_no = ?
                """, Integer.class, cleanupId, dispatchNo);
    }

    private static void awaitTrue(Duration timeout, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= deadline) {
                throw new IllegalStateException("Timed out waiting for avatar cleanup condition");
            }
            Thread.sleep(25);
        }
    }

    private static byte[] samplePng() throws IOException {
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 3, BufferedImage.TYPE_INT_ARGB), "png", output);
        return output.toByteArray();
    }

    private static String checksum(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private record Rig(SessionTestFixture fixture, AvatarUploads avatars, OwnAccountProfile profiles,
            AccountAvatarCleanup cleanup, RecordingStorage storage, JdbcTemplate jdbc,
            AccountAvatarMessaging messaging, AvatarWorker worker) { }

    private record BindAttempt(UUID uploadId, String errorCode) { }

    private static final class AvatarWorker implements AutoCloseable {
        private final OutboxPublisher publisher;
        private final AccountAvatarMessaging messaging;
        private final UUID epoch;
        private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
        private final BlockingQueue<MessageEnvelope> published = new LinkedBlockingQueue<>();
        private final List<MessageEnvelope> history = new CopyOnWriteArrayList<>();
        private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "avatar-cleanup-it");
            thread.setDaemon(true);
            return thread;
        });

        AvatarWorker(OutboxStore outbox, UUID epoch, AccountAvatarMessaging messaging) {
            this.epoch = epoch;
            this.messaging = messaging;
            this.publisher = new OutboxPublisher(outbox, (envelope, body) -> {
                published.add(envelope);
                history.add(envelope);
                return PublishOutcome.CONFIRMED;
            }, codec);
        }

        void wake() {
            executor.submit(this::drain);
        }

        List<MessageEnvelope> history() {
            return List.copyOf(history);
        }

        private void drain() {
            try {
                publisher.publishDue(epoch, AccountAvatarCleanupTasks.ROUTE, 10, Instant.now());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
            MessageEnvelope envelope;
            while ((envelope = published.poll()) != null) {
                byte[] body = codec.encode(envelope);
                var disposition = messaging.process(new ReceivedMessage(envelope.messageId(), false, body));
                if (disposition == DeliveryDisposition.DEFERRED) {
                    throw new IllegalStateException("Avatar cleanup returned DEFERRED in an open isolated runtime");
                }
            }
        }

        @Override
        public void close() {
            executor.shutdownNow();
        }
    }

    private static final class RecordingStorage implements AccountAvatarStorage {
        private final byte[] content;
        private final Set<String> objects = ConcurrentHashMap.newKeySet();
        private final Map<String, AtomicInteger> deleteAttempts = new ConcurrentHashMap<>();
        private final Map<String, AtomicInteger> deleteFailures = new ConcurrentHashMap<>();
        private final Map<String, CountDownLatch> deleteStarted = new ConcurrentHashMap<>();
        private final Map<String, CountDownLatch> deleteAllowed = new ConcurrentHashMap<>();

        RecordingStorage(byte[] content) {
            this.content = content;
        }

        @Override
        public SignedUpload signUpload(String objectKey, String mediaType, int sizeBytes, Instant expiresAt) {
            return new SignedUpload("https://oss.example.test/upload", Map.of());
        }

        @Override
        public String signRead(String objectKey, Instant expiresAt) {
            return "https://oss.example.test/" + objectKey;
        }

        @Override
        public byte[] readBounded(String objectKey, int readLimit) {
            return content.clone();
        }

        @Override
        public void putPng(String objectKey, byte[] content) {
            objects.add(objectKey);
        }

        @Override
        public void delete(String objectKey) {
            deleteAttempts.computeIfAbsent(objectKey, key -> new AtomicInteger()).incrementAndGet();
            deleteStarted.computeIfAbsent(objectKey, key -> new CountDownLatch(1)).countDown();
            CountDownLatch allowed = deleteAllowed.get(objectKey);
            if (allowed != null) {
                try {
                    if (!allowed.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting to release avatar deletion");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Avatar deletion was interrupted", interrupted);
                }
            }
            AtomicInteger failures = deleteFailures.get(objectKey);
            if (failures != null && failures.getAndUpdate(value -> Math.max(0, value - 1)) > 0) {
                throw AccountLifecycleFailure.unavailable();
            }
            objects.remove(objectKey);
        }

        void blockDelete(String objectKey) {
            deleteStarted.putIfAbsent(objectKey, new CountDownLatch(1));
            deleteAllowed.put(objectKey, new CountDownLatch(1));
        }

        void allowDelete(String objectKey) {
            deleteAllowed.computeIfAbsent(objectKey, key -> new CountDownLatch(0)).countDown();
        }

        void allowAll() {
            deleteAllowed.values().forEach(CountDownLatch::countDown);
        }

        void failNextDelete(String objectKey) {
            deleteFailures.computeIfAbsent(objectKey, key -> new AtomicInteger()).set(1);
        }

        boolean awaitDeleteStarted(String objectKey, Duration timeout) throws InterruptedException {
            return deleteStarted.computeIfAbsent(objectKey, key -> new CountDownLatch(1))
                    .await(timeout.toMillis(), TimeUnit.MILLISECONDS);
        }

        int deleteAttempts(String objectKey) {
            AtomicInteger attempts = deleteAttempts.get(objectKey);
            return attempts == null ? 0 : attempts.get();
        }

        boolean hasObject(String objectKey) {
            return objects.contains(objectKey);
        }
    }
}
