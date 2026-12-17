package com.aisep.configuration.application;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.platform.api.CredentialCipher;
import com.aisep.platform.spi.EncryptedValues;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Master-key rotation (SEC-22). After the operator appends a new key to {@code AISEP_MASTER_KEYS}
 * and restarts, every new value is encrypted with it and old values stay readable. This service shows
 * how many stored values are still on an older key and re-encrypts them while AI-SEP is in use; once
 * none remain, the old key can be removed at the next restart (Administrator Manual).
 */
@Service
public class KeyRotationService {

    public record Store(String name, int total, int onOlderKey) {}

    public record Status(int currentKeyVersion, List<Store> stores, int onOlderKey) {}

    private final List<EncryptedValues> owners;
    private final CredentialCipher cipher;
    private final AuditRecorder audit;

    KeyRotationService(List<EncryptedValues> owners, CredentialCipher cipher, AuditRecorder audit) {
        this.owners = owners;
        this.cipher = cipher;
        this.audit = audit;
    }

    public Status status() {
        List<Store> stores = new ArrayList<>();
        int old = 0;
        for (EncryptedValues owner : owners) {
            EncryptedValues.Count c = owner.count(cipher);
            stores.add(new Store(owner.name(), c.total(), c.onOlderKey()));
            old += c.onOlderKey();
        }
        return new Status(cipher.currentKeyVersion(), stores, old);
    }

    public Status reencryptAll(UUID actorId) {
        Map<String, Object> rewritten = new LinkedHashMap<>();
        int sum = 0;
        for (EncryptedValues owner : owners) {
            int n = owner.reencrypt(cipher);
            rewritten.put(owner.name(), n);
            sum += n;
        }
        Status after = status();
        audit.record(AuditEvent.byUser(actorId, "CREDENTIALS_REENCRYPTED", null, Map.of("keyVersion", after.currentKeyVersion(),
                "rewritten", sum, "byStore", rewritten, "remainingOnOlderKey", after.onOlderKey()),
                after.onOlderKey() == 0 ? AuditEvent.Outcome.SUCCESS : AuditEvent.Outcome.FAILURE));
        return after;
    }
}
