package io.github.iy88.project2.smtp;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.util.Properties;
import java.time.Duration;

import org.eclipse.angus.mail.smtp.SMTPTransport;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;

class SmtpDeliveryTest {
    private static final SmtpDelivery.Timeouts TIMEOUTS = new SmtpDelivery.Timeouts(
            Duration.ofSeconds(10), Duration.ofSeconds(10), Duration.ofSeconds(10));

    @Test
    void configuresEachTlsModeWithoutOpeningAnSmtpConnection() {
        assertTransportSecurity(SmtpDelivery.Security.STARTTLS, 587, true);
        assertTransportSecurity(SmtpDelivery.Security.SMTPS, 465, false);
    }

    @Test
    void allowsPlaintextOnlyForLoopbackTestHosts() {
        var properties = new Properties();
        try (var senders = mockConstruction(JavaMailSenderImpl.class,
                (sender, context) -> when(sender.getJavaMailProperties()).thenReturn(properties))) {
            new SmtpDelivery("127.0.0.1", 1025, SmtpDelivery.Security.PLAINTEXT,
                    "unused", "unused", "from@example.org", TIMEOUTS);

            var sender = senders.constructed().getFirst();
            verify(sender).setHost("127.0.0.1");
            verify(sender).setPort(1025);
        }
        assertEquals("false", properties.getProperty("mail.smtp.auth"));
        assertEquals("false", properties.getProperty("mail.smtp.ssl.enable"));
        assertEquals("false", properties.getProperty("mail.smtp.starttls.enable"));
        assertEquals("false", properties.getProperty("mail.smtp.starttls.required"));
        assertThrows(IllegalArgumentException.class, () -> new SmtpDelivery("mail.example.org", 25,
                SmtpDelivery.Security.PLAINTEXT, "unused", "unused", "from@example.org", TIMEOUTS));
    }

    @Test
    void appliesConfiguredTransportTimeouts() {
        var properties = new Properties();
        try (var ignored = mockConstruction(JavaMailSenderImpl.class,
                (sender, context) -> when(sender.getJavaMailProperties()).thenReturn(properties))) {
            new SmtpDelivery("mail.example.org", 465, SmtpDelivery.Security.SMTPS,
                    "fixture", "fixture-key", "from@example.org",
                    new SmtpDelivery.Timeouts(Duration.ofSeconds(3), Duration.ofSeconds(4), Duration.ofSeconds(5)));
        }
        assertEquals("3000", properties.getProperty("mail.smtp.connectiontimeout"));
        assertEquals("4000", properties.getProperty("mail.smtp.timeout"));
        assertEquals("5000", properties.getProperty("mail.smtp.writetimeout"));
        assertThrows(IllegalArgumentException.class,
                () -> new SmtpDelivery.Timeouts(Duration.ZERO, Duration.ofSeconds(1), Duration.ofSeconds(1)));
    }

    private static void assertTransportSecurity(SmtpDelivery.Security mode, int port, boolean startTls) {
        var properties = new Properties();
        try (var senders = mockConstruction(JavaMailSenderImpl.class,
                (sender, context) -> when(sender.getJavaMailProperties()).thenReturn(properties))) {
            new SmtpDelivery("mail.example.org", port, mode, "fixture", "fixture-key", "from@example.org", TIMEOUTS);

            var sender = senders.constructed().getFirst();
            verify(sender).setHost("mail.example.org");
            verify(sender).setPort(port);
            verify(sender).setUsername("fixture");
            verify(sender).setPassword("fixture-key");
            verify(sender).setDefaultEncoding("UTF-8");
        }
        assertEquals("true", properties.getProperty("mail.smtp.auth"));
        assertEquals("true", properties.getProperty("mail.smtp.ssl.checkserveridentity"));
        assertEquals(Boolean.toString(!startTls), properties.getProperty("mail.smtp.ssl.enable"));
        assertEquals(Boolean.toString(startTls), properties.getProperty("mail.smtp.starttls.enable"));
        assertEquals(Boolean.toString(startTls), properties.getProperty("mail.smtp.starttls.required"));
        assertEquals("10000", properties.getProperty("mail.smtp.connectiontimeout"));
    }

    @Test
    void buildsAnUtf8HtmlMessageAndUsesTheSmtpAcceptanceResult() throws Exception {
        var sender = mock(JavaMailSenderImpl.class);
        var session = mock(Session.class);
        var transport = mock(SMTPTransport.class);
        when(sender.getSession()).thenReturn(session);
        when(session.getProperties()).thenReturn(new Properties());
        when(session.getTransport("smtp")).thenReturn(transport);
        var delivery = new SmtpDelivery(sender, "from@example.org");
        assertEquals(MailDelivery.Result.ACCEPTED,
                delivery.sendHtml("test@example.org", "注册验证码", "<p>验证码</p>", () -> true));
        var captured = ArgumentCaptor.forClass(MimeMessage.class);
        verify(transport).sendMessage(captured.capture(), any());
        var mime = captured.getValue();
        assertEquals("from@example.org", mime.getFrom()[0].toString());
        assertEquals("test@example.org", mime.getAllRecipients()[0].toString());
        assertEquals("注册验证码", mime.getSubject());
        assertTrue(mime.isMimeType("text/html"));
        assertEquals("<p>验证码</p>", mime.getContent());

    }
}
