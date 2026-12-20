package io.github.iy88.project2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

class ApplicationEnvFileTest {

    @TempDir
    Path directory;

    @Test
    void requiresExplicitFilePath() {
        assertThatThrownBy(() -> ApplicationEnvFile.load(new String[0])).hasMessageContaining("--env-file");
        assertThatThrownBy(() -> ApplicationEnvFile.load(new String[]{"--env-file=" + directory.resolve("missing")}))
                .isInstanceOf(IOException.class);
    }

    @Test
    void sharedDevelopmentFileExcludesOwnerCredentialsAndRespectsProcessEnvironment() throws IOException {
        var file = write("""
                APP_ENV=dev
                DATABASE_USERNAME=local_app
                DATABASE_OWNER_USERNAME=local_owner
                DATABASE_OWNER_PASSWORD=placeholder
                RABBITMQ_MANAGEMENT_URL=http://127.0.0.1:15672
                RABBITMQ_ADMIN_USERNAME=local_admin
                RABBITMQ_ADMIN_PASSWORD=placeholder
                ELASTICSEARCH_URL=http://127.0.0.1:9200
                ELASTICSEARCH_INDEX_PREFIX=rag-chunks-gdev-
                REDIS_NAMESPACE=课程:开发
                """);

        var environment = new StandardEnvironment();
        environment.getPropertySources().replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new SystemEnvironmentPropertySource("systemEnvironment",
                        Map.of("DATABASE_USERNAME", "override", "APP_ROLE", "api")));
        ApplicationEnvFile.load(new String[]{"--env-file=" + file}).applyTo(environment);

        assertThat(environment.getProperty("DATABASE_USERNAME")).isEqualTo("override");
        assertThat(environment.getProperty("APP_ROLE")).isEqualTo("api");
        assertThat(environment.getProperty("REDIS_NAMESPACE")).isEqualTo("课程:开发");
        assertThat(environment.containsProperty("DATABASE_OWNER_USERNAME")).isFalse();
        assertThat(environment.containsProperty("DATABASE_OWNER_PASSWORD")).isFalse();
        assertThat(environment.containsProperty("RABBITMQ_MANAGEMENT_URL")).isFalse();
        assertThat(environment.containsProperty("RABBITMQ_ADMIN_USERNAME")).isFalse();
        assertThat(environment.containsProperty("RABBITMQ_ADMIN_PASSWORD")).isFalse();
        assertThat(environment.getProperty("ELASTICSEARCH_URL")).isEqualTo("http://127.0.0.1:9200");
        assertThat(environment.getProperty("ELASTICSEARCH_INDEX_PREFIX")).isEqualTo("rag-chunks-gdev-");
    }

    @Test
    void rejectsMaintenanceSettingsInAProductionRuntimeFile() throws IOException {
        var file = write("APP_ENV=prod\nRABBITMQ_MANAGEMENT_URL=http://127.0.0.1:15672\n");
        assertThatThrownBy(() -> ApplicationEnvFile.load(new String[]{"--env-file=" + file}))
                .hasMessageContaining("belongs in the maintenance environment file");
    }

    @Test
    void requiresExplicitModeAndRejectsConflictingProfile() throws IOException {
        var file = write("DATABASE_USERNAME=local_app\n");
        assertThatThrownBy(() -> ApplicationEnvFile.load(new String[]{"--env-file=" + file}))
                .hasMessageContaining("Set APP_ENV");

        var productionFile = write("APP_ENV=prod\n");
        var production = ApplicationEnvFile.load(new String[]{"--env-file=" + productionFile});
        var environment = new StandardEnvironment();
        environment.setActiveProfiles("dev");
        assertThat(production.mode()).isEqualTo("prod");
        assertThatThrownBy(() -> production.applyTo(environment)).hasMessageContaining("conflicts");
    }

    @Test
    void rejectsMissingOrInvalidProcessRole() throws IOException {
        var file = write("APP_ENV=dev\n");
        var loaded = ApplicationEnvFile.load(new String[]{"--env-file=" + file});

        assertThatThrownBy(() -> loaded.applyTo(environmentWithoutRole()))
                .hasMessageContaining("APP_ROLE");
        for (String role : List.of("", "API", "admin", "api ")) {
            var environment = environmentWithRole(role);
            assertThatThrownBy(() -> loaded.applyTo(environment)).hasMessageContaining("APP_ROLE");
        }
    }

    @Test
    void acceptsEachStrictRoleIndependentlyOfAppEnv() throws IOException {
        var production = ApplicationEnvFile.load(new String[]{"--env-file=" + write("APP_ENV=prod\n")});
        for (String role : List.of("api", "worker", "scheduler")) {
            var environment = environmentWithRole(role);
            production.applyTo(environment);
            assertThat(environment.getProperty("APP_ROLE")).isEqualTo(role);
        }
    }

    @Test
    void limitsSharedFileBrokerAndMailPropertiesToTheirOwningRoles() throws IOException {
        var file = write("""
                APP_ENV=dev
                RABBITMQ_PUBLISHER_USERNAME=publisher
                RABBITMQ_PUBLISHER_PASSWORD=placeholder
                RABBITMQ_CONSUMER_USERNAME=consumer
                RABBITMQ_CONSUMER_PASSWORD=placeholder
                SMTP_USERNAME=mail
                SMTP_PASSWORD=placeholder
                """);
        var loaded = ApplicationEnvFile.load(new String[]{"--env-file=" + file});
        for (String role : List.of("api", "worker", "scheduler")) {
            var environment = environmentWithRole(role);
            loaded.applyTo(environment);
            for (String suffix : List.of("_USERNAME", "_PASSWORD")) {
                assertThat(environment.containsProperty("RABBITMQ_PUBLISHER" + suffix)).isEqualTo(role.equals("scheduler"));
                assertThat(environment.containsProperty("RABBITMQ_CONSUMER" + suffix)).isEqualTo(role.equals("worker"));
                assertThat(environment.containsProperty("SMTP" + suffix)).isEqualTo(role.equals("worker"));
            }
        }
    }

    @Test
    void rejectsRoleSuppliedByEnvironmentFile() throws IOException {
        var file = write("APP_ENV=dev\nAPP_ROLE=api\n");
        assertThatThrownBy(() -> ApplicationEnvFile.load(new String[]{"--env-file=" + file}))
                .hasMessageContaining("APP_ROLE")
                .hasMessageContaining("process environment");
    }

    private static StandardEnvironment environmentWithRole(String role) {
        var environment = new StandardEnvironment();
        environment.getPropertySources().replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new SystemEnvironmentPropertySource("systemEnvironment", Map.of("APP_ROLE", role)));
        return environment;
    }

    private static StandardEnvironment environmentWithoutRole() {
        var environment = new StandardEnvironment();
        environment.getPropertySources().replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new SystemEnvironmentPropertySource("systemEnvironment", Map.of()));
        return environment;
    }

    private Path write(String contents) throws IOException {
        return Files.writeString(directory.resolve(".env"), contents);
    }
}
