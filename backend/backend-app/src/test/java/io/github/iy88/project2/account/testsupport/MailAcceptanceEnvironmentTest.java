package io.github.iy88.project2.account.testsupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MailAcceptanceEnvironmentTest {
    @TempDir
    Path directory;

    @ParameterizedTest
    @ValueSource(strings = {"/", "/kejian", "sk03-mail-it-", "sk03-other-it"})
    void rejectsSharedOrUnmarkedVhostsWhenLoading(String vhost) throws Exception {
        var settings = Files.writeString(directory.resolve("mail.env"), "APP_ENV=dev\nRABBITMQ_VHOST=" + vhost);
        assertThatThrownBy(() -> MailAcceptanceEnvironment.load(null, settings))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("dedicated RabbitMQ vhost");
    }

    @Test
    void preservesTheDedicatedVhostOnTheConnectionFactory() throws Exception {
        var settings = Files.writeString(directory.resolve("mail.env"), """
                APP_ENV=dev
                RABBITMQ_VHOST=sk03-mail-it-run-123
                RABBITMQ_HOST=127.0.0.1
                RABBITMQ_PORT=5672
                RABBITMQ_CONSUMER_USERNAME=test
                RABBITMQ_CONSUMER_PASSWORD=test
                """);
        var environment = MailAcceptanceEnvironment.load(null, settings);
        assertThat(environment.rabbitClient("CONSUMER").getVirtualHost()).isEqualTo("sk03-mail-it-run-123");
    }
}
