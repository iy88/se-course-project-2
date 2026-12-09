package io.github.iy88.project2.account.security;

import io.github.iy88.project2.account.kernel.AccountLifecycleRepository;
import io.github.iy88.project2.account.session.AccountSessionRevocation;
import io.github.iy88.project2.account.session.AccountSessionService;
import io.github.iy88.project2.account.session.AccountRateLimitSettings;
import io.github.iy88.project2.account.session.SessionRedis;
import io.github.iy88.project2.account.session.SessionSettings;
import io.github.iy88.project2.account.verification.AccountVerificationCrypto;
import io.github.iy88.project2.account.verification.AccountVerificationOutbox;
import io.github.iy88.project2.account.verification.AccountVerificationSettings;
import io.github.iy88.project2.account.verification.AccountVerificationStore;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
public class AccountLifecycleTestConfiguration {
    @Bean
    AccountSecurityAccounts accountSecurityAccounts(AccountLifecycleRepository accounts) {
        return new AccountSecurityAccountsAdapter(accounts);
    }

    @Bean
    AccountLifecycleSecurity accountLifecycleSecurity(ObjectProvider<AccountSecurityAccounts> accounts,
            AccountVerificationStore store, AccountVerificationCrypto crypto, AccountVerificationOutbox outbox,
            SessionRedis redis, SessionSettings settings, AccountVerificationSettings verificationSettings,
            AccountRateLimitSettings rateLimits, AccountSessionService sessions, AccountSessionRevocation revoker,
            PlatformTransactionManager manager) {
        return new AccountLifecycleSecurity(accounts, store, crypto, outbox, redis, settings, verificationSettings,
                rateLimits, sessions, revoker, manager);
    }
}
