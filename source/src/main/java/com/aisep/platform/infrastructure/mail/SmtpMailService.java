package com.aisep.platform.infrastructure.mail;

import com.aisep.platform.api.MailService;
import com.aisep.platform.api.RuntimeSettings;
import com.aisep.platform.spi.ConnectionCheck;
import com.aisep.platform.spi.SettingField;
import com.aisep.platform.spi.SettingsSection;
import com.aisep.shared.Errors;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Component;

/**
 * SMTP for account and notification e-mails. It is configured at runtime in the {@code smtp}
 * settings section (FR-CFG-002), with {@code spring.mail.*} and {@code AISEP_SMTP_PASSWORD} as
 * defaults, and it offers a <em>Test connection</em> action (FR-CFG-003). The sender is rebuilt
 * when the settings change.
 */
@Component
class SmtpMailService implements MailService, SettingsSection, ConnectionCheck {

    static final String SECTION = "smtp";
    private static final List<String> SECURITY = List.of("STARTTLS", "SMTPS", "NONE");

    private final Environment env;
    private final ObjectProvider<RuntimeSettings> settings;
    private volatile Built built = new Built("", new JavaMailSenderImpl());

    private record Built(String signature, JavaMailSenderImpl sender) {}

    SmtpMailService(Environment env, ObjectProvider<RuntimeSettings> settings) {
        this.env = env;
        this.settings = settings;
    }

    private RuntimeSettings.Values values() {
        return settings.getObject().values(SECTION);
    }

    // SettingsSection ------------------------------------------------------------------------------

    @Override
    public String key() {
        return SECTION;
    }

    @Override
    public String title() {
        return "E-mail (SMTP)";
    }

    @Override
    public String description() {
        return "Server for password-reset, invitation and notification e-mails. Defaults come from spring.mail in application.yml.";
    }

    @Override
    public int order() {
        return 40;
    }

    @Override
    public List<SettingField> fields() {
        String host = env.getProperty("spring.mail.host", "");
        boolean starttls = env.getProperty("spring.mail.properties.mail.smtp.starttls.enable", Boolean.class, false);
        boolean ssl = env.getProperty("spring.mail.properties.mail.smtp.ssl.enable", Boolean.class, false);
        return List.of(
                SettingField.bool("enabled", "Send e-mail", !host.isBlank(),
                        "When off, no e-mail is sent; password-reset links are then given by administrators."),
                SettingField.text("host", "SMTP host", host, 253, "Host name or IP address of the SMTP server."),
                SettingField.integer("port", "Port", env.getProperty("spring.mail.port", Integer.class, 587), 1, 65535, "",
                        "Usually 587 with STARTTLS or 465 with SMTPS."),
                SettingField.choice("security", "Connection security", ssl ? "SMTPS" : starttls ? "STARTTLS" : "NONE", SECURITY,
                        "STARTTLS upgrades the connection; SMTPS uses TLS from the start; NONE only on a trusted network (SEC-60)."),
                SettingField.text("username", "Username", env.getProperty("spring.mail.username", ""), 254,
                        "Leave empty when the server needs no sign-in."),
                SettingField.secret("password", "Password",
                        "Stored encrypted. While none is stored here, AISEP_SMTP_PASSWORD from the service environment is used."),
                SettingField.email("from", "Sender address", env.getProperty("aisep.security.mail-from", "ai-sep@localhost"),
                        "The From address of every message."),
                SettingField.integer("timeoutSeconds", "Timeout", 30, 1, 300, "seconds", "Connect, read and write timeout."));
    }

    @Override
    public void validate(RuntimeSettings.Values proposed) {
        if (proposed.bool("enabled") && proposed.text("host").isBlank()) {
            throw new Errors.BadRequest("INVALID_SETTING", "An SMTP host is needed to send e-mail.");
        }
        if (proposed.bool("enabled") && proposed.text("from").isBlank()) {
            throw new Errors.BadRequest("INVALID_SETTING", "A sender address is needed to send e-mail.");
        }
    }

    // MailService ----------------------------------------------------------------------------------

    @Override
    public boolean available() {
        RuntimeSettings.Values v = values();
        return v.bool("enabled") && !v.text("host").isBlank();
    }

    @Override
    public String from() {
        return values().text("from");
    }

    @Override
    public void send(SimpleMailMessage message) throws MailException {
        if (message.getFrom() == null) {
            message.setFrom(from());
        }
        sender().send(message);
    }

    JavaMailSenderImpl sender() {
        RuntimeSettings.Values v = values();
        String password = v.secret("password").orElseGet(() -> env.getProperty("spring.mail.password", ""));
        String signature = String.join("\u0000", v.text("host"), Integer.toString(v.integer("port")), v.text("security"),
                v.text("username"), fingerprint(password), Integer.toString(v.integer("timeoutSeconds")));
        Built current = built;
        if (current.signature().equals(signature)) {
            return current.sender();
        }
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        String security = v.text("security");
        boolean smtps = "SMTPS".equals(security);
        boolean auth = !v.text("username").isBlank();
        sender.setHost(v.text("host"));
        sender.setPort(v.integer("port"));
        sender.setDefaultEncoding("UTF-8");
        sender.setProtocol(smtps ? "smtps" : "smtp");
        if (auth) {
            sender.setUsername(v.text("username"));
            sender.setPassword(password);
        }
        Properties p = sender.getJavaMailProperties();
        String prefix = smtps ? "mail.smtps." : "mail.smtp.";
        String timeout = Long.toString(Duration.ofSeconds(v.integer("timeoutSeconds")).toMillis());
        p.put(prefix + "connectiontimeout", timeout);
        p.put(prefix + "timeout", timeout);
        p.put(prefix + "writetimeout", timeout);
        p.put(prefix + "auth", Boolean.toString(auth));
        if ("STARTTLS".equals(security)) {
            p.put("mail.smtp.starttls.enable", "true");
            p.put("mail.smtp.starttls.required", "true");
        }
        if (!"NONE".equals(security)) {
            p.put(prefix + "ssl.checkserveridentity", "true");
        }
        built = new Built(signature, sender);
        return sender;
    }

    private static String fingerprint(String secret) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(secret.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ConnectionCheck ------------------------------------------------------------------------------

    @Override
    public String name() {
        return SECTION;
    }

    @Override
    public boolean configured() {
        return available();
    }

    @Override
    public Result check() {
        long start = System.nanoTime();
        RuntimeSettings.Values v = values();
        try {
            sender().testConnection();
            return Result.ok("Connected to " + v.text("host") + ":" + v.integer("port") + " (" + v.text("security") + ")"
                    + (v.text("username").isBlank() ? "" : " and signed in"), Duration.ofNanos(System.nanoTime() - start));
        } catch (Exception e) {
            return Result.failed(reason(e), Duration.ofNanos(System.nanoTime() - start));
        }
    }

    static String reason(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String message = root.getMessage() == null ? "" : ": " + root.getMessage().replaceAll("[\\r\\n]+", " ");
        return root.getClass().getSimpleName() + (message.length() > 300 ? message.substring(0, 300) : message);
    }
}
