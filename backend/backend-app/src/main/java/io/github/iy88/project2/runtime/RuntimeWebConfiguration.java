package io.github.iy88.project2.runtime;

import java.net.InetAddress;
import java.net.UnknownHostException;
import org.springframework.boot.web.server.ConfigurableWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

@Configuration(proxyBeanMethods = false)
class RuntimeWebConfiguration {

    @Bean
    WebServerFactoryCustomizer<ConfigurableWebServerFactory> roleLoopbackCustomizer(AppRole role) {
        return new RoleLoopbackCustomizer(role);
    }

    private static final class RoleLoopbackCustomizer
            implements WebServerFactoryCustomizer<ConfigurableWebServerFactory>, Ordered {
        private final AppRole role;

        private RoleLoopbackCustomizer(AppRole role) {
            this.role = role;
        }

        @Override
        public void customize(ConfigurableWebServerFactory factory) {
            if (role.exposesBusinessApi()) {
                return;
            }
            try {
                factory.setAddress(InetAddress.getByName("127.0.0.1"));
            } catch (UnknownHostException failure) {
                throw new IllegalStateException("IPv4 loopback address is unavailable", failure);
            }
        }

        @Override
        public int getOrder() {
            return Ordered.LOWEST_PRECEDENCE;
        }
    }
}
