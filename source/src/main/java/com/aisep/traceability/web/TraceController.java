package com.aisep.traceability.web;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.aisep.access.spi.ProjectResolver;
import com.aisep.identity.api.CurrentUser;
import com.aisep.project.api.ProjectDirectory;
import com.aisep.shared.Errors;
import com.aisep.traceability.api.TraceQuery;
import com.aisep.traceability.application.RtmExporter;
import com.aisep.traceability.application.TraceabilityService;
import com.aisep.traceability.infrastructure.JdbcTraceStore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Traceability API (SDD 13.3 Traceability row; DATA-11, FR-TST-012). */
@RestController
class TraceController {

    record LinkRequest(@Size(max = 64) String fromType, @Size(max = 300) String fromId, @Size(max = 64) String toType, @Size(max = 300) String toId, @Size(max = 64) String linkType, @Nullable @Size(max = 300) String label) {}

    private final TraceabilityService trace;
    private final RtmExporter exporter;
    private final ProjectDirectory projects;

    TraceController(TraceabilityService trace, RtmExporter exporter, ProjectDirectory projects) {
        this.trace = trace;
        this.exporter = exporter;
        this.projects = projects;
    }

    private static UUID me() {
        return CurrentUser.require().userId();
    }

    @GetMapping("/api/v1/projects/{id}/trace-links")
    @RequiresAccess(value = Operation.TRACEABILITY_READ, projectIdParam = "id")
    List<TraceQuery.LinkView> links(@PathVariable UUID id) {
        return trace.links(id);
    }

    @PostMapping("/api/v1/projects/{id}/trace-links")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresAccess(value = Operation.TRACE_LINK_MANAGE, projectIdParam = "id")
    TraceQuery.LinkView add(@PathVariable UUID id, @Valid @RequestBody LinkRequest body) {
        return trace.addManual(me(), id, nz(body.fromType()), nz(body.fromId()), nz(body.toType()), nz(body.toId()),
                nz(body.linkType()), body.label());
    }

    private static String nz(@Nullable String s) {
        return s == null ? "" : s;
    }

    @DeleteMapping("/api/v1/trace-links/{linkId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @RequiresAccess(value = Operation.TRACE_LINK_MANAGE, resourceType = "trace-link", resourceIdParam = "linkId")
    void remove(@PathVariable UUID linkId) {
        trace.removeManual(me(), linkId);
    }

    @GetMapping("/api/v1/projects/{id}/rtm")
    @RequiresAccess(value = Operation.TRACEABILITY_READ, projectIdParam = "id")
    ResponseEntity<?> rtm(@PathVariable UUID id, @RequestParam(required = false) String format) {
        TraceQuery.Matrix m = trace.matrix(id);
        if (format == null || format.isBlank() || "json".equalsIgnoreCase(format)) {
            return ResponseEntity.ok(m);
        }
        String key = projects.find(id).map(p -> p.key()).orElse("project");
        byte[] body;
        String type;
        String ext;
        switch (format.toLowerCase(java.util.Locale.ROOT)) {
            case "csv" -> {
                body = exporter.csv(m);
                type = "text/csv; charset=UTF-8";
                ext = "csv";
            }
            case "xlsx" -> {
                body = exporter.xlsx(m);
                type = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
                ext = "xlsx";
            }
            default -> throw new Errors.BadRequest("INVALID_FORMAT", "The RTM exports as csv or xlsx.");
        }
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(type))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename("RTM-" + key + "." + ext)
                        .build().toString())
                .header("X-Content-Type-Options", "nosniff").body(body);
    }

    @Component
    static class TraceLinkResolver implements ProjectResolver {
        private final JdbcTraceStore store;

        TraceLinkResolver(JdbcTraceStore store) {
            this.store = store;
        }

        @Override
        public String resourceType() {
            return "trace-link";
        }

        @Override
        public Optional<UUID> projectOf(String resourceId) {
            try {
                return store.projectOf(UUID.fromString(resourceId));
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        }
    }
}
