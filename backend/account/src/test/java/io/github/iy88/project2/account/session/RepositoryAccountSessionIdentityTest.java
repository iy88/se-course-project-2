package io.github.iy88.project2.account.session;

import io.github.iy88.project2.account.kernel.AccountLevels;
import io.github.iy88.project2.account.kernel.AccountPasswordHash;
import io.github.iy88.project2.account.kernel.AccountRecord;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity;
import io.github.iy88.project2.account.kernel.LockedAccount;
import io.github.iy88.project2.core.security.access.AccessLevel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

class RepositoryAccountSessionIdentityTest {

    private static final String EMAIL = "student@example.test";
    private static final String PASSWORD = "correct horse battery staple";
    private static final String PASSWORD_HASH = AccountPasswordHash.encode(PASSWORD.toCharArray());
    private static final UUID ACCOUNT_ID = UUID.randomUUID();

    private final FakeAccountRepository accounts = new FakeAccountRepository();
    private final RepositoryAccountSessionIdentity identity = new RepositoryAccountSessionIdentity(accounts);

    @Test
    void verifiesAnEnabledAccountAndReturnsItsIdentityWithoutThePasswordHash() {
        var account = record(AccountSessionIdentity.Role.STUDENT,
                AccountSessionIdentity.TeacherQualificationStatus.NONE, AccountSessionIdentity.AccountStatus.ENABLED);
        accounts.put(new LockedAccount(account, PASSWORD_HASH, true));

        var result = identity.verifyForSession("  Student@Example.Test ", PASSWORD);

        assertThat(result).isInstanceOf(AccountSessionIdentity.Verified.class);
        var verified = (AccountSessionIdentity.Verified) result;
        assertThat(verified.identity()).isEqualTo(new AccountSessionIdentity.AccountIdentity(ACCOUNT_ID, EMAIL,
                "示例学生", AccountSessionIdentity.Role.STUDENT,
                AccountSessionIdentity.TeacherQualificationStatus.NONE,
                AccountSessionIdentity.AccountStatus.ENABLED,
                AccessLevel.STUDENT, 7, 3));
        assertThat(result.toString()).doesNotContain(PASSWORD_HASH);
        assertThat(accounts.lastEmail).isEqualTo(EMAIL);
    }

    @Test
    void rejectsAnUnknownEmailWithTheSameResultAsAWrongPassword() {
        var result = identity.verifyForSession("missing@example.test", PASSWORD);

        assertThat(result).isEqualTo(AccountSessionIdentity.Rejected.INVALID_CREDENTIALS);
        assertThat(accounts.lastEmail).isEqualTo("missing@example.test");
    }

    @Test
    void rejectsAWrongOrMissingPassword() {
        accounts.put(enabledAccount());

        assertThat(identity.verifyForSession(EMAIL, "wrong password"))
                .isEqualTo(AccountSessionIdentity.Rejected.INVALID_CREDENTIALS);
        assertThat(identity.verifyForSession(EMAIL, null))
                .isEqualTo(AccountSessionIdentity.Rejected.INVALID_CREDENTIALS);
    }

    @Test
    void doesNotTrimOrChangePasswordCase() {
        accounts.put(enabledAccount());

        assertThat(identity.verifyForSession(EMAIL, " " + PASSWORD))
                .isEqualTo(AccountSessionIdentity.Rejected.INVALID_CREDENTIALS);
        assertThat(identity.verifyForSession(EMAIL, PASSWORD.toUpperCase()))
                .isEqualTo(AccountSessionIdentity.Rejected.INVALID_CREDENTIALS);
    }

    @Test
    void reportsDisabledOnlyWhenThePasswordIsCorrect() {
        accounts.put(disabledAccount());

        assertThat(identity.verifyForSession(EMAIL, PASSWORD)).isEqualTo(AccountSessionIdentity.Rejected.DISABLED);
        assertThat(identity.verifyForSession(EMAIL, "wrong password"))
                .isEqualTo(AccountSessionIdentity.Rejected.INVALID_CREDENTIALS);
    }

    @Test
    void treatsAnUnverifiedEmailAsInvalidCredentials() {
        var account = record(AccountSessionIdentity.Role.STUDENT,
                AccountSessionIdentity.TeacherQualificationStatus.NONE, AccountSessionIdentity.AccountStatus.ENABLED);
        accounts.put(new LockedAccount(account, PASSWORD_HASH, false));

        assertThat(identity.verifyForSession(EMAIL, PASSWORD))
                .isEqualTo(AccountSessionIdentity.Rejected.INVALID_CREDENTIALS);
    }

    @Test
    void mapsTeacherAndAdministratorAccessLevels() {
        accounts.put(new LockedAccount(record(AccountSessionIdentity.Role.TEACHER,
                AccountSessionIdentity.TeacherQualificationStatus.APPROVED, AccountSessionIdentity.AccountStatus.ENABLED),
                PASSWORD_HASH, true));
        assertThat(verifiedIdentity().accessLevel()).isEqualTo(AccessLevel.TEACHER);

        accounts.put(new LockedAccount(record(AccountSessionIdentity.Role.ADMIN,
                AccountSessionIdentity.TeacherQualificationStatus.APPROVED, AccountSessionIdentity.AccountStatus.ENABLED),
                PASSWORD_HASH, true));
        assertThat(verifiedIdentity().accessLevel()).isEqualTo(AccessLevel.ADMIN);
    }

    @Test
    void mapsPendingTeacherAndRejectedStudentAccessLevels() {
        accounts.put(new LockedAccount(record(AccountSessionIdentity.Role.STUDENT,
                AccountSessionIdentity.TeacherQualificationStatus.PENDING, AccountSessionIdentity.AccountStatus.ENABLED),
                PASSWORD_HASH, true));
        assertThat(verifiedIdentity().accessLevel()).isEqualTo(AccessLevel.PENDING_TEACHER);

        accounts.put(new LockedAccount(record(AccountSessionIdentity.Role.STUDENT,
                AccountSessionIdentity.TeacherQualificationStatus.REJECTED, AccountSessionIdentity.AccountStatus.ENABLED),
                PASSWORD_HASH, true));
        assertThat(verifiedIdentity().accessLevel()).isEqualTo(AccessLevel.STUDENT);
    }

    @Test
    void findIdentityReturnsTheCurrentStatusIncludingDisabled() {
        var disabled = disabledAccount().identity();
        accounts.put(disabledAccount());

        assertThat(identity.findIdentity(ACCOUNT_ID)).contains(accountIdentity(disabled));
        assertThat(identity.findIdentity(UUID.randomUUID())).isEmpty();
    }

    @Test
    void convertsStorageFailuresToUnavailable() {
        accounts.failWith(new DataAccessResourceFailureException("database is down"));

        assertThatThrownBy(() -> identity.verifyForSession(EMAIL, PASSWORD))
                .isInstanceOf(AccountSessionIdentity.Unavailable.class);
        assertThatThrownBy(() -> identity.findIdentity(ACCOUNT_ID))
                .isInstanceOf(AccountSessionIdentity.Unavailable.class);
    }

    @Test
    void delegatesEmailNormalizationToTheAccountModule() {
        assertThat(identity.normalizeEmail("  Student@Example.Test ")).isEqualTo(EMAIL);
    }

    private AccountSessionIdentity.AccountIdentity verifiedIdentity() {
        var result = identity.verifyForSession(EMAIL, PASSWORD);
        return ((AccountSessionIdentity.Verified) result).identity();
    }

    private static LockedAccount enabledAccount() {
        return new LockedAccount(record(AccountSessionIdentity.Role.STUDENT,
                AccountSessionIdentity.TeacherQualificationStatus.NONE, AccountSessionIdentity.AccountStatus.ENABLED),
                PASSWORD_HASH, true);
    }

    private static LockedAccount disabledAccount() {
        return new LockedAccount(record(AccountSessionIdentity.Role.STUDENT,
                AccountSessionIdentity.TeacherQualificationStatus.NONE, AccountSessionIdentity.AccountStatus.DISABLED),
                PASSWORD_HASH, true);
    }

    private static AccountRecord record(AccountSessionIdentity.Role role,
            AccountSessionIdentity.TeacherQualificationStatus qualification,
            AccountSessionIdentity.AccountStatus status) {
        return new AccountRecord(ACCOUNT_ID, EMAIL, "示例学生", role, qualification, status,
                AccountLevels.forIdentity(role, qualification), 7, 3);
    }

    private static AccountSessionIdentity.AccountIdentity accountIdentity(AccountRecord account) {
        return new AccountSessionIdentity.AccountIdentity(account.accountId(), account.email(), account.displayName(),
                account.role(), account.teacherQualificationStatus(), account.accountStatus(), account.accessLevel(),
                account.revision(), account.credentialVersion());
    }

    private static final class FakeAccountRepository implements AccountRepository {
        private final Map<String, LockedAccount> byEmail = new HashMap<>();
        private final Map<UUID, AccountRecord> byId = new HashMap<>();
        private RuntimeException failure;
        private String lastEmail;

        void put(LockedAccount account) {
            byEmail.put(account.identity().email(), account);
            byId.put(account.identity().accountId(), account.identity());
        }

        void failWith(RuntimeException failure) {
            this.failure = failure;
        }

        @Override
        public Optional<LockedAccount> lockByEmail(String normalizedEmail) {
            lastEmail = normalizedEmail;
            if (failure != null) {
                throw failure;
            }
            return Optional.ofNullable(byEmail.get(normalizedEmail));
        }

        @Override
        public Optional<AccountRecord> findById(UUID accountId) {
            if (failure != null) {
                throw failure;
            }
            return Optional.ofNullable(byId.get(accountId));
        }
    }
}
