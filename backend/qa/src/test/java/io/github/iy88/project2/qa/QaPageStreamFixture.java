package io.github.iy88.project2.qa;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.qa.stream.AfterCommitStreamWake;
import io.github.iy88.project2.qa.stream.InMemoryStreamWakeHub;
import io.github.iy88.project2.qa.stream.JpaQaEventPort;
import io.github.iy88.project2.qa.stream.JpaStreamReader;
import io.github.iy88.project2.qa.stream.SseFrame;
import io.github.iy88.project2.qa.stream.SseSession;
import io.github.iy88.project2.qa.stream.SseSettings;
import io.github.iy88.project2.qa.stream.SseSubscriptionService;
import io.github.iy88.project2.qa.stream.SseTransport;
import io.github.iy88.project2.qa.stream.StreamEvents;
import io.github.iy88.project2.qa.stream.StreamPayloadCodec;
import io.github.iy88.project2.qa.stream.StreamRepository;
import jakarta.persistence.EntityManagerFactory;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Two independent instances can read the same committed sequence without sharing a wake hub. */
final class QaPageStreamFixture implements SseTransport {
    private final InMemoryStreamWakeHub hub = new InMemoryStreamWakeHub();
    private final List<SseFrame> frames = new ArrayList<>();
    private final SseSubscriptionService subscriptions;
    private final JpaQaEventPort events;
    private final TransactionTemplate transactions;

    QaPageStreamFixture(QaPersistenceIT.Fixture fixture) {
        var factory = fixture.context.getBean(EntityManagerFactory.class);
        var repository = new StreamRepository(SharedEntityManagerCreator.createSharedEntityManager(factory));
        var codec = new StreamPayloadCodec();
        var clock = Clock.systemUTC();
        subscriptions = new SseSubscriptionService(fixture.ports, new JpaStreamReader(repository, 20),
                hub, SseSettings.defaults(), codec, clock);
        events = new JpaQaEventPort(fixture.ports, repository, codec, new AfterCommitStreamWake(hub::signal), clock);
        transactions = new TransactionTemplate(fixture.context.getBean(PlatformTransactionManager.class));
    }

    SseSession subscribe(UUID owner, UUID session) {
        return subscriptions.open(owner, session, this, () -> true, true);
    }

    void appendUsage(UUID session, UUID answer, QaViews.QueryTokenUsage usage) {
        transactions.executeWithoutResult(status -> events.appendInTx(session, answer,
                StreamEvents.QUERY_USAGE_UPDATED, new StreamEvents.QueryUsageUpdated(answer, usage)));
    }

    void assertCheckpoint(QaViews.SessionSnapshot tail) {
        assertThat(frames).singleElement().satisfies(frame -> {
            assertThat(frame.event()).isEqualTo("sync");
            assertThat(frame.id()).isEqualTo(tail.throughSeq());
            assertThat(frame.data()).isEqualTo("{\"historyRevision\":\"" + tail.historyRevision() + "\"}");
        });
    }

    void drainTwice(SseSession session, UUID id, long sequence) {
        for (int i = 0; i < 2; i++) {
            hub.signal(id, sequence);
            session.pump();
            session.drain();
        }
        assertThat(frames).extracting(SseFrame::event).containsExactly("sync", "query_usage_updated");
        assertThat(frames.getLast().id()).isEqualTo(Long.toString(sequence));
        assertThat(new StreamPayloadCodec().readTree(frames.getLast().data())
                .path("queryTokenUsage").path("inputTokens").asLong()).isEqualTo(43);
    }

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
