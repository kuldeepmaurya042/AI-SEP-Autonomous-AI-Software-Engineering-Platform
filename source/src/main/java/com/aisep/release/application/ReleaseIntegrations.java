package com.aisep.release.application;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import com.aisep.approval.spi.ArtifactHashSource;
import com.aisep.defects.spi.LinkTargets;
import com.aisep.execution.api.SandboxRuns;
import com.aisep.execution.spi.RunInputs;
import com.aisep.execution.spi.RunObserver;
import com.aisep.release.infrastructure.JdbcReleaseStore;
import com.aisep.release.infrastructure.JdbcReleaseStore.ReleaseRow;
import com.aisep.testing.api.TestEnvironments;
import com.aisep.traceability.spi.TraceSource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** How the release module plugs into approvals, defects, execution and traceability. */
final class ReleaseIntegrations {

    private ReleaseIntegrations() {}

    /**
     * The hash the final release approval is bound to (FR-APR-007): the manifest hash of the open
     * candidate or of a released release. A superseded or failed release answers a different hash, so
     * a pending decision on it is refused as changed.
     */
    @Component
    static class ReleaseHashSource implements ArtifactHashSource {
        private final JdbcReleaseStore store;

        ReleaseHashSource(JdbcReleaseStore store) {
            this.store = store;
        }

        @Override
        public String artifactType() {
            return ReleaseService.ARTIFACT_TYPE;
        }

        @Override
        public Optional<String> currentHash(UUID projectId, String artifactId) {
            try {
                return store.release(UUID.fromString(artifactId)).filter(r -> r.projectId().equals(projectId))
                        .filter(r -> r.manifestSha256() != null).map(r -> "CANDIDATE".equals(r.status()) || "RELEASED".equals(r.status())
                                ? r.manifestSha256() : rehash(r));
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        }

        private static String rehash(ReleaseRow r) {
            try {
                return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                        .digest((r.manifestSha256() + ":" + r.status()).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** Defects can be linked to a release by its key, for example {@code SHOP-R1} (FR-DEF-003). */
    @Component
    static class ReleaseLinkTargets implements LinkTargets {
        private final JdbcReleaseStore store;

        ReleaseLinkTargets(JdbcReleaseStore store) {
            this.store = store;
        }

        @Override
        public String linkType() {
            return "RELEASE";
        }

        @Override
        public Optional<String> resolve(UUID projectId, String target) {
            return store.releaseByKey(projectId, target).map(r -> r.releaseKey() + " " + r.versionLabel() + " (" + r.status() + ")");
        }
    }

    /** The test environment beside a deployment verification run (REL-13). */
    @Component
    static class DeploymentInputs implements RunInputs {
        private final JdbcReleaseStore store;
        private final TestEnvironments environments;

        DeploymentInputs(JdbcReleaseStore store, TestEnvironments environments) {
            this.store = store;
            this.environments = environments;
        }

        @Override
        public Optional<Inputs> inputsFor(UUID runId) {
            return store.verificationByRun(runId).filter(v -> v.environment() != null)
                    .map(v -> new Inputs(Map.of(), environments.resolve(v.projectId(), v.environment()).services()));
        }
    }

    /** Re-evaluates release readiness after builds, test, scan and deployment runs. */
    @Component
    static class ReleaseRunObserver implements RunObserver {
        private static final Logger log = LoggerFactory.getLogger(ReleaseRunObserver.class);
        private final SandboxRuns runs;
        private final ObjectProvider<ReleaseService> releases;

        ReleaseRunObserver(SandboxRuns runs, ObjectProvider<ReleaseService> releases) {
            this.runs = runs;
            this.releases = releases;
        }

        @Override
        public @Nullable String runFinished(UUID runId) {
            runs.run(runId).filter(r -> !"RENDER".equals(r.kind())).ifPresent(r -> {
                try {
                    releases.getObject().evaluate(r.projectId());
                } catch (RuntimeException e) {
                    log.warn("Release evaluation after run {} failed: {}", runId, e.toString());
                }
            });
            return null;
        }
    }

    /** Trace links of releases (DATA-11): each release to its commit, baseline and document versions. */
    @Component
    static class ReleaseTraceSource implements TraceSource {
        private final JdbcReleaseStore store;
        private final JsonMapper json;

        ReleaseTraceSource(JdbcReleaseStore store, JsonMapper json) {
            this.store = store;
            this.json = json;
        }

        @Override
        public List<Link> links(UUID projectId) {
            List<Link> out = new ArrayList<>();
            for (ReleaseRow r : store.releases(projectId)) {
                if (!"CANDIDATE".equals(r.status()) && !"RELEASED".equals(r.status()) || r.manifestJson() == null) {
                    continue;
                }
                out.add(new Link("RELEASE", r.releaseKey(), "COMMIT", r.commitSha(), "RELEASES", r.versionLabel()));
                JsonNode m = json.readTree(r.manifestJson());
                if (m.has("baseline")) {
                    out.add(new Link("RELEASE", r.releaseKey(), "BASELINE", m.path("baseline").path("number").asString(""),
                            "DELIVERS", ""));
                }
                for (JsonNode d : m.path("documents")) {
                    out.add(new Link("RELEASE", r.releaseKey(), "DOCUMENT_VERSION", d.path("number").asString("") + " v"
                            + d.path("version").asString(""), "INCLUDES", d.path("type").asString("")));
                }
            }
            return out;
        }

        @Override
        public List<Node> nodes(UUID projectId) {
            return store.releases(projectId).stream().filter(r -> "CANDIDATE".equals(r.status()) || "RELEASED".equals(r.status()))
                    .map(r -> new Node("RELEASE", r.releaseKey(), r.versionLabel(), r.status())).toList();
        }
    }
}
