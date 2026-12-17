package com.aisep.dashboard.web;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditQuery;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.identity.api.CurrentUser;
import com.aisep.shared.Errors;
import com.aisep.shared.PageResult;
import java.io.BufferedWriter;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import tools.jackson.databind.json.JsonMapper;

/**
 * Administrators' audit log: search, CSV export and hash-chain verification (FR-AUD-003, FR-AUD-004;
 * D-197). Lives in the dashboard module, the read-only administration surface that already depends on
 * both the audit and access modules (access itself records audit events, so audit cannot depend on it).
 */
@RestController
class AuditAdminController {

    static final int EXPORT_MAX_ROWS = 100_000;
    private final AuditQuery audit;
    private final AuditRecorder recorder;
    private final JsonMapper json = JsonMapper.builder().build();

    AuditAdminController(AuditQuery audit, AuditRecorder recorder) {
        this.audit = audit;
        this.recorder = recorder;
    }

    private static @Nullable Instant instant(@Nullable String s, String name) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(s);
        } catch (DateTimeParseException e) {
            throw new Errors.BadRequest("INVALID_" + name.toUpperCase(java.util.Locale.ROOT), name + " must be an ISO-8601 instant.");
        }
    }

    private static AuditQuery.Filter filter(@Nullable UUID actorId, @Nullable UUID projectId, @Nullable String eventType,
            @Nullable String from, @Nullable String to) {
        if (eventType != null && !eventType.isBlank() && !eventType.matches("[A-Z0-9_]{1,80}")) {
            throw new Errors.BadRequest("INVALID_EVENT_TYPE", "eventType must be an upper-case event name.");
        }
        return new AuditQuery.Filter(actorId, projectId, eventType == null || eventType.isBlank() ? null : eventType,
                instant(from, "from"), instant(to, "to"));
    }

    @GetMapping("/api/v1/admin/audit")
    @RequiresAccess(Operation.AUDIT_READ)
    PageResult<AuditQuery.AuditRecord> search(@RequestParam(required = false) @Nullable UUID actorId,
            @RequestParam(required = false) @Nullable UUID projectId, @RequestParam(required = false) @Nullable String eventType,
            @RequestParam(required = false) @Nullable String from, @RequestParam(required = false) @Nullable String to,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return audit.search(filter(actorId, projectId, eventType, from, to), page, size);
    }

    /** A spreadsheet cell that cannot be read as a formula (CSV injection). */
    static String cell(@Nullable Object value) {
        String s = value == null ? "" : value.toString();
        if (!s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0) {
            s = "'" + s;
        }
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    @GetMapping(value = "/api/v1/admin/audit/export", produces = "text/csv")
    @RequiresAccess(Operation.AUDIT_READ)
    ResponseEntity<StreamingResponseBody> export(@RequestParam(required = false) @Nullable UUID actorId,
            @RequestParam(required = false) @Nullable UUID projectId, @RequestParam(required = false) @Nullable String eventType,
            @RequestParam(required = false) @Nullable String from, @RequestParam(required = false) @Nullable String to) {
        AuditQuery.Filter f = filter(actorId, projectId, eventType, from, to);
        UUID admin = CurrentUser.require().userId();
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("actorId", actorId == null ? "" : actorId.toString());
        target.put("projectId", projectId == null ? "" : projectId.toString());
        target.put("eventType", f.eventType() == null ? "" : f.eventType());
        target.put("from", f.from() == null ? "" : f.from().toString());
        target.put("to", f.to() == null ? "" : f.to().toString());
        recorder.record(AuditEvent.byUser(admin, "AUDIT_EXPORTED", projectId, target, AuditEvent.Outcome.SUCCESS));
        StreamingResponseBody body = out -> {
            BufferedWriter w = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
            w.write("seq,occurred_at,actor_id,actor_type,event_type,project_id,outcome,correlation_id,target\r\n");
            int written = 0;
            for (int page = 0; written < EXPORT_MAX_ROWS; page++) {
                PageResult<AuditQuery.AuditRecord> p = audit.search(f, page, PageResult.MAX_SIZE);
                for (AuditQuery.AuditRecord r : p.items()) {
                    w.write(String.join(",", cell(r.seq()), cell(r.occurredAt()), cell(r.actorId()), cell(r.actorType()),
                            cell(r.eventType()), cell(r.projectId()), cell(r.outcome()), cell(r.correlationId()),
                            cell(json.writeValueAsString(r.target()))));
                    w.write("\r\n");
                    written++;
                }
                if (p.items().size() < PageResult.MAX_SIZE) {
                    break;
                }
            }
            w.flush();
        };
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"ai-sep-audit.csv\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(body);
    }

    /** Retention period, records past it and the operator's archives (DATA-09). */
    @GetMapping("/api/v1/admin/audit/retention")
    @RequiresAccess(Operation.AUDIT_READ)
    AuditQuery.Retention retention() {
        return audit.retention();
    }

    @PostMapping("/api/v1/admin/audit/verify")
    @RequiresAccess(Operation.AUDIT_READ)
    AuditQuery.VerificationResult verify() {
        AuditQuery.VerificationResult result = audit.verifyChain();
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("intact", result.intact());
        target.put("recordsChecked", result.recordsChecked());
        target.put("firstBrokenSeq", result.firstBrokenSeq() == null ? "" : result.firstBrokenSeq());
        recorder.recordIndependently(AuditEvent.byUser(CurrentUser.require().userId(), "AUDIT_CHAIN_VERIFIED", null, target,
                result.intact() ? AuditEvent.Outcome.SUCCESS : AuditEvent.Outcome.FAILURE));
        return result;
    }
}
