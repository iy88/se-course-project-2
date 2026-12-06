package io.github.iy88.project2;

import java.util.Map;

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
        var application = new SpringApplication(Project2Application.class);
        application.setDefaultProperties(Map.of("spring.config.import", "optional:file:backend/.env[.properties]"));
        application.run(args);
    }

    @Bean
    WebServerFactoryCustomizer<ConfigurableWebServerFactory> configuredServerPort(Environment environment) {
        String port = environment.getProperty("server.port");
        if (!StringUtils.hasText(port)) {
            throw new IllegalArgumentException("PROJECT2_BACKEND_PORT or server.port must not be blank");
        }
        int configuredPort = Integer.parseInt(port);
        return factory -> factory.setPort(configuredPort);
    }
}
