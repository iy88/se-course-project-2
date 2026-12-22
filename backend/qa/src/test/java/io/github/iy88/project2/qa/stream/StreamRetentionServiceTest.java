package io.github.iy88.project2.qa.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

class StreamRetentionServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-19T00:00:00Z");
    private static final TransactionOperations DIRECT = new TransactionOperations() {
        @Override
        public <T> T execute(TransactionCallback<T> action) {
            return action.doInTransaction(mock(TransactionStatus.class));
        }
    };

    @Test
    void prunesOnlyBoundedExpiredSessionPrefixesInOneTransaction() {
        StreamRepository repository = mock(StreamRepository.class);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID unrelated = UUID.randomUUID();
        Instant cutoff = NOW.minusSeconds(60);
        when(repository.expiredSessions(cutoff, 2)).thenReturn(List.of(first, second));
        when(repository.pruneExpiredPrefix(first, cutoff, 5)).thenReturn(1);
        when(repository.pruneExpiredPrefix(second, cutoff, 5)).thenReturn(2);
        StreamRetentionService service = new StreamRetentionService(repository, DIRECT, Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofSeconds(60), 2, 5);

        assertThat(service.pruneExpiredOnce()).isEqualTo(3);
        verify(repository).expiredSessions(cutoff, 2);
        verify(repository).pruneExpiredPrefix(first, cutoff, 5);
        verify(repository).pruneExpiredPrefix(second, cutoff, 5);
        assertThat(unrelated).isNotNull();
        assertThatThrownBy(() -> new StreamRetentionService(repository, DIRECT, Clock.fixed(NOW, ZoneOffset.UTC), Duration.ZERO, 2, 5))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
