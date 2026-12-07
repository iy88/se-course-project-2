package io.github.iy88.project2.maintenance;

import java.io.IOException;
import java.nio.CharBuffer;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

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
