package io.github.iy88.project2;

import io.github.iy88.project2.acceptance.AcceptanceConfiguration;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

// TODO(#78, #79): Retire this separate manual launcher when the merged application can load the
// same opt-in acceptance fixtures without replacing provider-owned beans.
/** Explicitly targeted local server; intentionally outside the default *Test pattern. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT, properties = {
        "APP_ROLE=api", "server.port=18081", "server.address=127.0.0.1", "spring.main.banner-mode=off",
        "logging.level.root=INFO"
})
@ContextConfiguration(initializers = AcceptanceEnvironmentInitializer.class)
@ActiveProfiles("acceptance")
@Import(AcceptanceConfiguration.class)
class AcceptanceServerManual {
    @Test
    void servesUntilStopFileAppears() throws Exception {
        String configured = System.getProperty("i0203.stopFile");
        if (configured == null || configured.isBlank()) {
            throw new IllegalStateException("Set -Di0203.stopFile to the acceptance stop file");
        }
        Path stop = Path.of(configured);
        Files.deleteIfExists(stop);
        while (!Files.exists(stop)) {
            Thread.sleep(1000);
        }
    }
}
