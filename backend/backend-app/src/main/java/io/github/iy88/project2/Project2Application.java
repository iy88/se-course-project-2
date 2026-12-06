package io.github.iy88.project2;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.web.server.ConfigurableWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.util.StringUtils;

@SpringBootApplication
public class Project2Application {
    public static void main(String[] args) {
        SpringApplication.run(Project2Application.class, args);
    }

    @Bean
    WebServerFactoryCustomizer<ConfigurableWebServerFactory> explicitServerPort(Environment environment) {
        String port = environment.getProperty("server.port");
        if (!StringUtils.hasText(port)) {
            throw new IllegalArgumentException("Set PROJECT2_BACKEND_PORT or server.port explicitly");
        }
        int configuredPort = Integer.parseInt(port);
        return factory -> factory.setPort(configuredPort);
    }
}
