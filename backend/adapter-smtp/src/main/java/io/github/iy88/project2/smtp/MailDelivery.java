package io.github.iy88.project2.smtp;

public interface MailDelivery {
    void send(String recipient, String subject, String body);
}
