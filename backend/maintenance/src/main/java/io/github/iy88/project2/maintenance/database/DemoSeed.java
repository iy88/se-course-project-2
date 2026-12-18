package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.maintenance.config.DatabaseSettings;
import io.github.iy88.project2.maintenance.config.ExternalSettings;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;

public final class DemoSeed {
    private DemoSeed() { }

    public static String seed(DatabaseSettings settings, ExternalSettings external, Path output)
            throws IOException {
        if (!settings.url().equals(external.required("DATABASE_URL"))
                || !settings.environment().equals(external.required("APP_ENV"))) {
            throw new IllegalArgumentException("Database target conflicts with the maintenance file");
        }
        external.verifiedBucket(external.required("OSS_MATERIAL_BUCKET"));
        if (!external.required("OSS_PREFIX").matches("[a-zA-Z0-9_-]+(/[a-zA-Z0-9_-]+)*")) {
            throw new IllegalArgumentException("Use a dedicated OSS prefix");
        }
        var jdbc = new JdbcTemplate(settings.dataSource());
        List<UUID> epochs = jdbc.queryForList("""
                SELECT recovery_epoch FROM public.async_runtime_state WHERE singleton AND gate_state = 'OPEN'
                  AND topology_version = ?
                """, UUID.class, settings.requiredTopologyVersion());
        if (epochs.isEmpty()) {
            throw new IllegalStateException("Demo requires an initialized, open runtime");
        }
        DemoContext ctx = new DemoContext(settings, external, epochs.getFirst());
        try (var manifest = new DemoAccountManifest(output)) {
            int count = ctx.transactions.execute(status -> populate(ctx, manifest));
            return manifest.complete(count);
        }
    }

    private static int populate(DemoContext ctx, DemoAccountManifest manifest) {
        ctx.jdbc.execute("SELECT pg_advisory_xact_lock(hashtextextended('project2.demo.seed', 0))");
        if (Boolean.TRUE.equals(ctx.jdbc.queryForObject(
                "SELECT EXISTS (SELECT FROM public.course WHERE id = ?)", Boolean.class, ctx.id("course:course0")))) {
            return 0;
        }
        if (Boolean.TRUE.equals(ctx.jdbc.queryForObject("""
                SELECT EXISTS (SELECT FROM public.course)
                    OR EXISTS (SELECT FROM public.material)
                    OR EXISTS (SELECT FROM public.material_open_feed_head WHERE last_seq > 0)
                """, Boolean.class))) {
            throw new IllegalStateException("Demo requires an empty teaching catalog");
        }
        int count = DemoAccounts.seed(ctx, manifest);
        try {
            DemoMaterialSeed.seed(ctx);
            DemoCourseSeed.seed(ctx);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        DemoActivitySeed.seed(ctx);
        ctx.insertNotifications();
        return count;
    }
}
