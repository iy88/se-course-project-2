package io.github.iy88.project2.account.config;

import io.github.iy88.project2.account.profile.AccountAvatarStorage;
import io.github.iy88.project2.account.profile.OssAccountAvatarStorage;
import io.github.iy88.project2.account.session.AccountRateLimitSettings;
import io.github.iy88.project2.account.verification.AccountVerificationSettings;
import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.postgresql.JpaConsumerReceiptStore;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;

import jakarta.persistence.EntityManager;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
class AccountLifecycleConfiguration {
    @Bean
    AccountRateLimitSettings accountRateLimitSettings(Environment environment) {
        return AccountRateLimitSettings.from(environment);
    }

    @Bean
    AccountVerificationSettings accountVerificationSettings(
            @Value("${ACCOUNT_INVITATION_TTL:P1D}") String invitationTtl,
            @Value("${ACCOUNT_EMAIL_VERIFICATION_TTL:PT10M}") String emailVerificationTtl,
            @Value("${ACCOUNT_VERIFICATION_RETENTION:P1D}") String expiredVerificationRetention) {
        return AccountVerificationSettings.parse(invitationTtl, emailVerificationTtl,
                expiredVerificationRetention);
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(AccountAvatarStorage.class)
    OssAccountAvatarStorage accountAvatarStorage(Environment environment) {
        return new OssAccountAvatarStorage(environment);
    }

    @Bean
    RuntimeStateStore runtimeStateStore(EntityManager entities) {
        return new JpaRuntimeStateStore(entities);
    }

    @Bean
    PostgresOutboxNotification postgresOutboxNotification(EntityManager entities) {
        return new PostgresOutboxNotification(entities);
    }

    @Bean
    OutboxStore outboxStore(EntityManager entities, PostgresOutboxNotification notifications,
            PlatformTransactionManager transactions) {
        return new JpaOutboxStore(entities, notifications, transactions);
    }

    @Bean
    ConsumerReceiptStore consumerReceiptStore(EntityManager entities) {
        return new JpaConsumerReceiptStore(entities);
    }
}
