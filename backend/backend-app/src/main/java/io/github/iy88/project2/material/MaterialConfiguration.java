package io.github.iy88.project2.material;

import io.github.iy88.project2.account.kernel.AccountLifecycleRepository;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity;
import io.github.iy88.project2.material.extraction.DefaultMaterialTextExtractor;
import io.github.iy88.project2.material.extraction.MaterialExtractionLimits;
import io.github.iy88.project2.material.extraction.MaterialTextExtractor;
import io.github.iy88.project2.material.kernel.MaterialAccounts;
import io.github.iy88.project2.material.oss.OssMaterialObjectStorage;
import io.github.iy88.project2.material.upload.MaterialObjectStorage;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** Wires material adapters that live in the application module. */
@Configuration(proxyBeanMethods = false)
public class MaterialConfiguration {
    @Bean(destroyMethod = "close")
    MaterialObjectStorage materialObjectStorage(Environment environment) {
        return new OssMaterialObjectStorage(environment);
    }

    // The planned deadline is only recorded as deadlineAt on the extraction attempt. It does not
    // cancel threads or connections and does not interrupt the parser, so it is not an execution
    // guard. The legacy MATERIAL_EXTRACTION_TIMEOUT_SECONDS remains as a fallback placeholder.
    @Bean
    MaterialExtractionLimits materialExtractionLimits(
            @Value("${MATERIAL_MAX_UPLOAD_BYTES:104857600}") long uploadBytes,
            @Value("${MATERIAL_EXTRACTION_ZIP_ENTRY_MAX_BYTES:104857600}") long zipEntryMaxBytes,
            @Value("${MATERIAL_EXTRACTION_ZIP_TOTAL_MAX_BYTES:268435456}") long zipTotalMaxBytes,
            @Value("${MATERIAL_EXTRACTION_PLANNED_DEADLINE_SECONDS:"
                    + "${MATERIAL_EXTRACTION_TIMEOUT_SECONDS:120}}")
            long plannedDeadlineSeconds,
            @Value("${MATERIAL_EXTRACTION_RETRY_DELAYS_SECONDS:5,30,120}") String retryDelaysSeconds) {
        if (zipEntryMaxBytes < uploadBytes) {
            throw new IllegalArgumentException("MATERIAL_EXTRACTION_ZIP_ENTRY_MAX_BYTES must cover uploads.");
        }
        return new MaterialExtractionLimits(zipEntryMaxBytes, zipTotalMaxBytes,
                Duration.ofSeconds(plannedDeadlineSeconds),
                MaterialExtractionLimits.parseRetryDelays(retryDelaysSeconds));
    }

    @Bean
    MaterialTextExtractor materialTextExtractor(MaterialExtractionLimits limits) {
        return new DefaultMaterialTextExtractor(limits);
    }

    @Bean
    java.time.Clock materialClock() {
        return java.time.Clock.systemUTC();
    }

    @Bean
    MaterialAccounts materialAccounts(AccountLifecycleRepository accounts) {
        return new MaterialAccounts() {
            @Override
            public Map<UUID, String> displayNames(java.util.Collection<UUID> accountIds) {
                Map<UUID, String> names = new HashMap<>();
                for (UUID id : accountIds) {
                    accounts.account(id, false).ifPresent(account -> names.put(id, account.summary().displayName()));
                }
                return names;
            }

            @Override
            public boolean eligibleMaintainer(UUID accountId) {
                return accounts.account(accountId, false).map(account -> {
                    AccountLifecycleViews.Summary summary = account.summary();
                    boolean contentRole = summary.role() == AccountSessionIdentity.Role.TEACHER
                            || summary.role() == AccountSessionIdentity.Role.ADMIN;
                    return contentRole && account.enabled();
                }).orElse(false);
            }
        };
    }
}
