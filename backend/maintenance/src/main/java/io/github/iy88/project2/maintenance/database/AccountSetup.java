package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.maintenance.config.DatabaseSettings;

import java.io.IOException;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.ResultSetExtractor;

import io.github.iy88.project2.account.kernel.AccountEmail;
import io.github.iy88.project2.account.kernel.AccountPasswordHash;
import io.github.iy88.project2.postgresql.PostgresNotificationChannels;
import io.github.iy88.project2.postgresql.PostgresNotificationSender;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

public final class AccountSetup {

    /*
     * Maintenance runs as a standalone CLI before the application persistence context exists. These
     * account/invitation writes keep the minimal JDBC path rather than bootstrapping a second
     * EntityManagerFactory in production code; the bootstrapping boundary is the reason, not the
     * ordinary table queries. Advisory locks, the ON CONFLICT duplicate-email behavior, invitation
     * expiry/update rules, and the demo manifest remain unchanged.
     */
    static final String DEMO_ADMIN = "admin@example.test";
    static final String DEMO_STUDENT = "student@example.test";

    private static final SecureRandom RANDOM = new SecureRandom();
    // Demo seeding relies on the database's duplicate-email constraint claim (ON CONFLICT).
    private static final String INSERT = """
            INSERT INTO public.account (id, email_normalized, display_name, password_hash, email_verified_at,
                    role, teacher_qualification_status, account_status)
            VALUES (?, ?, ?, ?, clock_timestamp(), ?, ?, 'ENABLED')
            ON CONFLICT (email_normalized) DO NOTHING
            """;

    private AccountSetup() {}

    public enum AdminInvitationResult { CREATED, ALREADY_PENDING, ALREADY_ACTIVE }

    public static AdminInvitationResult inviteAdministrator(DatabaseSettings settings, String email) {
        String normalized = AccountEmail.requireNormalized(email);
        var source = settings.dataSource();
        var jdbc = new JdbcTemplate(source);
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        return transactions.execute(status -> inviteAdministrator(jdbc, normalized, settings.invitationTtl()));
    }

    private static AdminInvitationResult inviteAdministrator(JdbcTemplate jdbc, String email,
            Duration invitationTtl) {
        lock(jdbc, "project2.account.admin-set");
        lock(jdbc, "project2.account.email:" + email);
        // The row lock pairs with the email advisory lock; JPQL cannot add FOR UPDATE to this projection.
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
        // Expiry is a conditional update on the database clock, matching runtime invitation expiry.
        jdbc.update("""
                UPDATE public.account_invitation SET invitation_status = 'EXPIRED'
                WHERE email_normalized = ? AND invitation_status = 'PENDING' AND expires_at <= clock_timestamp()
                """, email);
        // The pending invitation is locked to preserve claim ordering with the advisory lock.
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
        // The database clock anchors the configured invitation lifetime for this one-row CLI insert.
        int inserted = jdbc.update("""
                INSERT INTO public.account_invitation (id, email_normalized, role, invitation_status,
                    created_at, expires_at)
                SELECT ?, ?, 'ADMIN', 'PENDING', instant, instant + (? * interval '1 millisecond')
                FROM (SELECT clock_timestamp() AS instant) time_source
                """, UUID.randomUUID(), email, invitationTtl.toMillis());
        if (inserted != 1) {
            throw new IllegalStateException("Administrator invitation was not created");
        }
        PostgresNotificationSender.send(jdbc, PostgresNotificationChannels.ADMIN_INVITATION);
        return AdminInvitationResult.CREATED;
    }

    private static void lock(JdbcTemplate jdbc, String key) {
        // Advisory locks have no JPQL equivalent and must be acquired on the CLI transaction.
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
                (ResultSetExtractor<Void>) row -> null, key);
    }

    public static String seedDemo(DatabaseSettings settings, Path envFile) throws IOException {
        return seedAccounts(settings, envFile, false);
    }

    public static String seedShowcase(DatabaseSettings settings, Path envFile) throws IOException {
        settings.requireLocalDevelopmentDatabase();
        return seedAccounts(settings, envFile, true);
    }

    private static String seedAccounts(DatabaseSettings settings, Path envFile, boolean showcase) throws IOException {
        var source = settings.dataSource();
        var jdbc = new JdbcTemplate(source);
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        try (var manifest = new DemoAccountManifest(envFile)) {
            Integer count = transactions.execute(status -> {
                var accounts = new ArrayList<DemoAccountManifest.Credential>();
                if (showcase) {
                    insertShowcase(jdbc, accounts);
                } else {
                    insertDemo(jdbc, accounts, DEMO_STUDENT, "示例学生", "STUDENT", "NONE");
                    insertDemo(jdbc, accounts, DEMO_ADMIN, "示例管理员", "ADMIN", "APPROVED");
                }
                if (!accounts.isEmpty()) {
                    manifest.write(accounts);
                }
                return accounts.size();
            });
            return manifest.complete(count);
        }
    }

    private static void insertShowcase(JdbcTemplate jdbc, List<DemoAccountManifest.Credential> accounts) {
        insertDemo(jdbc, accounts, "dean@example.test", "许明远", "ADMIN", "APPROVED");
        insertDemo(jdbc, accounts, "review@example.test", "陈晓舟", "ADMIN", "APPROVED");
        var students = List.of("林知夏", "周砚", "沈禾", "顾小满", "许宁", "韩舟", "江澄", "叶芷", "方言", "宋晓");
        for (int index = 0; index < students.size(); index++) {
            insertDemo(jdbc, accounts, "field" + index + "@example.test", students.get(index), "STUDENT", "NONE");
        }
        if (accounts.size() != students.size() + 2) {
            throw new IllegalStateException("Showcase accounts already exist. Resume with the original manifest.");
        }
    }

    static void insertDemo(JdbcTemplate jdbc, List<DemoAccountManifest.Credential> accounts,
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
