package io.github.iy88.project2.account.session;

import io.github.iy88.project2.account.kernel.AccountSessionIdentity;
import io.github.iy88.project2.http.ApiFailure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.HttpStatus;

class AccountIdentityProviderTest {
    @Test
    void failsClosedWhenNoAccountBeanIsRegistered() {
        var beans = new StaticListableBeanFactory();
        var provider = new AccountIdentityProvider(beans.getBeanProvider(AccountSessionIdentity.class));

        assertThatThrownBy(provider::requireAvailable).isInstanceOfSatisfying(ApiFailure.class, failure -> {
            assertThat(failure.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(failure.code()).isEqualTo("DEPENDENCY_UNAVAILABLE");
        });
    }

    @Test
    void resolvesTheRegisteredAccountBean() {
        var beans = new StaticListableBeanFactory();
        var identity = mock(AccountSessionIdentity.class);
        beans.addBean("accountIdentity", identity);

        var provider = new AccountIdentityProvider(beans.getBeanProvider(AccountSessionIdentity.class));

        assertThat(provider.requireAvailable()).isSameAs(identity);
    }
}
