package io.github.iy88.project2.material;

import io.github.iy88.project2.account.kernel.AccountLifecycleRepository;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity;
import io.github.iy88.project2.material.extraction.DefaultMaterialTextExtractor;
import io.github.iy88.project2.material.extraction.MaterialTextExtractor;
import io.github.iy88.project2.material.kernel.MaterialAccounts;
import io.github.iy88.project2.material.oss.OssMaterialObjectStorage;
import io.github.iy88.project2.material.upload.MaterialObjectStorage;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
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

    @Bean
    MaterialTextExtractor materialTextExtractor() {
        return new DefaultMaterialTextExtractor();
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
