package io.github.iy88.project2.smtp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.smtp.MailDelivery.Result;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.SocketFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.mail.javamail.JavaMailSenderImpl;

class SmtpDeliveryProtocolTest {
    private static final String GREETING = "220 fixture.example.test SMTP ready\r\n250 fixture.example.test\r\n";
    private static final String MAIL_FROM = "250 sender accepted\r\n";
    private static final String DATA_START = "250 recipient accepted\r\n354 enter message\r\n";
    private static final String RESET = "250 reset\r\n";

    @ParameterizedTest
    @EnumSource(FailurePoint.class)
    void classifiesActualSmtpProtocolRepliesWithoutSendingExternalMail(FailurePoint failure) throws Exception {
        var commands = new ByteArrayOutputStream();
        var socket = mock(Socket.class);
        var localhost = InetAddress.getLoopbackAddress();
        when(socket.getLocalAddress()).thenReturn(localhost);
        when(socket.getInetAddress()).thenReturn(localhost);
        when(socket.getInputStream()).thenReturn(new ByteArrayInputStream(failure.replies.getBytes(
                StandardCharsets.US_ASCII)));
        when(socket.getOutputStream()).thenReturn(commands);
        var factory = mock(SocketFactory.class);
        when(factory.createSocket()).thenReturn(socket);

        var sender = new JavaMailSenderImpl();
        sender.setHost(localhost.getHostAddress());
        var properties = sender.getJavaMailProperties();
        properties.put("mail.smtp.socketFactory", factory);
        properties.setProperty("mail.smtp.socketFactory.fallback", "false");
        properties.setProperty("mail.smtp.quitwait", "false");
        var smtp = new SmtpDelivery(sender, "sender@example.test");

        var submissionChecks = new AtomicInteger();
        assertEquals(failure.expected, smtp.sendHtml("recipient@example.test", "Synthetic subject",
                "<p>Synthetic body</p>", () -> {
                    submissionChecks.incrementAndGet();
                    return failure != FailurePoint.FENCE_CLOSED;
                }));
        String dialogue = commands.toString(StandardCharsets.US_ASCII);
        assertEquals(failure.bodyReceived, dialogue.contains("\r\n.\r\n"));
        assertEquals(failure.bodyReceived || failure == FailurePoint.FENCE_CLOSED ? 1 : 0, submissionChecks.get());
    }

    private enum FailurePoint {
        BEFORE_GREETING(Result.NOT_SENT, "", false),
        ENVELOPE_REPLY_DROPPED(Result.NOT_SENT, GREETING + MAIL_FROM, false),
        FENCE_CLOSED(Result.NOT_SENT, GREETING + MAIL_FROM + DATA_START, false),
        RECIPIENT_REJECTED(Result.REJECTED, GREETING + MAIL_FROM + "550 recipient unavailable\r\n" + RESET, false),
        DATA_REJECTED(Result.TEMPORARY_REJECTION,
                GREETING + MAIL_FROM + "250 recipient accepted\r\n451 try again later\r\n" + RESET, false),
        TEMPORARY_REJECTION(Result.TEMPORARY_REJECTION,
                GREETING + MAIL_FROM + DATA_START + "451 delivery not accepted\r\n" + RESET, true),
        FINAL_REPLY_DROPPED(Result.UNKNOWN, GREETING + MAIL_FROM + DATA_START, true),
        ACCEPTED_THEN_DISCONNECTED(Result.ACCEPTED,
                GREETING + MAIL_FROM + DATA_START + "250 accepted\r\n", true);

        private final Result expected;
        private final String replies;
        private final boolean bodyReceived;

        FailurePoint(Result expected, String replies, boolean bodyReceived) {
            this.expected = expected;
            this.replies = replies;
            this.bodyReceived = bodyReceived;
        }
    }
}
