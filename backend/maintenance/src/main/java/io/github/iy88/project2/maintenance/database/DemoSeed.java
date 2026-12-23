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
        external.verifiedBucket(external.required("OSS_QA_BUCKET"));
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
        if (seeded(ctx)) {
            return "No new demo accounts; existing credentials unchanged";
        }
        requireEmptyTeachingCatalog(ctx);
        DemoMaterialSeed.Prepared prepared = DemoMaterialSeed.prepare(ctx);
        DemoCoverSeed.Prepared covers = DemoCoverSeed.prepare(ctx);
        DemoQaSeed.Prepared samples = DemoQaSeed.prepare(ctx);
        DemoMaterialSeed.upload(ctx, prepared);
        DemoCoverSeed.upload(ctx, covers);
        DemoQaSeed.Prepared qa = DemoQaSeed.upload(ctx, samples);
        try (var manifest = new DemoAccountManifest(output); var runtime = DemoSeedRuntime.open(ctx)) {
            int count = runtime.transactions().execute(status -> populate(ctx, prepared, qa, manifest, runtime));
            return manifest.complete(count);
        }
    }

    private static int populate(DemoContext ctx, DemoMaterialSeed.Prepared prepared, DemoQaSeed.Prepared qa,
            DemoAccountManifest manifest, DemoSeedRuntime runtime) {
        ctx.jdbc.execute("SELECT pg_advisory_xact_lock(hashtextextended('project2.demo.seed', 0))");
        if (seeded(ctx)) {
            return 0;
        }
        requireEmptyTeachingCatalog(ctx);
        int count = DemoAccounts.seed(ctx, manifest);
        DemoMaterialSeed.insert(ctx, prepared);
        try {
            DemoCourseSeed.seed(ctx, runtime.reviews());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        DemoActivitySeed.seed(ctx, runtime.semanticEvents());
        DemoQaSeed.insert(ctx, qa);
        ctx.insertNotifications();
        return count;
    }

    private static boolean seeded(DemoContext ctx) {
        return Boolean.TRUE.equals(ctx.jdbc.queryForObject(
                "SELECT EXISTS (SELECT FROM public.course WHERE id = ?)", Boolean.class, ctx.id("course:course0")));
    }

    private static void requireEmptyTeachingCatalog(DemoContext ctx) {
        if (Boolean.TRUE.equals(ctx.jdbc.queryForObject("""
                SELECT EXISTS (SELECT FROM public.course)
                    OR EXISTS (SELECT FROM public.material)
                    OR EXISTS (SELECT FROM public.material_open_feed_head WHERE last_seq > 0)
                """, Boolean.class))) {
            throw new IllegalStateException("Demo requires an empty teaching catalog");
        }
    }
}
