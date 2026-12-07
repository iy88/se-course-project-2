package io.github.iy88.project2.account;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class AccountConfiguration {

    @Bean
    AccountSessionIdentity accountSessionIdentity(JpaAccountQueries queries) {
        return new RepositoryAccountSessionIdentity(new JpaAccountRepository(queries));
    }
}
