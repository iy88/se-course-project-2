package io.github.iy88.project2.account.config;

import io.github.iy88.project2.account.profile.OssAccountAvatarStorage;
import io.github.iy88.project2.account.session.AccountRateLimitSettings;
import io.github.iy88.project2.account.verification.AccountVerificationSettings;
import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.outbox.OutboxOwnership;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.postgresql.JpaConsumerReceiptStore;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;

import jakarta.persistence.EntityManager;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
class AccountLifecycleConfiguration {
    @Bean
    AccountRateLimitSettings accountRateLimitSettings(Environment environment) {
        return AccountRateLimitSettings.from(environment);
    }

    @Bean
    AccountVerificationSettings accountVerificationSettings(
            @Value("${ACCOUNT_INVITATION_TTL}") String invitationTtl,
            @Value("${ACCOUNT_EMAIL_VERIFICATION_TTL}") String emailVerificationTtl,
            @Value("${ACCOUNT_VERIFICATION_RETENTION}") String expiredVerificationRetention) {
        return AccountVerificationSettings.parse(invitationTtl, emailVerificationTtl,
                expiredVerificationRetention);
    }

    @Bean(destroyMethod = "close")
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
            PlatformTransactionManager transactions, ObjectProvider<OutboxOwnership> ownership) {
        return new JpaOutboxStore(entities, notifications, transactions, ownership.getIfAvailable());
    }

    @Bean
    ConsumerReceiptStore consumerReceiptStore(EntityManager entities) {
        return new JpaConsumerReceiptStore(entities);
    }
}
