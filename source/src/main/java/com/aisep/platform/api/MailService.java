package com.aisep.platform.api;

import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;

/**
 * Outgoing e-mail through the configured SMTP server: the administrator's runtime SMTP settings,
 * whose defaults come from {@code spring.mail.*} in {@code application.yml} (FR-CFG-002).
 */
public interface MailService {

    /** True when sending is enabled and an SMTP host is set. */
    boolean available();

    /** The sender address messages use. */
    String from();

    /** Sends one message; the sender address is filled in when missing. */
    void send(SimpleMailMessage message) throws MailException;
}
