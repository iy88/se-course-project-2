package io.github.iy88.project2.account.session;

import io.github.iy88.project2.account.kernel.AccountSessionIdentity;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class AccountConfiguration {

    @Bean
    AccountSessionIdentity accountSessionIdentity(JpaAccountQueries queries) {
        return new RepositoryAccountSessionIdentity(new JpaAccountRepository(queries));
    }
}
