package io.github.iy88.project2.runtime;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
class RuntimeRoleConfiguration {

    @Bean
    AppRole appRole(Environment environment) {
        return AppRole.require(environment.getProperty(AppRole.PROPERTY));
    }
}
