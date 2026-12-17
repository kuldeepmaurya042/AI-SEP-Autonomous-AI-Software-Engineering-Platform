package com.aisep.agent.application;

import com.aisep.agent.spi.ToolProvider;
import com.aisep.agent.spi.ToolProvider.Tool;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** All tools contributed by modules, by key (SDD 6.4). Duplicate keys stop the application from starting. */
@Component
public class ToolRegistry {

    public record Entry(Tool tool, ToolProvider provider) {}

    private final Map<String, Entry> entries = new LinkedHashMap<>();

    ToolRegistry(List<ToolProvider> providers) {
        for (ToolProvider p : providers) {
            for (Tool t : p.tools()) {
                Entry previous = entries.putIfAbsent(t.key(), new Entry(t, p));
                if (previous != null) {
                    throw new IllegalStateException("Tool " + t.key() + " is registered twice");
                }
            }
        }
    }

    public Optional<Entry> find(String key) {
        return Optional.ofNullable(entries.get(key));
    }

    public Collection<Entry> all() {
        return entries.values();
    }
}
