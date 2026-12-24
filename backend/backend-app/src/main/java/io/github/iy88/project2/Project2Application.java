package io.github.iy88.project2;

import java.io.IOException;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.web.server.ConfigurableWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.util.StringUtils;

@SpringBootApplication
public class Project2Application {
    public static void main(String[] args) throws IOException {
        var application = new SpringApplication(Project2Application.class);
        var envFile = ApplicationEnvFile.load(args);
        application.setAdditionalProfiles(envFile.mode());
        application.addInitializers(context -> envFile.applyTo(context.getEnvironment()));
        var command = new org.springframework.boot.DefaultApplicationArguments(args).getOptionValues("recovery");
        if (command == null) {
            application.run(args);
            return;
        }
        if (command.size() != 1 || !"api".equals(System.getenv("APP_ROLE"))) {
            throw new IllegalArgumentException("Recovery requires one local command and APP_ROLE=api");
        }
        try (var context = application.run(args)) {
            var operations = context.getBean(io.github.iy88.project2.runtime.ledger.RecoveryCommands.class);
            System.out.println(operations.execute(command.getFirst()));
        }
    }

    @Bean
    WebServerFactoryCustomizer<ConfigurableWebServerFactory> configuredServerPort(Environment environment) {
        if (environment.containsProperty("recovery")) {
            return factory -> factory.setPort(-1);
        }
        String port = environment.getProperty("server.port");
        if (!StringUtils.hasText(port)) {
            throw new IllegalArgumentException("APP_BACKEND_PORT or server.port must not be blank");
        }
        int configuredPort = Integer.parseInt(port);
        return factory -> factory.setPort(configuredPort);
    }
}
