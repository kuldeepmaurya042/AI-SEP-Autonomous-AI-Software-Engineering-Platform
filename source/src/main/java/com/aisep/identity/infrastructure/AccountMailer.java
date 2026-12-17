package com.aisep.identity.infrastructure;

import com.aisep.platform.api.MailService;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.stereotype.Component;

/**
 * Account e-mails: password reset and set-password links, and security notices. E-mail is
 * available only when SMTP is configured in the runtime settings (FR-AUTH-012, FR-USR-004,
 * FR-AUTH-015, FR-CFG-002).
 */
@Component
public class AccountMailer {

    private static final Logger log = LoggerFactory.getLogger(AccountMailer.class);

    private final MailService mail;
    private final SecurityProperties properties;

    AccountMailer(MailService mail, SecurityProperties properties) {
        this.mail = mail;
        this.properties = properties;
    }

    public boolean available() {
        return mail.available();
    }

    public void send(String to, String displayName, String token, Instant expiresAt) {
        deliver(to, "AI-SEP password reset", "Hello " + displayName + ",\n\n"
                + "Use this link to choose a new password. It works once and expires at " + expiresAt + ":\n\n"
                + link(token) + "\n\n"
                + "If you did not ask for this, ignore this message; your password stays unchanged.\n");
    }

    /** Invitation for a new account: a one-time link to choose the first password (FR-USR-004). */
    public void sendInvitation(String to, String displayName, String username, String token, Instant expiresAt) {
        deliver(to, "Your AI-SEP account", "Hello " + displayName + ",\n\n"
                + "An administrator created an AI-SEP account for you with the username " + username + ".\n"
                + "Use this link to choose your password. It works once and expires at " + expiresAt + ":\n\n"
                + link(token) + "\n");
    }

    /** Tells the user an administrator removed their two-step verification (FR-AUTH-015). */
    public void sendMfaResetNotice(String to, String displayName) {
        deliver(to, "AI-SEP two-step verification was reset", "Hello " + displayName + ",\n\n"
                + "An administrator reset two-step verification on your AI-SEP account. "
                + "You may be asked to set it up again at your next sign-in.\n\n"
                + "If you did not ask for this, contact your administrator.\n");
    }

    private String link(String token) {
        return properties.publicBaseUrl() + "/password/reset?token=" + token;
    }

    private void deliver(String to, String subject, String text) {
        if (!mail.available()) {
            return;
        }
        SimpleMailMessage message = new SimpleMailMessage();
        message.setTo(to);
        message.setSubject(subject);
        message.setText(text);
        try {
            mail.send(message);
        } catch (MailException e) {
            log.error("Account e-mail '{}' could not be sent", subject, e);
        }
    }
}
