package io.github.iy88.project2.smtp;

import jakarta.mail.MessagingException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;

public final class SmtpDelivery implements MailDelivery {

    public enum Security { STARTTLS, SMTPS, PLAINTEXT }

    public static final Timeouts DEFAULT_TIMEOUTS = new Timeouts(
            Duration.ofSeconds(10), Duration.ofSeconds(10), Duration.ofSeconds(10));

    private final JavaMailSender sender;
    private final String from;

    public SmtpDelivery(String host, int port, Security security, String username, String password, String from) {
        this(host, port, security, username, password, from, DEFAULT_TIMEOUTS);
    }

    public SmtpDelivery(String host, int port, Security security, String username, String password, String from,
            Timeouts timeouts) {
        this(configure(host, port, security, username, password, timeouts), from);
    }

    SmtpDelivery(JavaMailSender sender, String from) {
        this.sender = sender;
        this.from = from;
    }

    @Override
    public void sendHtml(String recipient, String subject, String html) {
        try {
            var message = sender.createMimeMessage();
            var helper = new MimeMessageHelper(message, StandardCharsets.UTF_8.name());
            helper.setFrom(from);
            helper.setTo(recipient);
            helper.setSubject(subject);
            helper.setText(html, true);
            sender.send(message);
        } catch (MessagingException | MailException failure) {
            throw new IllegalStateException("SMTP delivery failed");
        }
    }

    private static JavaMailSenderImpl configure(String host, int port, Security security,
            String username, String password, Timeouts timeouts) {
        requireSecureTransportOutsideLoopback(host, security);
        var sender = new JavaMailSenderImpl();
        sender.setHost(host);
        sender.setPort(port);
        sender.setUsername(username);
        sender.setPassword(password);
        sender.setDefaultEncoding("UTF-8");
        var properties = sender.getJavaMailProperties();
        properties.setProperty("mail.smtp.auth", Boolean.toString(security != Security.PLAINTEXT));
        properties.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        properties.setProperty("mail.smtp.ssl.enable", Boolean.toString(security == Security.SMTPS));
        properties.setProperty("mail.smtp.starttls.enable", Boolean.toString(security == Security.STARTTLS));
        properties.setProperty("mail.smtp.starttls.required", Boolean.toString(security == Security.STARTTLS));
        properties.setProperty("mail.smtp.connectiontimeout", Long.toString(timeouts.connection().toMillis()));
        properties.setProperty("mail.smtp.timeout", Long.toString(timeouts.read().toMillis()));
        properties.setProperty("mail.smtp.writetimeout", Long.toString(timeouts.write().toMillis()));
        return sender;
    }

    private static void requireSecureTransportOutsideLoopback(String host, Security security) {
        if (security == Security.PLAINTEXT && !isLoopback(host)) {
            throw new IllegalArgumentException("Plaintext SMTP is restricted to loopback test hosts");
        }
    }

    private static boolean isLoopback(String host) {
        return "localhost".equalsIgnoreCase(host)
                || "127.0.0.1".equals(host)
                || "::1".equals(host)
                || "[::1]".equals(host);
    }

    public record Timeouts(Duration connection, Duration read, Duration write) {
        public Timeouts {
            requirePositive("SMTP_CONNECTION_TIMEOUT_MS", connection);
            requirePositive("SMTP_READ_TIMEOUT_MS", read);
            requirePositive("SMTP_WRITE_TIMEOUT_MS", write);
        }

        private static void requirePositive(String key, Duration value) {
            if (value == null || value.toMillis() < 1 || value.toMillis() > 120_000) {
                throw new IllegalArgumentException(key + " must be from 1 to 120000 milliseconds");
            }
        }
    }
}
