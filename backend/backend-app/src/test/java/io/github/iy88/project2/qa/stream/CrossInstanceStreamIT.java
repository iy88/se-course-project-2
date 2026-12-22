package io.github.iy88.project2.qa.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.stream.RedisStreamLeaseStore;
import io.github.iy88.project2.stream.RedisStreamWakePublisher;
import io.github.iy88.project2.stream.RedisStreamWakeSubscriber;
import io.lettuce.core.RedisClient;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.flywaydb.core.Flyway;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.transaction.support.TransactionTemplate;

class CrossInstanceStreamIT {
    private final UUID session = UUID.randomUUID();
    private final UUID actor = UUID.randomUUID();
    private final UUID answer = UUID.randomUUID();
    private final String namespace = "qa-it-" + session;
    private final Clock clock = Clock.systemUTC();
    private final StreamPayloadCodec codec = new StreamPayloadCodec();
    private final AtomicBoolean login = new AtomicBoolean(true);

    @Test
    void twoInstancesExchangeOnlyCommittedHintsAndResumeFromPostgres() throws Exception {
        String url = System.getenv("I02_PG_TEST_URL");
        String redis = System.getenv("I02_REDIS_TEST_URL");
        assumeTrue(url != null && url.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/issue81_scope_it"));
        assumeTrue(redis != null && redis.matches("redis://127[.]0[.]0[.]1:[0-9]+/[0-9]+"));
        var source = new PGSimpleDataSource();
        source.setURL(url);
        source.setUser(System.getenv("I02_PG_TEST_USERNAME"));
        source.setPassword(System.getenv("I02_PG_TEST_PASSWORD"));
        Flyway.configure().dataSource(source).load().migrate();
        StreamAnswerFixture.insert(new JdbcTemplate(source), session, actor, answer);
        try (var first = factory(source); var second = factory(source);
                var a = RedisClient.create(redis); var b = RedisClient.create(redis);
                var connectionA = a.connect(); var connectionB = b.connect()) {
            var hubA = new InMemoryStreamWakeHub();
            var hubB = new InMemoryStreamWakeHub();
            var leaseA = new RedisStreamLeaseStore(connectionA, namespace);
            var leaseB = new RedisStreamLeaseStore(connectionB, namespace);
            var instanceA = UUID.randomUUID();
            var instanceB = UUID.randomUUID();
            var writer = new StreamRepository(SharedEntityManagerCreator.createSharedEntityManager(first));
            var reader = new StreamRepository(SharedEntityManagerCreator.createSharedEntityManager(second));
            var tx = new TransactionTemplate(new JpaTransactionManager(first));
            var events = events(writer, new RedisStreamWakePublisher(connectionA, namespace, hubA));
            var wake = new CountDownLatch(1);
            try (var subscriber = new RedisStreamWakeSubscriber(b, namespace, hubB);
                    var ignored = hubB.subscribe(session, (id, seq) -> wake.countDown())) {
                subscriber.ensureStarted();
                var original = open(writer, hubA, leaseA, instanceA, new Transport());
                original.drain();
                assertThat(leaseB.acquire(QaPorts.StreamLeaseKind.USER, actor,
                        Duration.ofSeconds(30), 1)).isEmpty();
                original.close();
                tx.executeWithoutResult(status -> {
                    append(events, "first");
                    assertThat(wake.getCount()).isOne();
                });
                assertThat(wake.await(5, TimeUnit.SECONDS)).isTrue();
                var transport = new Transport();
                var resumed = open(reader, hubB, leaseB, instanceB, transport);
                resumed.drain();
                assertThat(transport.frames.getFirst().event()).isEqualTo("snapshot");
                assertThat(transport.frames.getFirst().id()).isEqualTo("1");
                assertThat(transport.frames.getFirst().data()).contains("first");
                tx.executeWithoutResult(status -> append(events, "private"));
                hubB.signal(session, 2);
                resumed.pump();
                resumed.drain();
                assertThat(transport.frames).extracting(SseFrame::event)
                        .containsExactly("snapshot", "delta");
                assertThat(transport.frames.get(1).id()).isEqualTo("2");
                assertThat(transport.frames.get(1).data()).contains("private");

                tx.executeWithoutResult(status -> append(events, "revoked"));
                hubB.signal(session, 3);
                resumed.pump();
                login.set(false);
                resumed.drain();
                assertThat(transport.frames).extracting(SseFrame::event)
                        .containsExactly("snapshot", "delta", "subscription_closed");
                assertThat(transport.frames).noneMatch(frame ->
                        frame.data() != null && frame.data().contains("revoked"));
                assertThat(resumed.isClosed()).isTrue();
            }
        }
    }

    private static SessionFactory factory(PGSimpleDataSource source) {
        var config = new Configuration().addAnnotatedClass(StreamEventEntity.class);
        config.getProperties().put("hibernate.connection.datasource", source);
        return config.buildSessionFactory();
    }

    private JpaQaEventPort events(StreamRepository repo, RedisStreamWakePublisher publisher) {
        var mutation = mock(QaPorts.QaMutationPort.class);
        var sequence = new AtomicLong();
        when(mutation.nextStreamSeqInTx(session)).thenAnswer(call -> sequence.incrementAndGet());
        return new JpaQaEventPort(mutation, repo, codec, new AfterCommitStreamWake(publisher), clock);
    }

    private void append(JpaQaEventPort events, String text) {
        events.appendInTx(session, answer, "delta",
                new StreamEvents.Delta(answer, StreamEvents.CHANNEL_CONTENT, text));
    }

    private SseSession open(StreamRepository repo, StreamWakeHub hub,
            QaPorts.StreamLeasePort leases, UUID instanceId, Transport transport) {
        var reader = new JpaStreamReader(repo, 10);
        var reads = mock(QaPorts.QaReadPort.class);
        when(reads.authorizeSubscription(eq(actor), eq(session), any()))
                .thenReturn(new QaPorts.AccessStamp(actor, 0, 1));
        when(reads.readConsistentSnapshot(eq(actor), eq(session), any()))
                .thenAnswer(call -> new QaPorts.ConsistentSnapshot(snapshot(repo),
                        new QaPorts.AccessStamp(actor, 0, 1)));
        when(reads.readOwnedSnapshot(actor, session, null)).thenAnswer(call -> snapshot(repo));
        var settings = new SseSettings(Duration.ofSeconds(15), Duration.ofSeconds(60),
                1, 65536, 10, Duration.ofSeconds(1));
        return new SseSubscriptionService(reads, reader, hub, leases, instanceId, settings, codec,
                clock)
                .open(actor, actor, session, transport, login::get);
    }

    private QaViews.SessionSnapshot snapshot(StreamRepository repo) {
        var rows = repo.readAfterEntities(session, 0, 10);
        List<QaViews.MessageView> messages = new ArrayList<>();
        for (var event : rows) {
            String text = codec.readTree(event.payload()).path("textAppend").asText();
            messages.add(new QaViews.UserMessageView(answer, null, "USER", text, List.of(), null));
        }
        return new QaViews.SessionSnapshot(session, null, "1", Integer.toString(rows.size()),
                null, null, null, null, messages, List.of(), QaViews.ContextUsage.unavailable(), List.of(),
                null, null, null);
    }

    private static final class Transport implements SseTransport {
        private final List<SseFrame> frames = new ArrayList<>();

        @Override
        public void send(SseFrame frame) {
            frames.add(frame);
        }

        @Override
        public void complete() { }

        @Override
        public void completeWithError(Throwable failure) {
            throw new AssertionError(failure);
        }
    }
}
