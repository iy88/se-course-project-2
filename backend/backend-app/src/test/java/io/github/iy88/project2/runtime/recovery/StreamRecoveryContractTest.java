package io.github.iy88.project2.runtime.recovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.message.MessagePublisher;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.core.async.outbox.OutboxRecord;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.outbox.PublishOutcome;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** ADR-05 example with in-memory PG and Redis doubles, independent of future QA schemas. */
class StreamRecoveryContractTest {
    private final UUID session = UUID.randomUUID();
    private final List<String> committed = new ArrayList<>();
    private int generation = 1;
    private boolean finished;

    @Test
    void uncertainTaskPublishRetriesTheSameEnvelopeWhileDeltasStayOffTheQueue() throws Exception {
        UUID epoch = UUID.randomUUID();
        UUID task = UUID.randomUUID();
        var route = new OutboxRoute("project2.task", "test.generate");
        var request = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.TASK, "1", "test",
                "generation", session, 1, task, route.destination(), route.routingKey(), 1, task.toString(), null, null);
        var store = mock(OutboxStore.class);
        Instant now = Instant.EPOCH;
        Instant retry = now.plusSeconds(1);
        when(store.due(epoch, route, 1, now)).thenReturn(List.of(new OutboxRecord(request, 0)));
        when(store.due(epoch, route, 1, retry)).thenReturn(List.of(new OutboxRecord(request, 1)));
        when(store.recordFailure(request.messageId(), epoch, "UNKNOWN", retry)).thenReturn(true);
        when(store.confirmBatch(List.of(request.messageId()), epoch, retry)).thenReturn(1);
        var codec = new MessageEnvelopeCodec();
        List<MessageEnvelope> sent = new ArrayList<>();
        MessagePublisher broker = (envelope, bytes) -> {
            sent.add(codec.decode(bytes));
            return sent.size() == 1 ? PublishOutcome.UNKNOWN : PublishOutcome.CONFIRMED;
        };
        var scheduler = new OutboxPublisher(store, broker, codec);
        assertThat(scheduler.publishDue(epoch, route, 1, now).retried()).isOne();
        verify(store).recordFailure(request.messageId(), epoch, "UNKNOWN", retry);
        assertThat(scheduler.publishDue(epoch, route, 1, retry).published()).isOne();
        verify(store).confirmBatch(List.of(request.messageId()), epoch, retry);
        assertThat(sent).containsExactly(request, request);
    }

    @Test
    void twoApisCatchUpAfterLostHintDisconnectAndWorkerInterruption() {
        var first = new Subscription();
        var second = new Subscription();
        var initial = append(1, 1, "a");
        first.accept(initial);
        second.accept(initial);
        append(1, 2, "b");
        assertThat(second.snapshot).containsExactly("a");
        second.poll();
        assertThat(second.snapshot).containsExactly("a", "b");
        generation++;
        assertThat(append(1, 3, "late")).isNull();
        assertThat(complete(1, 2)).isFalse();
        assertThat(complete(2, 3)).isFalse();
        var reconnected = new Subscription();
        reconnected.poll();
        assertThat(reconnected.snapshot).isEqualTo(second.snapshot);
        var next = append(2, 3, "c");
        second.accept(next);
        second.accept(initial);
        first.accept(next);
        assertThat(first.snapshot).containsExactly("a", "b", "c").isEqualTo(second.snapshot);
        assertThat(complete(2, 3)).isTrue();
        assertThat(append(2, 4, "late")).isNull();
    }

    private Hint append(int owner, int sequence, String text) {
        if (finished || owner != generation || sequence != committed.size() + 1) {
            return null;
        }
        committed.add(text);
        return new Hint(session, sequence);
    }

    private boolean complete(int owner, int finalBatchNo) {
        if (owner != generation || finalBatchNo != committed.size()) {
            return false;
        }
        finished = true;
        return true;
    }

    private record Hint(UUID sessionId, int watermark) {}

    private final class Subscription {
        private final List<String> snapshot = new ArrayList<>();

        void accept(Hint hint) {
            if (session.equals(hint.sessionId()) && hint.watermark() > snapshot.size()) {
                poll();
            }
        }

        void poll() {
            snapshot.addAll(committed.subList(snapshot.size(), committed.size()));
        }
    }
}
