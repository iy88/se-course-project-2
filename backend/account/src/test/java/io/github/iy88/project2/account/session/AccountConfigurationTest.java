package io.github.iy88.project2.account.session;

import io.github.iy88.project2.account.kernel.AccountSessionIdentity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class AccountConfigurationTest {

    @Test
    void exposesExactlyOneFormalAccountSessionIdentityBean() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(JpaAccountQueries.class, () -> mock(JpaAccountQueries.class));
            context.register(AccountConfiguration.class);
            context.refresh();

            var beans = context.getBeansOfType(AccountSessionIdentity.class);
            assertThat(beans).hasSize(1);
            assertThat(beans.values().iterator().next()).isInstanceOf(RepositoryAccountSessionIdentity.class);
        }
    }
}
