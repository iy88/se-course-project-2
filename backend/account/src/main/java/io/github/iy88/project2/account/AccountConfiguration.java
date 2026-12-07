package io.github.iy88.project2.account;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
class AccountConfiguration {

    @Bean
    AccountSessionIdentity accountSessionIdentity(JdbcTemplate jdbcTemplate) {
        return new JdbcAccountSessionIdentity(jdbcTemplate);
    }
}
