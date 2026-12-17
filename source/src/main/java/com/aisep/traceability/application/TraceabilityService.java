package com.aisep.traceability.application;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.aisep.audit.api.AuditEvent;
import com.aisep.audit.api.AuditRecorder;
import com.aisep.shared.Errors;
import com.aisep.shared.Ids;
import com.aisep.traceability.api.TraceQuery;
import com.aisep.traceability.domain.TraceGraph;
import com.aisep.traceability.infrastructure.JdbcTraceStore;
import com.aisep.traceability.spi.TraceSource;

/**
 * Trace links as first-class records (DATA-11). Derived links are refreshed from every
 * {@link TraceSource} before each read; links no source reports any more are removed. Manual links
 * are added and removed by people and are never touched by a refresh.
 */
@Service
public class TraceabilityService implements TraceQuery {

    private static final Logger log = LoggerFactory.getLogger(TraceabilityService.class);
    private static final Pattern ID = Pattern.compile("[\\p{L}\\p{N}._:/#@ -]{1,200}");
    private static final Pattern LINK_TYPE = Pattern.compile("[A-Z][A-Z_]{1,39}");

    private final JdbcTraceStore store;
    private final ObjectProvider<TraceSource> sources;
    private final AuditRecorder audit;
    private final Clock clock;

    /** Sources are resolved per read: they belong to modules that also reach this one. */
    TraceabilityService(JdbcTraceStore store, ObjectProvider<TraceSource> sources, AuditRecorder audit, Clock clock) {
        this.store = store;
        this.sources = sources;
        this.audit = audit;
        this.clock = clock;
    }

    private record Collected(List<TraceSource.Link> links, List<TraceSource.Node> nodes) {}

    private Collected collect(UUID projectId) {
        List<TraceSource.Link> links = new ArrayList<>();
        List<TraceSource.Node> nodes = new ArrayList<>();
        for (TraceSource s : sources.orderedStream().toList()) {
            try {
                links.addAll(s.links(projectId));
                nodes.addAll(s.nodes(projectId));
            } catch (RuntimeException e) {
                // One module's failure must not hide the others' links; the gap is logged.
                log.warn("Trace source {} failed for project {}: {}", s.getClass().getSimpleName(), projectId, e.toString());
            }
        }
        return new Collected(links, nodes);
    }

    /** Brings the stored derived links in line with what the sources report now. */
    @Transactional
    public void refresh(UUID projectId) {
        sync(projectId);
    }

    private Collected sync(UUID projectId) {
        store.lockProject(projectId);
        Collected c = collect(projectId);
        Map<String, TraceSource.Link> wanted = new LinkedHashMap<>();
        for (TraceSource.Link l : c.links()) {
            if (valid(l.fromType(), l.fromId(), l.toType(), l.toId(), l.linkType())) {
                wanted.putIfAbsent(key(l.fromType(), l.fromId(), l.toType(), l.toId(), l.linkType()), l);
            }
        }
        Set<String> present = new HashSet<>();
        for (LinkView v : store.links(projectId)) {
            String k = key(v.fromType(), v.fromId(), v.toType(), v.toId(), v.linkType());
            present.add(k);
            if ("DERIVED".equals(v.origin()) && !wanted.containsKey(k)) {
                store.delete(v.id());
            }
        }
        for (Map.Entry<String, TraceSource.Link> e : wanted.entrySet()) {
            if (!present.contains(e.getKey())) {
                TraceSource.Link l = e.getValue();
                store.insert(Ids.newId(), projectId, l.fromType(), l.fromId(), l.toType(), l.toId(), l.linkType(), "DERIVED",
                        l.label().length() > 500 ? l.label().substring(0, 500) : l.label(), null, clock.instant());
            }
        }
        return c;
    }

    private static String key(String ft, String fi, String tt, String ti, String lt) {
        return ft + '\u001f' + fi + '\u001f' + tt + '\u001f' + ti + '\u001f' + lt;
    }

    private static boolean valid(String ft, String fi, String tt, String ti, String lt) {
        return TraceGraph.NODE_TYPES.contains(ft) && TraceGraph.NODE_TYPES.contains(tt) && ID.matcher(fi).matches()
                && ID.matcher(ti).matches() && LINK_TYPE.matcher(lt).matches();
    }

    @Override
    @Transactional
    public List<LinkView> links(UUID projectId) {
        sync(projectId);
        return store.links(projectId);
    }

    @Override
    @Transactional
    public Matrix matrix(UUID projectId) {
        Collected c = sync(projectId);
        List<TraceSource.Link> links = store.links(projectId).stream()
                .map(v -> new TraceSource.Link(v.fromType(), v.fromId(), v.toType(), v.toId(), v.linkType(), v.label())).toList();
        return new TraceGraph(links, c.nodes()).matrix();
    }

    @Transactional
    public LinkView addManual(UUID actorId, UUID projectId, String fromType, String fromId, String toType, String toId,
            String linkType, @Nullable String label) {
        String ft = fromType.strip().toUpperCase(java.util.Locale.ROOT);
        String tt = toType.strip().toUpperCase(java.util.Locale.ROOT);
        String lt = linkType.strip().toUpperCase(java.util.Locale.ROOT);
        String fi = fromId.strip();
        String ti = toId.strip();
        if (!valid(ft, fi, tt, ti, lt)) {
            throw new Errors.BadRequest("INVALID_LINK", "Link node types are " + new java.util.TreeSet<>(TraceGraph.NODE_TYPES)
                    + "; IDs have 1 to 200 characters; the link type is an upper-case word.");
        }
        if (ft.equals(tt) && fi.equals(ti)) {
            throw new Errors.BadRequest("INVALID_LINK", "A record cannot be linked to itself.");
        }
        UUID id = Ids.newId();
        String text = label == null ? "" : label.strip();
        if (text.length() > 500) {
            throw new Errors.BadRequest("INVALID_LINK", "The label has at most 500 characters.");
        }
        if (!store.insert(id, projectId, ft, fi, tt, ti, lt, "MANUAL", text, actorId, clock.instant())) {
            throw new Errors.Conflict("LINK_EXISTS", "That link already exists.");
        }
        audit.record(AuditEvent.byUser(actorId, "TRACE_LINK_ADDED", projectId, Map.of("linkId", id.toString(), "from",
                ft + ":" + fi, "to", tt + ":" + ti, "type", lt), AuditEvent.Outcome.SUCCESS));
        return store.link(id).orElseThrow();
    }

    @Transactional
    public void removeManual(UUID actorId, UUID linkId) {
        LinkView l = store.link(linkId).orElseThrow(() -> new Errors.NotFound("The link"));
        if (!"MANUAL".equals(l.origin())) {
            throw new Errors.RuleViolation("DERIVED_LINK", "A derived link follows its records; change the records instead.");
        }
        UUID projectId = store.projectOf(linkId).orElseThrow();
        store.delete(linkId);
        audit.record(AuditEvent.byUser(actorId, "TRACE_LINK_REMOVED", projectId, Map.of("linkId", linkId.toString(), "from",
                l.fromType() + ":" + l.fromId(), "to", l.toType() + ":" + l.toId(), "type", l.linkType()),
                AuditEvent.Outcome.SUCCESS));
    }
}
