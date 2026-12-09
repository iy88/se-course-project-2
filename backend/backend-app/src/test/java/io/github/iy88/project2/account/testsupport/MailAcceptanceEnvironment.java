package io.github.iy88.project2.account.testsupport;

import io.github.iy88.project2.account.verification.AccountInvitationLinks;
import io.github.iy88.project2.smtp.SmtpDelivery;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.Properties;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;

/** Mail-specific runtime settings, kept outside committed files. */
public final class MailAcceptanceEnvironment {
    private final Properties values;

    private MailAcceptanceEnvironment(Properties values) {
        this.values = values;
    }

    public static MailAcceptanceEnvironment load(Path runtimeFile, Path mailFile) throws IOException {
        var values = new Properties();
        load(runtimeFile, values);
        load(mailFile, values);
        if (!"dev".equals(values.getProperty("APP_ENV"))) {
            throw new IllegalArgumentException("Mail acceptance requires a disposable dev environment");
        }
        var environment = new MailAcceptanceEnvironment(values);
        if (!environment.required("RABBITMQ_VHOST").matches("sk03-mail-it-[a-z0-9][a-z0-9-]*")) {
            throw new IllegalArgumentException("Mail acceptance requires a dedicated RabbitMQ vhost (sk03-mail-it-...)");
        }
        return environment;
    }

    public String address(String tag) {
        if (tag == null || !tag.matches("[a-z0-9-]{1,40}")) {
            throw new IllegalArgumentException("Mail tag is invalid");
        }
        String base = required("MAIL_TEST_ADDRESS");
        if (base.contains("{tag}")) {
            return base.replace("{tag}", tag);
        }
        int at = base.lastIndexOf('@');
        if (at < 1 || at == base.length() - 1) {
            throw new IllegalArgumentException("MAIL_TEST_ADDRESS must be an email address");
        }
        return base.substring(0, at) + "+" + tag + "@" + base.substring(at + 1);
    }

    public SmtpDelivery smtp() {
        String security = required("SMTP_SECURITY").toUpperCase(Locale.ROOT);
        if ("TLS".equals(security)) {
            security = "SMTPS";
        }
        return new SmtpDelivery(required("SMTP_HOST"), Integer.parseInt(required("SMTP_PORT")),
                SmtpDelivery.Security.valueOf(security), required("SMTP_USERNAME"), required("SMTP_PASSWORD"),
                required("SMTP_FROM"), new SmtpDelivery.Timeouts(
                        milliseconds("SMTP_CONNECTION_TIMEOUT_MS", 10_000),
                        milliseconds("SMTP_READ_TIMEOUT_MS", 10_000),
                        milliseconds("SMTP_WRITE_TIMEOUT_MS", 10_000)));
    }

    public AccountInvitationLinks links() {
        return AccountInvitationLinks.configured(teacherOrigin(), required("ACCOUNT_ADMIN_ACTIVATION_ORIGIN"));
    }

    public String teacherOrigin() {
        String origin = required("ACCOUNT_TEACHER_ACTIVATION_ORIGIN");
        return origin.endsWith("/") ? origin.substring(0, origin.length() - 1) : origin;
    }

    public MailpitInbox inbox() {
        String username = optional("MAIL_INBOX_USERNAME");
        String password = optional("MAIL_INBOX_PASSWORD");
        if ((username == null) != (password == null)) {
            throw new IllegalArgumentException("MAIL_INBOX_USERNAME and MAIL_INBOX_PASSWORD must be set together");
        }
        return new MailpitInbox(required("MAIL_INBOX_URL"), username, password);
    }

    public CachingConnectionFactory publisherConnection() {
        return springConnection("PUBLISHER");
    }

    public CachingConnectionFactory consumerConnection() {
        return springConnection("CONSUMER");
    }

    public com.rabbitmq.client.ConnectionFactory rabbitClient(String role) {
        var factory = new com.rabbitmq.client.ConnectionFactory();
        factory.setHost(required("RABBITMQ_HOST"));
        factory.setPort(Integer.parseInt(required("RABBITMQ_PORT")));
        factory.setVirtualHost(required("RABBITMQ_VHOST"));
        factory.setUsername(required("RABBITMQ_" + role + "_USERNAME"));
        factory.setPassword(required("RABBITMQ_" + role + "_PASSWORD"));
        factory.setAutomaticRecoveryEnabled(false);
        factory.setConnectionTimeout(3000);
        return factory;
    }

    private CachingConnectionFactory springConnection(String role) {
        var connection = new CachingConnectionFactory(rabbitClient(role));
        if ("PUBLISHER".equals(role)) {
            connection.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
            connection.setPublisherReturns(true);
        }
        return connection;
    }

    private String required(String key) {
        String value = optional(key);
        if (value == null) {
            throw new IllegalArgumentException(key + " is required for mail acceptance");
        }
        return value;
    }

    private String optional(String key) {
        String value = values.getProperty(key);
        return value == null || value.isBlank() ? null : value.strip();
    }

    private Duration milliseconds(String key, int fallback) {
        String value = optional(key);
        return Duration.ofMillis(value == null ? fallback : Integer.parseInt(value));
    }

    private static void load(Path file, Properties values) throws IOException {
        if (file == null) {
            return;
        }
        try (var reader = Files.newBufferedReader(file)) {
            values.load(reader);
        }
    }
}
