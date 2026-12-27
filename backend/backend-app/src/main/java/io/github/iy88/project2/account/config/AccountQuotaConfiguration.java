package io.github.iy88.project2.account.config;

import io.github.iy88.project2.account.quota.AccountQuotaService;
import io.github.iy88.project2.account.quota.OwnAccountQuota;
import io.github.iy88.project2.account.quota.QuotaPolicySettings;
import io.github.iy88.project2.contracts.course.ModelBudgetPort.AuthorizationRequest;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort.Operation;
import io.github.iy88.project2.model.AdminUsageReader;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.Map;
import java.util.function.Function;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
class AccountQuotaConfiguration {
    @Bean
    QuotaPolicySettings quotaPolicySettings(Environment environment) {
        return new QuotaPolicySettings(decimal(environment, "APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT"),
                decimal(environment, "APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT"),
                required(environment, "APP_LLM_QUOTA_PRICING_VERSION"));
    }

    @Bean
    AccountQuotaService accountQuotaService(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            Environment environment, QuotaPolicySettings policy) {
        return new AccountQuotaService(jdbc, transactions, configuredRates(environment), policy.pricingVersion());
    }

    static Function<AuthorizationRequest, ModelCosting.Rates> configuredRates(Environment environment) {
        var prices = Map.of(
                Operation.EMBEDDING, modelRates(environment, "EMBEDDING", false),
                Operation.RERANK, modelRates(environment, "RERANKER", false),
                Operation.GENERATION, modelRates(environment, "GENERAL", true));
        return request -> {
            ModelRates model = prices.get(request.operation());
            if (!"dashscope".equals(request.provider()) || !request.model().equals(model.modelId())) {
                throw new IllegalArgumentException("No configured credit rate for " + request.operation());
            }
            return model.rates();
        };
    }

    private static ModelRates modelRates(Environment environment, String role, boolean generation) {
        String modelId = required(environment, "DASHSCOPE_" + role + "_MODEL");
        String prefix = "APP_LLM_QUOTA_" + role;
        BigDecimal input = decimal(environment, prefix + "_INPUT_CREDITS_PER_MILLION_TOKENS");
        BigDecimal output = generation ? decimal(environment, prefix + "_OUTPUT_CREDITS_PER_MILLION_TOKENS") : null;
        BigDecimal cacheHit = generation ? decimal(environment, prefix + "_CACHE_HIT_CREDITS_PER_MILLION_TOKENS") : null;
        return new ModelRates(modelId, new ModelCosting.Rates(input, output, cacheHit));
    }

    private static BigDecimal decimal(Environment environment, String key) {
        try {
            return new BigDecimal(required(environment, key));
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException(key + " must be a decimal credit value", failure);
        }
    }

    private static String required(Environment environment, String key) {
        String value = environment.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(key + " must be configured");
        }
        return value.trim();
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
    ApplicationRunner llmQuotaPolicyBootstrap(AccountQuotaService service, QuotaPolicySettings policy) {
        return args -> service.bootstrapPolicy(policy);
    }
}
