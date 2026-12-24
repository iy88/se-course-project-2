package io.github.iy88.project2.account.config;

import io.github.iy88.project2.account.quota.AccountQuotaService;
import io.github.iy88.project2.account.quota.OwnAccountQuota;
import io.github.iy88.project2.account.quota.QuotaPolicySettings;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort.Operation;
import io.github.iy88.project2.model.AdminUsageReader;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
class AccountQuotaConfiguration {
    private static final List<String> POLICY_KEYS = List.of("APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT",
            "APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT", "APP_LLM_QUOTA_PRICING_VERSION");

    @Bean
    AccountQuotaService accountQuotaService(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            Environment environment) {
        var prices = Map.of(
                Operation.EMBEDDING, modelRates(environment, "EMBEDDING", false),
                Operation.RERANK, modelRates(environment, "RERANKER", false),
                Operation.GENERATION, modelRates(environment, "GENERAL", true));
        String pricingVersion = environment.getProperty("APP_LLM_QUOTA_PRICING_VERSION");
        return new AccountQuotaService(jdbc, transactions, request -> {
            ModelRates model = prices.get(request.operation());
            if ("dashscope".equals(request.provider()) && request.model().equals(model.modelId())) {
                return model.rates();
            }
            return request.operation() == Operation.GENERATION ? ModelCosting.GENERATION : ModelCosting.INPUT_ONLY;
        }, pricingVersion == null ? null : pricingVersion.trim());
    }

    private static ModelRates modelRates(Environment environment, String role, boolean generation) {
        String modelId = environment.getProperty("DASHSCOPE_" + role + "_MODEL", "").trim();
        String prefix = "APP_LLM_QUOTA_" + role;
        BigDecimal input = rate(environment, prefix + "_INPUT_CREDITS_PER_MILLION_TOKENS");
        BigDecimal output = generation ? rate(environment, prefix + "_OUTPUT_CREDITS_PER_MILLION_TOKENS") : null;
        BigDecimal cacheHit = generation ? rate(environment, prefix + "_CACHE_HIT_CREDITS_PER_MILLION_TOKENS") : null;
        return new ModelRates(modelId, new ModelCosting.Rates(input, output, cacheHit));
    }

    private static BigDecimal rate(Environment environment, String key) {
        try {
            return new BigDecimal(environment.getProperty(key, "1").trim());
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException(key + " must be a decimal credit rate", failure);
        }
    }

    private record ModelRates(String modelId, ModelCosting.Rates rates) { }

    @Bean
    AdminUsageReader adminUsageReader(JdbcTemplate jdbc) {
        return new AdminUsageReader(jdbc, Clock.systemUTC());
    }

    @Bean
    OwnAccountQuota ownAccountQuota(JdbcTemplate jdbc) {
        return new OwnAccountQuota(jdbc);
    }

    @Bean
    ApplicationRunner llmQuotaPolicyBootstrap(AccountQuotaService service, Environment environment) {
        return args -> {
            if (POLICY_KEYS.stream().noneMatch(environment::containsProperty)) {
                return;
            }
            service.bootstrapPolicy(settings(environment));
        };
    }

    private static QuotaPolicySettings settings(Environment environment) {
        BigDecimal sevenDay = positiveCredit(environment, "APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT", "150");
        BigDecimal fiveHour = positiveCredit(environment, "APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT", "30");
        String pricingVersion = environment.getProperty("APP_LLM_QUOTA_PRICING_VERSION");
        if (pricingVersion == null || pricingVersion.isBlank()) {
            throw new IllegalArgumentException("APP_LLM_QUOTA_PRICING_VERSION must be configured");
        }
        return new QuotaPolicySettings(sevenDay, fiveHour, pricingVersion);
    }

    private static BigDecimal positiveCredit(Environment environment, String key, String defaultCredits) {
        try {
            return new BigDecimal(environment.getProperty(key, defaultCredits).trim());
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException(key + " must be a positive finite credit value", failure);
        }
    }
}
