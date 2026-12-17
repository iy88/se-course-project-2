package io.github.iy88.project2.account.kernel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.account.kernel.IdentityChangeDeliveryEntity.DeliveryExecutionContext;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class AccountIdentityChangeServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-16T09:00:00Z");
    private static final UUID CHANGE = UUID.randomUUID();
    private static final UUID ACCOUNT = UUID.randomUUID();

    private final EntityManager entities = mock(EntityManager.class);
    private final AccountIdentityChangeService service = new AccountIdentityChangeService(entities);
    private final IdentityChangeEntity change = new IdentityChangeEntity(CHANGE, ACCOUNT, "ACCOUNT_DISABLED",
            "停用原因", NOW);
    private final IdentityChangeDeliveryEntity delivery =
            new IdentityChangeDeliveryEntity(CHANGE, IdentityChangeContract.CONSUMER_COURSE);
    private final IdentityChangeDeliveryKey key =
            new IdentityChangeDeliveryKey(CHANGE, IdentityChangeContract.CONSUMER_COURSE);

    @BeforeEach
    void setUp() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        when(entities.find(IdentityChangeEntity.class, CHANGE)).thenReturn(change);
        when(entities.find(IdentityChangeDeliveryEntity.class, key)).thenReturn(delivery);
        when(entities.find(IdentityChangeDeliveryEntity.class, key, LockModeType.PESSIMISTIC_WRITE))
                .thenReturn(delivery);
    }

    @AfterEach
    void tearDown() {
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void readsCurrentDeliveryAndRejectsUnknownConsumer() {
        var view = service.readIdentityChange(CHANGE, "COURSE");
        assertThat(view.changeId()).isEqualTo(CHANGE);
        assertThat(view.accountId()).isEqualTo(ACCOUNT);
        assertThat(view.changeType()).isEqualTo("ACCOUNT_DISABLED");
        assertThat(view.reason()).isEqualTo("停用原因");
        assertThat(view.deliveryStatus()).isEqualTo("PENDING");
        assertThat(view.dispatchNo()).isEqualTo(1);
        assertThat(view.executionEpoch()).isZero();
        assertThat(view.attempts()).isZero();
        assertThatThrownBy(() -> service.readIdentityChange(CHANGE, "UNKNOWN"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void oldExecutionEpochCannotCompleteNewDeliveryAttempt() {
        Optional<DeliveryExecutionContext> first = service.beginIdentityChange(CHANGE, "COURSE", 1, NOW);
        assertThat(first).hasValueSatisfying(context -> {
            assertThat(context.executionEpoch()).isEqualTo(1);
            assertThat(context.dispatchNo()).isEqualTo(1);
        });
        assertThat(delivery.deliveryStatus()).isEqualTo("RUNNING");
        assertThat(delivery.attempts()).isEqualTo(1);
        Optional<DeliveryExecutionContext> second = service.beginIdentityChange(CHANGE, "COURSE", 1, NOW);
        assertThat(second).hasValueSatisfying(context -> {
            assertThat(context.executionEpoch()).isEqualTo(2);
            assertThat(context.executionAttemptId())
                    .isNotEqualTo(first.orElseThrow().executionAttemptId());
        });
        assertThat(service.completeIdentityChange(CHANGE, "COURSE", first.orElseThrow(), NOW)).isFalse();
        assertThat(delivery.deliveryStatus()).isEqualTo("RUNNING");
        assertThat(service.recordIdentityFailure(CHANGE, "COURSE", second.orElseThrow(), "RETRY")).isTrue();
        assertThat(delivery.lastErrorCode()).isEqualTo("RETRY");
        assertThat(service.completeIdentityChange(CHANGE, "COURSE", second.orElseThrow(), NOW)).isTrue();
        assertThat(delivery.deliveryStatus()).isEqualTo("COMPLETED");
        assertThat(delivery.completedAt()).isEqualTo(NOW);
        assertThat(service.beginIdentityChange(CHANGE, "COURSE", 1, NOW)).isEmpty();
    }

    @Test
    void rejectsStaleDispatchNumber() {
        assertThat(service.beginIdentityChange(CHANGE, "COURSE", 2, NOW)).isEmpty();
        assertThat(delivery.deliveryStatus()).isEqualTo("PENDING");
        assertThat(delivery.attempts()).isZero();
    }
}
