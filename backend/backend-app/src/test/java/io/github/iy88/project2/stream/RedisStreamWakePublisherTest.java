package io.github.iy88.project2.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.qa.stream.InMemoryStreamWakeHub;
import io.lettuce.core.RedisException;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;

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
        RedisCommands<String, String> commands = mock(RedisCommands.class);
        when(connection.sync()).thenReturn(commands);
        var lease = new RedisSseConnectionLease(connection, "ns");
        UUID accountId = UUID.fromString("00000000-0000-4000-8000-000000000001");
        assertThat(lease.acquire(accountId, java.time.Duration.ofSeconds(60), 4)).isEmpty();
        when(connection.sync()).thenThrow(new RedisException("down"));
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> lease.acquire(accountId, java.time.Duration.ofSeconds(60), 4))
                .isInstanceOfSatisfying(io.github.iy88.project2.qa.stream.StreamException.class,
                        failure -> assertThat(failure.code()).isEqualTo(
                                io.github.iy88.project2.qa.stream.StreamException.Code.LEASE_UNAVAILABLE));
    }
}
