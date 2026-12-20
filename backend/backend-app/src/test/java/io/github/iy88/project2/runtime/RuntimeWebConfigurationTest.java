package io.github.iy88.project2.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.net.InetAddress;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.server.ConfigurableWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;

class RuntimeWebConfigurationTest {
    private final RuntimeWebConfiguration configuration = new RuntimeWebConfiguration();

    @Test
    void apiRoleKeepsConfiguredBindAddress() {
        ConfigurableWebServerFactory factory = mock(ConfigurableWebServerFactory.class);
        configuration.roleLoopbackCustomizer(AppRole.API).customize(factory);
        verifyNoInteractions(factory);
    }

    @Test
    void workerAndSchedulerBindOnlyToLoopback() throws Exception {
        for (AppRole role : new AppRole[] {AppRole.WORKER, AppRole.SCHEDULER}) {
            ConfigurableWebServerFactory factory = mock(ConfigurableWebServerFactory.class);
            WebServerFactoryCustomizer<ConfigurableWebServerFactory> customizer =
                    configuration.roleLoopbackCustomizer(role);
            customizer.customize(factory);
            verify(factory).setAddress(InetAddress.getByName("127.0.0.1"));
            assertThat(InetAddress.getByName("127.0.0.1").isLoopbackAddress()).isTrue();
        }
    }
}
