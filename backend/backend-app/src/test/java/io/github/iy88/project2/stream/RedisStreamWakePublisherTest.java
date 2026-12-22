package io.github.iy88.project2.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.stream.InMemoryStreamWakeHub;
import io.github.iy88.project2.qa.stream.StreamException;
import io.lettuce.core.RedisException;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class RedisStreamWakePublisherTest {
    @Test
    void publishesContentFreeHintAndSignalsLocalSubscribersEvenWhenRedisFails() {
        var hub = new InMemoryStreamWakeHub();
        UUID sessionId = UUID.randomUUID();
        List<Long> local = new ArrayList<>();
        hub.subscribe(sessionId, (session, seq) -> local.add(seq));
        StatefulRedisConnection<String, String> connection = mock(StatefulRedisConnection.class);
        @SuppressWarnings("unchecked")
        RedisCommands<String, String> commands = mock(RedisCommands.class);
        when(connection.sync()).thenReturn(commands);
        var publisher = new RedisStreamWakePublisher(connection, "ns", hub);
        publisher.publish(sessionId, 7L);

        assertThat(local).containsExactly(7L);
        verify(commands).publish("ns:qa:stream:wake:v1", sessionId + ":7");

        doThrow(new RedisException("down")).when(commands).publish(anyString(), anyString());
        publisher.publish(sessionId, 8L);
        assertThat(local).containsExactly(7L, 8L);
    }

    @Test
    void leaseUsesNamespacedAccountZsetAndFailsClosedOnRedisError() {
        StatefulRedisConnection<String, String> connection = mock(StatefulRedisConnection.class);
        @SuppressWarnings("unchecked")
        RedisCommands<String, String> commands = mock(RedisCommands.class);
        when(connection.sync()).thenReturn(commands);
        var lease = new RedisStreamLeaseStore(connection, "ns");
        UUID accountId = UUID.fromString("00000000-0000-4000-8000-000000000001");
        assertThat(lease.acquire(QaPorts.StreamLeaseKind.USER, accountId,
                Duration.ofSeconds(60), 4)).isEmpty();
        verify(commands).eval(anyString(), eq(ScriptOutputType.INTEGER),
                aryEq(new String[] { "ns:{qa:sse:" + accountId + "}:connections" }),
                anyString(), eq("60000"), eq("4"));
        when(connection.sync()).thenThrow(new RedisException("down"));
        assertThatThrownBy(() -> lease.acquire(QaPorts.StreamLeaseKind.USER, accountId,
                Duration.ofSeconds(60), 4))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code()).isEqualTo(
                                StreamException.Code.LEASE_UNAVAILABLE));
    }

    @Test
    void scopedLeaseStoreFailsClosedAndHandlesEmptyRenewal() {
        StatefulRedisConnection<String, String> connection = mock(StatefulRedisConnection.class);
        when(connection.sync()).thenReturn(null);
        var store = new RedisStreamLeaseStore(connection, "ns");
        UUID subject = UUID.randomUUID();
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> store.acquire(io.github.iy88.project2.qa.QaPorts.StreamLeaseKind.USER,
                        subject, java.time.Duration.ofSeconds(60), 1))
                .isInstanceOfSatisfying(io.github.iy88.project2.qa.stream.StreamException.class,
                        failure -> assertThat(failure.code()).isEqualTo(
                                io.github.iy88.project2.qa.stream.StreamException.Code.LEASE_UNAVAILABLE));
        assertThat(store.renewAll(List.of(), java.time.Duration.ofSeconds(60))).isTrue();
        assertThat(store.renew(io.github.iy88.project2.qa.QaPorts.StreamLeaseKind.USER, subject,
                " ", java.time.Duration.ofSeconds(60))).isFalse();
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> store.acquire(io.github.iy88.project2.qa.QaPorts.StreamLeaseKind.USER,
                        subject, java.time.Duration.ZERO, 1))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
