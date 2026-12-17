package com.aisep.securitytesting.application;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.aisep.defects.domain.IssueStatus;
import com.aisep.securitytesting.api.SecurityAssessment;
import com.aisep.securitytesting.domain.ScanTool;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore;
import com.aisep.securitytesting.infrastructure.JdbcSecurityStore.ScanRow;

/** {@link SecurityAssessment} from the confirmed scope, the recorded scans and the confirmed findings. */
@Component
class SecurityAssessmentAdapter implements SecurityAssessment {

    private final ScopeService scopes;
    private final JdbcSecurityStore store;

    SecurityAssessmentAdapter(ScopeService scopes, JdbcSecurityStore store) {
        this.scopes = scopes;
        this.store = store;
    }

    @Override
    @Transactional(readOnly = true)
    public Status status(UUID projectId) {
        var scope = scopes.confirmed(projectId);
        List<String> blocking = store.findings(projectId, new JdbcSecurityStore.Filter(null, null, null, null, null)).stream()
                .filter(f -> !"AI_REVIEW".equals(f.confirmation()) && IssueStatus.OPEN.contains(IssueStatus.valueOf(f.status()))
                        && ("CRITICAL".equals(f.severity()) || "HIGH".equals(f.severity())))
                .map(JdbcSecurityStore.FindingRow::findingKey).toList();
        if (scope.isEmpty()) {
            return new Status(false, null, List.of(), blocking);
        }
        List<ScanRow> scans = store.scans(projectId);
        List<ToolStatus> tools = new ArrayList<>();
        for (ScanTool tool : scopes.tools(scope.get())) {
            ScanRow ingested = scans.stream().filter(s -> s.tool().equals(tool.name()) && "INGESTED".equals(s.status())
                    && s.scopeId() != null && s.scopeId().equals(scope.get().id())).findFirst().orElse(null);
            if (ingested == null) {
                boolean any = scans.stream().anyMatch(s -> s.tool().equals(tool.name()));
                tools.add(new ToolStatus(tool.name(), false, null, any ? "No scan of the confirmed scope was ingested."
                        : "No scan was run.", null, null));
            } else {
                tools.add(new ToolStatus(tool.name(), true, ingested.ingestedAt() == null ? null : ingested.ingestedAt().toString(),
                        null, ingested.id(), ingested.sandboxRunId()));
            }
        }
        return new Status(true, scope.get().versionNo(), tools, blocking);
    }
}
