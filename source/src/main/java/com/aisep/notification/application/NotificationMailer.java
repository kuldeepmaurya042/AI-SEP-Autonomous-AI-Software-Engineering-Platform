package com.aisep.notification.application;

import com.aisep.platform.api.MailService;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.stereotype.Component;

/**
 * E-mail copies of notifications (FR-DSH-004). Available only when SMTP is configured in the
 * runtime settings (FR-CFG-002). Messages carry the title, the text and a link into AI-SEP; never
 * content of documents, source or credentials.
 */
@Component
class NotificationMailer {

    private static final Logger log = LoggerFactory.getLogger(NotificationMailer.class);

    private final MailService mail;
    private final String baseUrl;

    NotificationMailer(MailService mail, @Value("${aisep.security.public-base-url:http://localhost:8080}") String baseUrl) {
        this.mail = mail;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    boolean available() {
        return mail.available();
    }

    /** Sends one message; true when the SMTP server accepted it. */
    boolean send(String to, @Nullable String displayName, String title, String body, String link) {
        if (!mail.available()) {
            return false;
        }
        SimpleMailMessage message = new SimpleMailMessage();
        message.setTo(to);
        message.setSubject("AI-SEP: " + oneLine(title));
        message.setText("Hello " + (displayName == null ? "" : displayName) + ",\n\n" + body + "\n\nOpen in AI-SEP: " + baseUrl + link
                + "\n\nYou receive this because e-mail notifications are on in your AI-SEP notification settings.\n");
        try {
            mail.send(message);
            return true;
        } catch (MailException e) {
            log.warn("Notification e-mail could not be sent: {}", e.getClass().getSimpleName());
            return false;
        }
    }

    private static String oneLine(String s) {
        return s.replaceAll("[\\r\\n]+", " ");
    }
}
