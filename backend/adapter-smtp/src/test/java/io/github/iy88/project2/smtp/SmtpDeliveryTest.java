package io.github.iy88.project2.smtp;

import org.junit.jupiter.api.Test;
import org.springframework.mail.MailSendException;
import org.springframework.mail.MailSender;
import org.springframework.mail.SimpleMailMessage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class SmtpDeliveryTest {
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
