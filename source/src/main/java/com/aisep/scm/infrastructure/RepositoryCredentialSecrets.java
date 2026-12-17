package com.aisep.scm.infrastructure;

import com.aisep.platform.api.CredentialCipher;
import com.aisep.platform.spi.EncryptedValues;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Repository connection credentials, for key rotation (SEC-22). Context {@code scm_repositories:<project id>}. */
@Component
class RepositoryCredentialSecrets implements EncryptedValues {

    private final JdbcClient jdbc;

    RepositoryCredentialSecrets(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private record Row(UUID projectId, String sealed) {}

    private List<Row> rows() {
        return jdbc.sql("SELECT project_id, credential_sealed FROM scm_repositories WHERE credential_sealed IS NOT NULL")
                .query((rs, i) -> new Row(rs.getObject("project_id", UUID.class), rs.getString("credential_sealed"))).list();
    }

    @Override
    public String name() {
        return "scm_repositories (repository credentials)";
    }

    @Override
    public Count count(CredentialCipher cipher) {
        List<Row> rows = rows();
        return new Count(rows.size(), (int) rows.stream().filter(r -> !cipher.isCurrentKey(r.sealed())).count());
    }

    @Override
    @Transactional
    public int reencrypt(CredentialCipher cipher) {
        int changed = 0;
        for (Row r : rows()) {
            if (!cipher.isCurrentKey(r.sealed())) {
                changed += jdbc.sql("UPDATE scm_repositories SET credential_sealed = :n WHERE project_id = :p AND credential_sealed = :o")
                        .param("n", cipher.reencrypt(r.sealed(), "scm_repositories:" + r.projectId())).param("p", r.projectId())
                        .param("o", r.sealed()).update();
            }
        }
        return changed;
    }
}
