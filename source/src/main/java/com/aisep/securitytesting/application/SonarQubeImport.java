package com.aisep.securitytesting.application;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.platform.api.ArtifactStore;
import com.aisep.platform.api.StoredArtifact;
import com.aisep.securitytesting.domain.ScanTool;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore.ScanRow;
import com.aisep.securitytesting.infrastructure.SonarQubeClient;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Imports the open security issues of a SonarQube project in the confirmed scope (FR-SCN-003). The
 * Web API answers are stored write-once as the scan's evidence; the HTTP calls run outside any
 * database transaction.
 */
@Service
public class SonarQubeImport {

    private final ScanService scans;
    private final SonarQubeClient sonar;
    private final FindingService findings;
    private final JdbcSecurityStore store;
    private final ArtifactStore artifacts;
    private final AuditRecorder audit;
    private final JsonMapper json;
    private final Clock clock;
    private final TransactionTemplate tx;

    SonarQubeImport(ScanService scans, SonarQubeClient sonar, FindingService findings, JdbcSecurityStore store,
            ArtifactStore artifacts, AuditRecorder audit, JsonMapper json, Clock clock, PlatformTransactionManager transactions) {
        this.scans = scans;
        this.sonar = sonar;
        this.findings = findings;
        this.store = store;
        this.artifacts = artifacts;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactions);
    }

    public ScanService.ScanStarted importIssues(UUID actorId, @Nullable String agentRole, UUID projectId,
            @Nullable String targetRef, @Nullable UUID sessionId) {
        if (agentRole != null && !"SECURITY_TESTER".equals(agentRole)) {
            throw new Errors.RuleViolation("ROLE_CANNOT_SCAN", "Only the Security Tester agent imports SonarQube results.");
        }
        ScanService.Checked c = scans.check(actorId, projectId, ScanTool.SONARQUBE.name(), targetRef);
        SonarQubeClient.Fetched fetched = sonar.fetch(c.target().ref());
        UUID id = Ids.newId();
        String path = "evidence/security/" + projectId + "/" + id + "/sonarqube-issues.json";
        StoredArtifact stored = artifacts.store(path, new ByteArrayInputStream(fetched.rawJson().getBytes(StandardCharsets.UTF_8)),
                200L * 1024 * 1024);
        return tx.execute(s -> {
            ScanRow scan = new ScanRow(id, projectId, c.scope().id(), ScanTool.SONARQUBE.name(),
                    json.writeValueAsString(Map.of("type", c.target().type(), "ref", c.target().ref())), c.target().label(), null,
                    null, agentRole == null ? "MANUAL" : "SECURITY_STAGE", "RUNNING", null, actorId, sessionId, clock.instant(),
                    null);
            store.insertScan(scan);
            FindingService.Recorded r = findings.recordFromScan(scan, fetched.findings(), "sonarqube-issues.json");
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("ran", true);
            summary.put("issuesRead", fetched.issuesRead());
            summary.put("pages", fetched.pages());
            summary.put("report", Map.of("name", "sonarqube-issues.json", "path", stored.relativePath(), "sha256", stored.sha256()));
            summary.put("findings", r.total());
            summary.put("created", r.created());
            summary.put("seenAgain", r.seenAgain());
            summary.put("reopened", r.reopened());
            summary.put("closed", r.closed());
            store.finishScan(id, "INGESTED", json.writeValueAsString(summary), clock.instant());
            audit.record(AuditEvent.byUser(actorId, "SECURITY_SONARQUBE_IMPORTED", projectId, Map.of("scan", id.toString(),
                    "project", c.target().ref(), "findings", r.total()), AuditEvent.Outcome.SUCCESS));
            return new ScanService.ScanStarted(id, null, null, "INGESTED", "SonarQube: " + fetched.issuesRead() + " open issues "
                    + "read, " + r.total() + " security findings (" + r.created().size() + " new).");
        });
    }

    /** Reads the stored Web API answers of a SonarQube import. */
    public java.io.InputStream openEvidence(String relativePath) {
        if (!relativePath.startsWith("evidence/security/")) {
            throw new Errors.NotFound("The evidence");
        }
        return artifacts.open(relativePath);
    }
}
