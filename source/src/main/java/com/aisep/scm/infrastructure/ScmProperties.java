package com.aisep.scm.infrastructure;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * {@code aisep.scm.*} (SDD 8).
 *
 * @param featureBranchPrefix prefix of branches agents and developers work on (FR-SCM-010)
 * @param protectedBranches branch names or {@code prefix/*} patterns treated as protected in every
 *     provider, in addition to the provider's own protection and the default branch
 * @param botName commit author and committer name (ISS-16)
 * @param botEmail commit author and committer e-mail
 * @param maxImportFiles archive entry limit (FR-SCM-006)
 * @param maxImportSize expanded archive size limit (FR-SCM-006)
 * @param maxUploadSize upload limit for ZIP and repository archives
 * @param allowInsecureHttp allow {@code http://} provider URLs; for tests against local stand-ins only
 * @param gitTimeout network timeout of one Git transport operation
 * @param readMaxSize largest file the read tool and the file view return
 * @param writeMaxSize largest file the write tools accept
 * @param searchMaxResults most matches one search returns
 */
@ConfigurationProperties("aisep.scm")
public record ScmProperties(
        @DefaultValue("aisep/") String featureBranchPrefix,
        @DefaultValue({"main", "master", "develop", "release/*"}) List<String> protectedBranches,
        @DefaultValue("AI-SEP") String botName,
        @DefaultValue("ai-sep@localhost") String botEmail,
        @DefaultValue("100000") int maxImportFiles,
        @DefaultValue("2GB") DataSize maxImportSize,
        @DefaultValue("1GB") DataSize maxUploadSize,
        @DefaultValue("false") boolean allowInsecureHttp,
        @DefaultValue("120s") Duration gitTimeout,
        @DefaultValue("512KB") DataSize readMaxSize,
        @DefaultValue("1MB") DataSize writeMaxSize,
        @DefaultValue("100") int searchMaxResults) {}
