package com.aisep.platform.infrastructure.logging;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import com.aisep.platform.api.SecretMasker;
import java.time.Instant;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.boot.logging.structured.StructuredLogFormatter;

/**
 * One JSON object per log line with MDC fields ({@code correlationId}, {@code userId}, {@code
 * projectId}, {@code jobId}). Message, MDC values and stack traces pass through {@link
 * SecretMasker} first (NFR-OBS-01, SEC-23).
 */
public class MaskingJsonLogFormatter implements StructuredLogFormatter<ILoggingEvent> {

    @Override
    public String format(ILoggingEvent event) {
        StringBuilder out = new StringBuilder(256);
        out.append('{');
        field(out, "@timestamp", Instant.ofEpochMilli(event.getTimeStamp()).toString(), true);
        field(out, "level", event.getLevel().toString(), false);
        field(out, "logger", event.getLoggerName(), false);
        field(out, "thread", event.getThreadName(), false);
        field(out, "message", SecretMasker.mask(event.getFormattedMessage()), false);
        Map<String, String> mdc = event.getMDCPropertyMap();
        if (mdc != null) {
            for (Map.Entry<String, String> entry : new TreeMap<>(mdc).entrySet()) {
                if (entry.getValue() != null) {
                    field(out, entry.getKey(), SecretMasker.mask(entry.getValue()), false);
                }
            }
        }
        IThrowableProxy throwable = event.getThrowableProxy();
        if (throwable != null) {
            field(out, "exception", SecretMasker.mask(ThrowableProxyUtil.asString(throwable)), false);
        }
        out.append("}\n");
        return out.toString();
    }

    private static void field(StringBuilder out, String name, String value, boolean first) {
        if (!first) {
            out.append(',');
        }
        appendString(out, name);
        out.append(':');
        appendString(out, value);
    }

    static void appendString(StringBuilder out, String value) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }
}
