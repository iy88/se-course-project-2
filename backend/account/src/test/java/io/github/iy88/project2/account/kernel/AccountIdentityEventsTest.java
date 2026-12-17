package io.github.iy88.project2.account.kernel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import io.github.iy88.project2.account.kernel.AccountSessionIdentity.AccountStatus;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.TeacherQualificationStatus;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

class AccountIdentityEventsTest {

    @Test
    void persistsIdentityFactsAndPublishesTypedEligibilityEvents() {
        EntityManager entities = mock(EntityManager.class);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        AccountIdentityEvents events = new AccountIdentityEvents(entities, publisher);
        AccountEntity actor = account(Role.ADMIN, TeacherQualificationStatus.APPROVED);
        AccountEntity target = account(Role.STUDENT, TeacherQualificationStatus.NONE);
        Instant now = Instant.parse("2026-12-16T08:00:00Z");

        target.changeStatus(AccountStatus.DISABLED, now);
        events.statusChange(target, actor, AccountStatus.ENABLED, "账号停用", now);

        ArgumentCaptor<Object> published = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(published.capture());
        assertThat(published.getValue()).isInstanceOfSatisfying(AccountEligibilityChanged.class, event -> {
            assertThat(event.accountId()).isEqualTo(target.id());
            assertThat(event.kind()).isEqualTo(AccountEligibilityChanged.Kind.ACCOUNT_DISABLED);
            assertThat(event.reason()).isEqualTo("账号停用");
            assertThat(event.occurredAt()).isEqualTo(now);
            assertThat(event.changeId()).isNotNull();
        });
        verify(entities, times(2)).persist(org.mockito.ArgumentMatchers.any());

        target.changeQualification(TeacherQualificationStatus.APPROVED, now.plusSeconds(1));
        events.identityChange(target, "QUALIFICATION_APPROVED", "教师资格批准", now.plusSeconds(1));
        ArgumentCaptor<Object> qualifications = ArgumentCaptor.forClass(Object.class);
        verify(publisher, times(2)).publishEvent(qualifications.capture());
        AccountEligibilityChanged approved = (AccountEligibilityChanged) qualifications.getAllValues().get(1);
        assertThat(approved.kind()).isEqualTo(AccountEligibilityChanged.Kind.QUALIFICATION_APPROVED);
        assertThat(approved.accountId()).isEqualTo(target.id());
    }

    @Test
    void plainConstructorKeepsDirectPersistenceWithoutPublishing() {
        EntityManager entities = mock(EntityManager.class);
        AccountIdentityEvents events = new AccountIdentityEvents(entities);
        AccountEntity target = account(Role.STUDENT, TeacherQualificationStatus.NONE);
        Instant now = Instant.parse("2026-12-16T08:00:00Z");

        events.identityChange(target, "QUALIFICATION_REJECTED", "材料不足", now);

        verify(entities).persist(org.mockito.ArgumentMatchers.any());
    }

    private static AccountEntity account(Role role, TeacherQualificationStatus qualification) {
        return new AccountEntity(UUID.randomUUID(), role.name().toLowerCase() + "@example.test", "示例", "hash",
                role, qualification, Instant.parse("2026-12-01T00:00:00Z"));
    }
}
