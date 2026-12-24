package io.github.iy88.project2;

import io.github.iy88.project2.runtime.AppRole;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Profiles;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.env.StandardEnvironment;

final class ApplicationEnvFile {

    private static final List<String> MAINTENANCE_KEYS = List.of(
            "DATABASE_OWNER_USERNAME", "DATABASE_OWNER_PASSWORD",
            "RABBITMQ_MANAGEMENT_URL", "RABBITMQ_ADMIN_USERNAME", "RABBITMQ_ADMIN_PASSWORD");

    private final Properties settings;
    private final String mode;

    private ApplicationEnvFile(Properties settings, String mode) {
        this.settings = settings;
        this.mode = mode;
    }

    static ApplicationEnvFile load(String[] args) throws IOException {
        var paths = new DefaultApplicationArguments(args).getOptionValues("env-file");
        if (paths == null || paths.size() != 1 || paths.getFirst().isBlank()) {
            throw new IllegalArgumentException("Specify exactly one --env-file=<path>");
        }

        var settings = new Properties();
        try (var reader = Files.newBufferedReader(Path.of(paths.getFirst()))) {
            settings.load(reader);
        }
        String mode = settings.getProperty("APP_ENV");
        if (!"dev".equals(mode) && !"prod".equals(mode)) {
            throw new IllegalArgumentException("Set APP_ENV=dev or APP_ENV=prod in the specified environment file");
        }
        if (settings.containsKey(AppRole.PROPERTY)) {
            throw new IllegalArgumentException(AppRole.PROPERTY + " must be provided by the process environment");
        }
        for (String key : MAINTENANCE_KEYS) {
            if (settings.remove(key) != null && "prod".equals(mode)) {
                throw new IllegalArgumentException(key + " belongs in the maintenance environment file");
            }
        }
        configureRecovery(args, settings, mode);
        return new ApplicationEnvFile(settings, mode);
    }

    private static void configureRecovery(String[] args, Properties settings, String mode) throws IOException {
        var options = new DefaultApplicationArguments(args);
        var owners = options.getOptionValues("recovery-owner-file");
        if (owners != null || options.containsOption("recovery")) {
            if (owners == null || owners.size() != 1 || !options.containsOption("recovery")) {
                throw new IllegalArgumentException("Recovery requires both command and maintenance file");
            }
            var maintenance = new Properties();
            try (var reader = Files.newBufferedReader(Path.of(owners.getFirst()))) {
                maintenance.load(reader);
            }
            if (!mode.equals(maintenance.getProperty("APP_ENV"))
                    || !maintenance.getProperty("DATABASE_URL", "").equals(settings.getProperty("DATABASE_URL"))
                    || maintenance.getProperty("DATABASE_OWNER_USERNAME", "").isBlank()
                    || maintenance.getProperty("DATABASE_OWNER_PASSWORD", "").isBlank()) {
                throw new IllegalArgumentException("Recovery database or maintenance login mismatch");
            }
            settings.setProperty("DATABASE_USERNAME", maintenance.getProperty("DATABASE_OWNER_USERNAME"));
            settings.setProperty("DATABASE_PASSWORD", maintenance.getProperty("DATABASE_OWNER_PASSWORD"));
        }
    }

    String mode() {
        return mode;
    }

    void applyTo(ConfigurableEnvironment environment) {
        String processMode = environment.getProperty("APP_ENV");
        String oppositeMode = "dev".equals(mode) ? "prod" : "dev";
        if ((processMode != null && !mode.equals(processMode))
                || environment.acceptsProfiles(Profiles.of(oppositeMode))) {
            throw new IllegalArgumentException("The requested Spring profile or APP_ENV conflicts with the environment file");
        }
        for (String key : MAINTENANCE_KEYS) {
            if (environment.containsProperty(key)) {
                throw new IllegalArgumentException(key + " is only for the maintenance CLI");
            }
        }
        AppRole role = AppRole.require(environment.getProperty(AppRole.PROPERTY));
        Properties runtime = new Properties();
        runtime.putAll(settings);
        if (role != AppRole.SCHEDULER) {
            runtime.remove("RABBITMQ_PUBLISHER_USERNAME");
            runtime.remove("RABBITMQ_PUBLISHER_PASSWORD");
        }
        if (role != AppRole.WORKER) {
            runtime.remove("RABBITMQ_CONSUMER_USERNAME");
            runtime.remove("RABBITMQ_CONSUMER_PASSWORD");
            runtime.remove("SMTP_USERNAME");
            runtime.remove("SMTP_PASSWORD");
        }
        environment.getPropertySources().addAfter(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new PropertiesPropertySource("project2EnvFile", runtime));
    }
}
