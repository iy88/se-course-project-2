package io.github.iy88.project2.smtp;

public interface MailDelivery {
    void sendHtml(String recipient, String subject, String html);
}
