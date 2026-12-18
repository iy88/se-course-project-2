package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.maintenance.config.DatabaseSettings;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Local invitation history without sending email or minting activation tokens. */
public final class ShowcaseInvitations {
    private static final String GUEST = "guest@example.test";

    private ShowcaseInvitations() {
    }

    public static String seed(DatabaseSettings settings, Path file) throws IOException {
        settings.requireLocalDevelopmentDatabase();
        var source = settings.dataSource();
        var jdbc = new JdbcTemplate(source);
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
        try (var manifest = new DemoAccountManifest(file)) {
            transaction.executeWithoutResult(status -> {
                var credentials = new ArrayList<DemoAccountManifest.Credential>();
                AccountSetup.insertDemo(jdbc, credentials, GUEST, "郑雨青", "TEACHER", "APPROVED");
                if (credentials.isEmpty()) {
                    throw new IllegalStateException("The guest account already exists");
                }
                var admin = jdbc.queryForObject("""
                        SELECT id FROM public.account WHERE email_normalized = 'dean@example.test'
                        AND role = 'ADMIN' AND account_status = 'ENABLED'
                        """, UUID.class);
                var teacher = jdbc.queryForObject("SELECT id FROM public.account WHERE email_normalized = ?",
                        UUID.class, GUEST);
                history(jdbc, admin, teacher);
                manifest.write(credentials);
            });
            return manifest.complete(1);
        }
    }

    private static void history(JdbcTemplate jdbc, UUID admin, UUID teacher) {
        jdbc.update("""
                INSERT INTO public.account_invitation
                    (id, email_normalized, role, inviter_account_id, invitation_status, created_at,
                     expires_at, accepted_at, accepted_account_id)
                SELECT gen_random_uuid(), email, 'TEACHER', ?, state, now() - age_days * interval '1 day',
                       now() + remaining * interval '1 day', CASE WHEN state = 'ACCEPTED' THEN clock_timestamp() END,
                       CASE WHEN state = 'ACCEPTED' THEN cast(? AS uuid) END
                FROM (VALUES (?, 'ACCEPTED', 1, 2), ('survey@example.test', 'PENDING', 1, 5),
                             ('former@example.test', 'EXPIRED', 8, -2), ('backup@example.test', 'CANCELLED', 3, 1))
                     AS invitations(email, state, age_days, remaining)
                """, admin, teacher, GUEST);
        jdbc.update("""
                INSERT INTO public.teacher_qualification_application
                    (id, account_id, source, application_status, submitted_at, decided_at, decided_by,
                     decided_by_role, revision)
                VALUES (?, ?, 'ADMIN_CREATED', 'APPROVED', clock_timestamp(), clock_timestamp(), ?, 'ADMIN', 1)
                """, UUID.randomUUID(), teacher, admin);
    }
}
