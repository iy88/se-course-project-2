package io.github.iy88.project2.maintenance;

import java.io.IOException;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.ResultSetExtractor;

import io.github.iy88.project2.account.AccountEmail;
import io.github.iy88.project2.account.AccountPasswordHash;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

final class AccountSetup {

    static final String DEMO_ADMIN = "admin@example.test";
    static final String DEMO_STUDENT = "student@example.test";

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String INSERT = """
            INSERT INTO public.account (id, email_normalized, display_name, password_hash, email_verified_at,
                    role, teacher_qualification_status, account_status)
            VALUES (?, ?, ?, ?, clock_timestamp(), ?, ?, 'ENABLED')
            ON CONFLICT (email_normalized) DO NOTHING
            """;

    private AccountSetup() {}

    enum AdminInvitationResult { CREATED, ALREADY_PENDING, ALREADY_ACTIVE }

    static AdminInvitationResult inviteAdministrator(DatabaseSettings settings, String email) {
        String normalized = AccountEmail.requireNormalized(email);
        var source = settings.dataSource();
        var jdbc = new JdbcTemplate(source);
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        return transactions.execute(status -> inviteAdministrator(jdbc, normalized));
    }

    private static AdminInvitationResult inviteAdministrator(JdbcTemplate jdbc, String email) {
        lock(jdbc, "project2.account.admin-set");
        lock(jdbc, "project2.account.email:" + email);
        var accounts = jdbc.query("""
                SELECT role = 'ADMIN' AND account_status = 'ENABLED'
                FROM public.account WHERE email_normalized = ? FOR UPDATE
                """, (row, index) -> row.getBoolean(1), email);
        if (!accounts.isEmpty()) {
            if (Boolean.TRUE.equals(accounts.getFirst())) {
                return AdminInvitationResult.ALREADY_ACTIVE;
            }
            throw new IllegalArgumentException("Email belongs to a different or disabled account");
        }
        jdbc.update("""
                UPDATE public.account_invitation SET invitation_status = 'EXPIRED'
                WHERE email_normalized = ? AND invitation_status = 'PENDING' AND expires_at <= clock_timestamp()
                """, email);
        var pending = jdbc.query("""
                SELECT role FROM public.account_invitation
                WHERE email_normalized = ? AND invitation_status = 'PENDING' FOR UPDATE
                """, (row, index) -> row.getString("role"), email);
        if (!pending.isEmpty()) {
            if ("ADMIN".equals(pending.getFirst())) {
                return AdminInvitationResult.ALREADY_PENDING;
            }
            throw new IllegalArgumentException("Email has a pending invitation for a different role");
        }
        jdbc.update("""
                INSERT INTO public.account_invitation (id, email_normalized, role, invitation_status,
                    created_at, expires_at)
                SELECT ?, ?, 'ADMIN', 'PENDING', instant, instant + interval '24 hours'
                FROM (SELECT clock_timestamp() AS instant) time_source
                """, UUID.randomUUID(), email);
        return AdminInvitationResult.CREATED;
    }

    private static void lock(JdbcTemplate jdbc, String key) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
                (ResultSetExtractor<Void>) row -> null, key);
    }

    static String seedDemo(DatabaseSettings settings, Path envFile) throws IOException {
        var source = settings.dataSource();
        var jdbc = new JdbcTemplate(source);
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        try (var manifest = new DemoAccountManifest(envFile)) {
            Integer count = transactions.execute(status -> {
                var accounts = new ArrayList<DemoAccountManifest.Credential>();
                insertDemo(jdbc, accounts, DEMO_STUDENT, "示例学生", "STUDENT", "NONE");
                insertDemo(jdbc, accounts, DEMO_ADMIN, "示例管理员", "ADMIN", "APPROVED");
                if (!accounts.isEmpty()) {
                    manifest.write(accounts);
                }
                return accounts.size();
            });
            return manifest.complete(count);
        }
    }

    private static void insertDemo(JdbcTemplate jdbc, List<DemoAccountManifest.Credential> accounts,
            String email, String name, String role, String qualification) {
        var random = new byte[24];
        RANDOM.nextBytes(random);
        String password = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        char[] chars = password.toCharArray();
        try {
            if (insert(jdbc, email, name, chars, role, qualification)) {
                accounts.add(new DemoAccountManifest.Credential(email, name, role, password));
            }
        } finally {
            Arrays.fill(chars, '\0');
        }
    }

    private static boolean insert(JdbcTemplate jdbc, String email, String name, char[] password,
            String role, String qualification) {
        return jdbc.update(INSERT, UUID.randomUUID(), email, name, AccountPasswordHash.encode(password),
                role, qualification) == 1;
    }
}
