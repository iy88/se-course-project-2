package io.github.iy88.project2.http;

import io.github.iy88.project2.account.AccountAvatarStorage;
import io.github.iy88.project2.account.AccountIdentityOutbox;
import io.github.iy88.project2.postgresql.JdbcOutboxStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
class AccountLifecycleConfiguration {
    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(AccountAvatarStorage.class)
    OssAccountAvatarStorage accountAvatarStorage(Environment environment) {
        return new OssAccountAvatarStorage(environment);
    }

    @Bean
    @ConditionalOnMissingBean(AccountIdentityOutbox.class)
    AccountIdentityOutbox accountIdentityOutbox(JdbcTemplate jdbc) {
        return new JdbcOutboxStore(jdbc)::persist;
    }
}
