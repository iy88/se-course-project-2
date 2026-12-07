package io.github.iy88.project2.account;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class AccountConfigurationTest {

    @Test
    void exposesExactlyOneFormalAccountSessionIdentityBean() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(JdbcTemplate.class, () -> new JdbcTemplate(new DriverManagerDataSource()));
            context.register(AccountConfiguration.class);
            context.refresh();

            var beans = context.getBeansOfType(AccountSessionIdentity.class);
            assertThat(beans).hasSize(1);
            assertThat(beans.values().iterator().next()).isInstanceOf(JdbcAccountSessionIdentity.class);
        }
    }
}
