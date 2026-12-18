package io.github.iy88.project2.maintenance.database;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import io.github.iy88.project2.maintenance.config.DatabaseSettings;
import io.github.iy88.project2.maintenance.config.ExternalSettings;
import java.time.Duration;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

class DemoSeedRuntimeTest {
    @Test
    void wiresRealReviewServicesAndJpaTransactionManager() {
        var settings = new DatabaseSettings("jdbc:postgresql://127.0.0.1:1/demo", "seed", "unused", "dev",
                "owner", "unused-owner", "topology", Duration.ofDays(1));
        var context = new DemoContext(settings, new ExternalSettings(new Properties()), UUID.randomUUID());
        try (var runtime = DemoSeedRuntime.open(context)) {
            assertNotNull(runtime.reviews());
            assertInstanceOf(JpaTransactionManager.class, runtime.transactionManager());
        }
    }
}
