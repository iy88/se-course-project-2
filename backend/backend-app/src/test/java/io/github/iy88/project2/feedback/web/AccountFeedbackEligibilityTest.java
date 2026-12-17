package io.github.iy88.project2.feedback.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.account.kernel.AccountSessionIdentity;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.AccountIdentity;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.AccountStatus;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.TeacherQualificationStatus;
import io.github.iy88.project2.account.session.AccountIdentityProvider;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.feedback.FeedbackEligibility;

import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

class AccountFeedbackEligibilityTest {
    private final AccountSessionIdentity identities = mock(AccountSessionIdentity.class);
    private final AccountFeedbackEligibility eligibility = new AccountFeedbackEligibility(
            new AccountIdentityProvider(provider()));

    private org.springframework.beans.factory.ObjectProvider<AccountSessionIdentity> provider() {
        var beans = new StaticListableBeanFactory();
        beans.addBean("identities", identities);
        return beans.getBeanProvider(AccountSessionIdentity.class);
    }

    @Test
    void acceptsOnlyEnabledTeachingOrAdministratorAccounts() {
        UUID teacher = UUID.randomUUID();
        when(identities.findIdentity(teacher)).thenReturn(Optional.of(identity(teacher, Role.TEACHER,
                TeacherQualificationStatus.APPROVED, AccountStatus.ENABLED, AccessLevel.TEACHER)));
        assertThat(eligibility.eligibleHandler(teacher)).isTrue();

        UUID admin = UUID.randomUUID();
        when(identities.findIdentity(admin)).thenReturn(Optional.of(identity(admin, Role.ADMIN,
                TeacherQualificationStatus.APPROVED, AccountStatus.ENABLED, AccessLevel.ADMIN)));
        assertThat(eligibility.eligibleHandler(admin)).isTrue();

        UUID disabled = UUID.randomUUID();
        when(identities.findIdentity(disabled)).thenReturn(Optional.of(identity(disabled, Role.TEACHER,
                TeacherQualificationStatus.APPROVED, AccountStatus.DISABLED, AccessLevel.TEACHER)));
        assertThat(eligibility.eligibleHandler(disabled)).isFalse();

        UUID student = UUID.randomUUID();
        when(identities.findIdentity(student)).thenReturn(Optional.of(identity(student, Role.STUDENT,
                TeacherQualificationStatus.NONE, AccountStatus.ENABLED, AccessLevel.STUDENT)));
        assertThat(eligibility.eligibleHandler(student)).isFalse();

        UUID missing = UUID.randomUUID();
        when(identities.findIdentity(missing)).thenReturn(Optional.empty());
        assertThat(eligibility.eligibleHandler(missing)).isFalse();
    }

    @Test
    void identityFailureIsReportedAsUnavailable() {
        UUID accountId = UUID.randomUUID();
        when(identities.findIdentity(accountId)).thenThrow(new AccountSessionIdentity.Unavailable(null));

        assertThatThrownBy(() -> eligibility.eligibleHandler(accountId))
                .isInstanceOf(FeedbackEligibility.Unavailable.class);
    }

    private static AccountIdentity identity(UUID id, Role role, TeacherQualificationStatus qualification,
            AccountStatus status, AccessLevel accessLevel) {
        return new AccountIdentity(id, "user@example.test", "用户", role, qualification, status, accessLevel, 1, 1);
    }
}
