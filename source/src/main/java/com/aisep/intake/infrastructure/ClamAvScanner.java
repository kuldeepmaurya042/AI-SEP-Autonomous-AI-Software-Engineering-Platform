package com.aisep.intake.infrastructure;

import com.aisep.platform.api.RuntimeSettings;
import com.aisep.platform.spi.ConnectionCheck;
import com.aisep.platform.spi.SettingField;
import com.aisep.platform.spi.SettingsSection;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Malware scanning with a ClamAV daemon over its TCP protocol (FR-DOC-005): {@code zINSTREAM} for
 * files and {@code zPING} for the <em>Test connection</em> action (FR-CFG-003). Host, port and
 * timeout are runtime settings (FR-CFG-002) with {@code aisep.intake.clamav-*} as defaults.
 */
@Component
public class ClamAvScanner implements SettingsSection, ConnectionCheck {

    public record Verdict(boolean clean, String detail) {}

    static final String SECTION = "malware-scanner";

    private final IntakeProperties properties;
    private final ObjectProvider<RuntimeSettings> settings;

    ClamAvScanner(IntakeProperties properties, ObjectProvider<RuntimeSettings> settings) {
        this.properties = properties;
        this.settings = settings;
    }

    private RuntimeSettings.Values values() {
        return settings.getObject().values(SECTION);
    }

    @Override
    public boolean configured() {
        return !values().text("host").isBlank();
    }

    public Verdict scan(Path file) throws IOException {
        RuntimeSettings.Values v = values();
        int timeout = (int) Duration.ofSeconds(v.integer("timeoutSeconds")).toMillis();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(v.text("host"), v.integer("port")), timeout);
            socket.setSoTimeout(timeout);
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            out.write("zINSTREAM\0".getBytes(StandardCharsets.US_ASCII));
            byte[] buffer = new byte[64 * 1024];
            try (InputStream in = Files.newInputStream(file)) {
                int n;
                while ((n = in.read(buffer)) > 0) {
                    out.writeInt(n);
                    out.write(buffer, 0, n);
                }
            }
            out.writeInt(0);
            out.flush();
            String reply = new String(socket.getInputStream().readNBytes(4096), StandardCharsets.US_ASCII).replace("\0", "").trim();
            if (reply.endsWith("OK")) {
                return new Verdict(true, reply);
            }
            if (reply.endsWith("FOUND")) {
                return new Verdict(false, reply.replaceFirst("^stream: ", ""));
            }
            throw new IOException("Unexpected scanner reply: " + reply);
        }
    }

    // ConnectionCheck ------------------------------------------------------------------------------

    @Override
    public String name() {
        return "clamav";
    }

    @Override
    public String title() {
        return "Malware scanner (ClamAV)";
    }

    @Override
    public Result check() {
        long start = System.nanoTime();
        RuntimeSettings.Values v = values();
        int timeout = (int) Duration.ofSeconds(v.integer("timeoutSeconds")).toMillis();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(v.text("host"), v.integer("port")), timeout);
            socket.setSoTimeout(timeout);
            socket.getOutputStream().write("zPING\0".getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            String reply = new String(socket.getInputStream().readNBytes(64), StandardCharsets.US_ASCII).replace("\0", "").trim();
            Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
            return "PONG".equals(reply)
                    ? Result.ok("clamd at " + v.text("host") + ":" + v.integer("port") + " answered PONG", elapsed)
                    : Result.failed("Unexpected reply to PING: " + reply.replaceAll("[^\\x20-\\x7e]", "?"), elapsed);
        } catch (IOException e) {
            return Result.failed(e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage()),
                    Duration.ofNanos(System.nanoTime() - start));
        }
    }

    // SettingsSection ------------------------------------------------------------------------------

    @Override
    public String key() {
        return SECTION;
    }

    @Override
    public String description() {
        return "ClamAV daemon (clamd) that scans every upload. Leave the host empty when no scanner is used; uploads then need the "
                + "administrator's acceptance of unscanned files. Defaults come from aisep.intake.";
    }

    @Override
    public int order() {
        return 50;
    }

    @Override
    public List<SettingField> fields() {
        String host = properties.clamavHost();
        return List.of(
                SettingField.text("host", "clamd host", host == null ? "" : host, 253, "Host name or IP address; empty: no scanner."),
                SettingField.integer("port", "clamd port", properties.clamavPort(), 1, 65535, "", "TCP port of clamd (usually 3310)."),
                SettingField.integer("timeoutSeconds", "Timeout", properties.clamavTimeout().toSeconds(), 1, 600, "seconds",
                        "Connect and reply timeout for each scan."));
    }
}
