package com.aisep.identity.infrastructure;

import com.aisep.platform.api.ArtifactStore;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.springframework.stereotype.Component;

/** The one-time setup token file {@code <storage>/bootstrap/token}, readable only by the service user. */
@Component
public class BootstrapTokenFile {

    static final String PATH = "bootstrap/token";

    private final ArtifactStore store;

    BootstrapTokenFile(ArtifactStore store) {
        this.store = store;
    }

    public void write(String token) {
        store.deleteMutable(PATH);
        byte[] content = (token + "\n").getBytes(StandardCharsets.UTF_8);
        store.store(PATH, new ByteArrayInputStream(content), content.length);
    }

    public void delete() {
        store.deleteMutable(PATH);
    }

    public boolean exists() {
        return store.exists(PATH);
    }
}
