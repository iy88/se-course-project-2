package io.github.iy88.project2.account.testsupport;

import io.github.iy88.project2.smtp.SmtpDelivery;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Single SMTP exchange over an ephemeral IPv4 loopback socket. */
public final class LoopbackSmtpServer implements AutoCloseable {
    private static final String HOST = "127.0.0.1";
    private static final String FROM = "sender@example.test";
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private final ServerSocket listener;
    private final FutureTask<String> message;

    public enum FinalReply {
        DISCONNECT(null),
        TEMPORARY_REJECTION("451 message temporarily rejected"),
        PERMANENT_REJECTION("550 message rejected");

        private final String response;

        FinalReply(String response) {
            this.response = response;
        }
    }

    public LoopbackSmtpServer(String recipient, FinalReply reply) throws IOException {
        listener = new ServerSocket(0, 1, InetAddress.getByName(HOST));
        message = new FutureTask<>(() -> receive(recipient, reply));
        Thread.ofVirtual().name("test-loopback-smtp").start(message);
    }

    public SmtpDelivery delivery() {
        return new SmtpDelivery(HOST, listener.getLocalPort(), SmtpDelivery.Security.PLAINTEXT,
                null, null, FROM, new SmtpDelivery.Timeouts(TIMEOUT, TIMEOUT, TIMEOUT));
    }

    public String receivedMessage() throws Exception {
        return message.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
    }

    private String receive(String recipient, FinalReply reply) throws IOException {
        try (var socket = listener.accept()) {
            socket.setSoTimeout(Math.toIntExact(TIMEOUT.toMillis()));
            var commands = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
            var replies = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.US_ASCII));
            respond(replies, "220 fixture.example.test SMTP ready");
            expect(commands, "EHLO ");
            respond(replies, "250 fixture.example.test");
            expect(commands, "MAIL FROM:<" + FROM + ">");
            respond(replies, "250 sender accepted");
            expect(commands, "RCPT TO:<" + recipient + ">");
            respond(replies, "250 recipient accepted");
            expect(commands, "DATA");
            respond(replies, "354 send message data");
            String data = readData(commands);
            if (reply.response != null) {
                respond(replies, reply.response);
                expect(commands, "RSET");
                respond(replies, "250 reset");
                expect(commands, "QUIT");
            }
            return data;
        }
    }

    private static void expect(BufferedReader commands, String command) throws IOException {
        String received = commands.readLine();
        if (received == null || !received.startsWith(command)) {
            throw new IOException("Expected SMTP command: " + command);
        }
    }

    private static String readData(BufferedReader commands) throws IOException {
        var data = new StringBuilder();
        String line;
        while ((line = commands.readLine()) != null) {
            if (line.equals(".")) {
                return data.toString();
            }
            data.append(line).append('\n');
        }
        throw new IOException("SMTP data ended before its terminator");
    }

    private static void respond(BufferedWriter replies, String line) throws IOException {
        replies.write(line);
        replies.write("\r\n");
        replies.flush();
    }

    @Override
    public void close() throws IOException {
        message.cancel(true);
        listener.close();
    }
}
