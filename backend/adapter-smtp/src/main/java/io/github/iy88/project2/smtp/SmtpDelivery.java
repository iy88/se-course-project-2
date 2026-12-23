package io.github.iy88.project2.smtp;

import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.BooleanSupplier;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.eclipse.angus.mail.smtp.SMTPTransport;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;

public final class SmtpDelivery implements MailDelivery {

    public enum Security { STARTTLS, SMTPS, PLAINTEXT }

    private final JavaMailSenderImpl sender;
    private final String from;

    public SmtpDelivery(String host, int port, Security security, String username, String password, String from,
            Timeouts timeouts) {
        this(configure(host, port, security, username, password, timeouts), from);
    }

    SmtpDelivery(JavaMailSenderImpl sender, String from) {
        this.sender = sender;
        this.from = from;
    }

    @Override
    public Result sendHtml(String recipient, String subject, String html, BooleanSupplier beginSubmission) {
        SubmissionMessage message;
        SMTPTransport transport;
        try {
            var session = sender.getSession();
            message = new SubmissionMessage(session, beginSubmission);
            var helper = new MimeMessageHelper(message, StandardCharsets.UTF_8.name());
            helper.setFrom(from);
            helper.setTo(recipient);
            helper.setSubject(subject);
            helper.setText(html, true);
            message.saveChanges();
            transport = (SMTPTransport) session.getTransport("smtp");
        } catch (MessagingException failure) {
            return Result.NOT_SENT;
        }

        try {
            transport.connect(sender.getHost(), sender.getPort(), sender.getUsername(), sender.getPassword());
            return submit(transport, message);
        } catch (MessagingException failure) {
            return rejection(transport.getLastReturnCode(), Result.NOT_SENT);
        } finally {
            closeTransport(transport);
        }
    }

    private static Result submit(SMTPTransport transport, SubmissionMessage message) {
        try {
            transport.sendMessage(message, message.getAllRecipients());
            return Result.ACCEPTED;
        } catch (SMTPSendFailedException failure) {
            return rejection(failure.getReturnCode(), message.incompleteResult());
        } catch (MessagingException failure) {
            if (failure.getNextException() instanceof SMTPAddressFailedException addressFailure) {
                return rejection(addressFailure.getReturnCode(), message.incompleteResult());
            }
            return message.incompleteResult();
        }
    }

    private static Result rejection(int code, Result fallback) {
        return switch (code / 100) {
            case 4 -> Result.TEMPORARY_REJECTION;
            case 5 -> Result.REJECTED;
            default -> fallback;
        };
    }

    private static void closeTransport(SMTPTransport transport) {
        try {
            transport.close();
        } catch (MessagingException | RuntimeException ignored) {
            // A QUIT failure cannot change the server's response to the message.
        }
    }

    private static final class SubmissionMessage extends MimeMessage {
        private final BooleanSupplier beginSubmission;
        private boolean writing;

        private SubmissionMessage(Session session, BooleanSupplier beginSubmission) {
            super(session);
            this.beginSubmission = beginSubmission;
        }

        @Override
        public void writeTo(OutputStream output, String[] ignoredHeaders) throws IOException, MessagingException {
            // Angus writes the message only after the server asks for the DATA contents.
            if (!beginSubmission.getAsBoolean()) {
                throw new MessagingException("SMTP submission lease lost");
            }
            writing = true;
            super.writeTo(output, ignoredHeaders);
        }

        private Result incompleteResult() {
            return writing ? Result.UNKNOWN : Result.NOT_SENT;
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
        properties.setProperty("mail.smtp.quitwait", "false");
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
