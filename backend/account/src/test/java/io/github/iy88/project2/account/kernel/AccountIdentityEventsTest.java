package io.github.iy88.project2.account.kernel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.account.kernel.AccountSessionIdentity.AccountStatus;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.TeacherQualificationStatus;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AccountIdentityEventsTest {
    private static final Instant NOW = Instant.parse("2026-12-16T08:00:00.123456789Z");

    @Test
    void persistsIdentityFactsDeliveriesAndBothOutboxIdentitiesTogether() {
        EntityManager entities = mock(EntityManager.class);
        OutboxStore outbox = mock(OutboxStore.class);
        RuntimeStateStore runtime = mock(RuntimeStateStore.class);
        UUID epoch = UUID.randomUUID();
        when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.OPEN, epoch, "test")));
        AccountIdentityEvents events = new AccountIdentityEvents(entities, outbox, runtime);
        AccountEntity actor = account(Role.ADMIN, TeacherQualificationStatus.APPROVED);
        AccountEntity target = account(Role.STUDENT, TeacherQualificationStatus.NONE);

        target.changeStatus(AccountStatus.DISABLED, NOW);
        events.statusChange(target, actor, AccountStatus.ENABLED, " 账号停用 ", NOW);

        ArgumentCaptor<Object> persisted = ArgumentCaptor.forClass(Object.class);
        verify(entities, times(4)).persist(persisted.capture());
        List<Object> rows = persisted.getAllValues();
        assertThat(rows).filteredOn(AccountStatusChangeEntity.class::isInstance).hasSize(1);
        IdentityChangeEntity change = rows.stream().filter(IdentityChangeEntity.class::isInstance)
                .map(IdentityChangeEntity.class::cast).findFirst().orElseThrow();
        assertThat(change.changeType()).isEqualTo("ACCOUNT_DISABLED");
        assertThat(change.reason()).isEqualTo("账号停用");
        assertThat(change.occurredAt()).isEqualTo(NOW.truncatedTo(ChronoUnit.MICROS));
        assertThat(rows.stream().filter(IdentityChangeDeliveryEntity.class::isInstance)
                .map(IdentityChangeDeliveryEntity.class::cast))
                .extracting(IdentityChangeDeliveryEntity::consumer, IdentityChangeDeliveryEntity::deliveryStatus,
                        IdentityChangeDeliveryEntity::dispatchNo, IdentityChangeDeliveryEntity::executionEpoch,
                        IdentityChangeDeliveryEntity::attempts)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("COURSE", "PENDING", 1, 0, 0),
                        org.assertj.core.groups.Tuple.tuple("FEEDBACK", "PENDING", 1, 0, 0));

        ArgumentCaptor<MessageIntent> intents = ArgumentCaptor.forClass(MessageIntent.class);
        verify(outbox, times(2)).persist(intents.capture());
        assertThat(intents.getAllValues()).allSatisfy(intent -> {
            var envelope = intent.envelope();
            assertThat(intent.availableAt()).isEqualTo(NOW.truncatedTo(ChronoUnit.MICROS));
            assertThat(envelope.recoveryEpoch()).isEqualTo(epoch);
            assertThat(envelope.kind().name()).isEqualTo("EVENT");
            assertThat(envelope.producer()).isEqualTo(IdentityChangeContract.PRODUCER);
            assertThat(envelope.sourceType()).isEqualTo(IdentityChangeContract.SOURCE_TYPE);
            assertThat(envelope.sourceId()).isEqualTo(target.id());
            assertThat(envelope.eventOrTaskId()).isEqualTo(change.changeId());
            assertThat(envelope.payloadRef()).isEqualTo(change.changeId().toString());
            assertThat(envelope.dispatchNo()).isEqualTo(1);
        });
        assertThat(intents.getAllValues()).extracting(intent -> intent.envelope().destination())
                .containsExactly("identity.changed.course", "identity.changed.feedback");
        assertThat(intents.getAllValues()).extracting(intent -> intent.envelope().routingKey())
                .containsExactly("identity.changed.course.0", "identity.changed.feedback.0");
        assertThat(intents.getAllValues()).extracting(MessageIntent::dedupeDigest).doesNotHaveDuplicates();
        assertThat(intents.getAllValues()).extracting(MessageIntent::messageId).doesNotHaveDuplicates();
    }

    @Test
    void rejectsInvalidChangeFactsWithoutPersistingPartialWork() {
        EntityManager entities = mock(EntityManager.class);
        AccountIdentityEvents events = new AccountIdentityEvents(entities);
        AccountEntity target = account(Role.STUDENT, TeacherQualificationStatus.NONE);

        assertThatThrownBy(() -> events.identityChange(target, "UNKNOWN", "reason", NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> events.identityChange(target, "QUALIFICATION_APPROVED", "  ", NOW))
                .isInstanceOf(IllegalArgumentException.class);
        verify(entities, times(0)).persist(any());
    }

    @Test
    void directConstructorStillPersistsIdentityTrackingAndSkipsOutboxOnlyWithoutStore() {
        EntityManager entities = mock(EntityManager.class);
        AccountIdentityEvents events = new AccountIdentityEvents(entities);
        AccountEntity target = account(Role.STUDENT, TeacherQualificationStatus.NONE);

        events.identityChange(target, "QUALIFICATION_REJECTED", "材料不足", NOW);

        verify(entities, times(3)).persist(any());
    }

    private static AccountEntity account(Role role, TeacherQualificationStatus qualification) {
        return new AccountEntity(UUID.randomUUID(), role.name().toLowerCase() + "@example.test", "示例", "hash",
                role, qualification, Instant.parse("2026-12-01T00:00:00Z"));
    }
}
