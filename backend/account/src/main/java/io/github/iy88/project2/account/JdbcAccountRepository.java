package io.github.iy88.project2.account;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

final class JdbcAccountRepository implements AccountRepository {

    private static final String LOCK_BY_EMAIL = """
            SELECT id, email_normalized, display_name, password_hash, email_verified_at, role,
                   teacher_qualification_status, account_status, revision, credential_version
            FROM public.account
            WHERE email_normalized = ?
            FOR UPDATE
            """;

    private static final String FIND_BY_ID = """
            SELECT id, email_normalized, display_name, role, teacher_qualification_status,
                   account_status, revision, credential_version
            FROM public.account
            WHERE id = ?
            """;

    private static final RowMapper<AccountRecord> IDENTITY_MAPPER =
            (rows, rowNumber) -> identity(rows);

    private static final RowMapper<LockedAccount> LOCKED_MAPPER = (rows, rowNumber) -> new LockedAccount(
            identity(rows), rows.getString("password_hash"), rows.getObject("email_verified_at") != null);

    private final JdbcTemplate jdbc;

    JdbcAccountRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<LockedAccount> lockByEmail(String normalizedEmail) {
        return jdbc.query(LOCK_BY_EMAIL, LOCKED_MAPPER, normalizedEmail).stream().findFirst();
    }

    @Override
    public Optional<AccountRecord> findById(UUID accountId) {
        return jdbc.query(FIND_BY_ID, IDENTITY_MAPPER, accountId).stream().findFirst();
    }

    private static AccountRecord identity(ResultSet rows) throws SQLException {
        var role = AccountSessionIdentity.Role.valueOf(rows.getString("role"));
        var qualification =
                AccountSessionIdentity.TeacherQualificationStatus.valueOf(
                        rows.getString("teacher_qualification_status"));
        return new AccountRecord(rows.getObject("id", UUID.class), rows.getString("email_normalized"),
                rows.getString("display_name"), role, qualification,
                AccountSessionIdentity.AccountStatus.valueOf(rows.getString("account_status")),
                AccountLevels.forIdentity(role, qualification), rows.getLong("revision"),
                rows.getLong("credential_version"));
    }
}
