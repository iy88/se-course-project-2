package io.github.iy88.project2.smtp;

import java.util.Properties;

import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.MailSendException;
import org.springframework.mail.MailSender;
import org.springframework.mail.SimpleMailMessage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;

class SmtpDeliveryTest {
    @Test
    void configuresEachTlsModeWithoutOpeningAnSmtpConnection() {
        assertTransportSecurity(SmtpDelivery.Security.STARTTLS, 587, true);
        assertTransportSecurity(SmtpDelivery.Security.SMTPS, 465, false);
    }

    private static void assertTransportSecurity(SmtpDelivery.Security mode, int port, boolean startTls) {
        var properties = new Properties();
        try (var senders = mockConstruction(JavaMailSenderImpl.class,
                (sender, context) -> when(sender.getJavaMailProperties()).thenReturn(properties))) {
            new SmtpDelivery("mail.example.org", port, mode, "fixture", "fixture-key", "from@example.org");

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
    void buildsAMessageAndReportsTransportFailure() {
        var sender = mock(MailSender.class);
        var delivery = new SmtpDelivery(sender, "from@example.org");
        delivery.send("test@example.org", "Probe", "Synthetic content");
        var message = org.mockito.ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(sender).send(message.capture());
        assertEquals("from@example.org", message.getValue().getFrom());
        assertArrayEquals(new String[]{"test@example.org"}, message.getValue().getTo());
        assertEquals("Probe", message.getValue().getSubject());
        assertEquals("Synthetic content", message.getValue().getText());

        doThrow(new MailSendException("private transport detail")).when(sender).send(any(SimpleMailMessage.class));
        var error = assertThrows(IllegalStateException.class,
                () -> delivery.send("test@example.org", "Probe", "Synthetic content"));
        assertEquals("SMTP delivery failed", error.getMessage());
    }
}
