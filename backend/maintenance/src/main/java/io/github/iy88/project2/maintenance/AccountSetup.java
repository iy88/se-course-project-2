package io.github.iy88.project2.maintenance;

import java.io.IOException;
import java.nio.CharBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Properties;
import java.util.UUID;

import io.github.iy88.project2.account.AccountEmail;
import io.github.iy88.project2.account.AccountPasswordHash;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

final class AccountSetup {

    static final String DEMO_ADMIN = "admin@example.test";
    static final String DEMO_STUDENT = "student@example.test";

    private static final String INSERT = """
            INSERT INTO public.account (id, email_normalized, display_name, password_hash, email_verified_at,
                    role, teacher_qualification_status, account_status)
            VALUES (?, ?, ?, ?, clock_timestamp(), ?, ?, 'ENABLED')
            ON CONFLICT (email_normalized) DO NOTHING
            """;

    private AccountSetup() {}

    static void requirePassword(char[] password) {
        if (password == null) {
            throw new IllegalArgumentException("A password is required");
        }
        int length = Character.codePointCount(password, 0, password.length);
        if (length < 12 || length > 256 || CharBuffer.wrap(password).chars().allMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("Password must contain 12 to 256 Unicode characters and not be blank");
        }
    }

    static boolean createAdministrator(DatabaseSettings settings, String email, String name, char[] password) {
        requirePassword(password);
        String normalized = AccountEmail.requireNormalized(email);
        String displayName = name.strip();
        if (displayName.isEmpty() || displayName.codePointCount(0, displayName.length()) > 64) {
            throw new IllegalArgumentException("Administrator display name must contain 1 to 64 Unicode characters");
        }
        var jdbc = new JdbcTemplate(settings.dataSource());
        if (insert(jdbc, normalized, displayName, password, "ADMIN", "APPROVED")) {
            return true;
        }
        return existingAdministrator(jdbc, normalized);
    }

    private static boolean existingAdministrator(JdbcTemplate jdbc, String email) {
        Boolean enabledAdmin = jdbc.queryForObject("""
                SELECT role = 'ADMIN' AND account_status = 'ENABLED'
                FROM public.account WHERE email_normalized = ?
                """, Boolean.class, email);
        if (!Boolean.TRUE.equals(enabledAdmin)) {
            throw new IllegalArgumentException("Email belongs to a different or disabled account");
        }
        return false;
    }

    static String seedDemo(DatabaseSettings settings, Path file, String suppliedPassword) throws IOException {
        var properties = new Properties();
        try (var reader = Files.newBufferedReader(file)) {
            properties.load(reader);
        }
        if (!"true".equals(properties.getProperty("DEMO_SEED_ENABLED"))) {
            throw new IllegalArgumentException("Demo seed requires DEMO_SEED_ENABLED=true in the selected env file");
        }
        char[] password = suppliedPassword == null ? null : suppliedPassword.toCharArray();
        try {
            requirePassword(password);
            var source = settings.dataSource();
            var jdbc = new JdbcTemplate(source);
            var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
            return transactions.execute(status -> {
                boolean runtime = Maintenance.seedAsyncState(jdbc, settings.requiredTopologyVersion());
                boolean student = insert(jdbc, DEMO_STUDENT, "示例学生", password, "STUDENT", "NONE");
                boolean admin = insert(jdbc, DEMO_ADMIN, "示例管理员", password, "ADMIN", "APPROVED");
                return (runtime ? "Initialized async runtime state" : "Async runtime state already exists")
                        + "; demo accounts inserted: " + ((student ? 1 : 0) + (admin ? 1 : 0));
            });
        } finally {
            if (password != null) {
                Arrays.fill(password, '\0');
            }
        }
    }

    private static boolean insert(JdbcTemplate jdbc, String email, String name, char[] password,
            String role, String qualification) {
        return jdbc.update(INSERT, UUID.randomUUID(), email, name, AccountPasswordHash.encode(password),
                role, qualification) == 1;
    }
}
