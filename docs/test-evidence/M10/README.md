# M10 Source control — test evidence

**Run.** `mvn -B clean verify`, 2026-11-06. JDK 25.0.4, Spring Boot 4.1.2, JGit 7.8.1, embedded PostgreSQL 18.6. Docker Engine 29.9.2 over mutual TLS. GitHub/GitLab REST simulated by WireMock 3.13.2, with Git hosting served by a local smart-HTTP Git server (JGit GitServlet in embedded Tomcat).

**Results:**
- **Backend:** 220 tests, 0 failures, 0 errors, 3 skipped. The skipped tests are the live checks for Anthropic, GitHub and GitLab, NOT_LIVE_VERIFIED because no credentials are configured.
- **Frontend (Vitest):** 13 files, 46 tests, all passed (`vitest.txt`).
- **Browser smoke:** `e2e/source-smoke.cjs`, 1 run, passed (`e2e/source-smoke-run.log`, screenshots `m10-*.png`).
- **JaCoCo line coverage:** 90.3% overall, 89.8% on domain/application packages, 85.2% for the source-control module. Classes: `RepositoryService` 86.9%, `ScmTools` 86.6%, `GitTrees` 83.3%, `ScmWorkspaceSource` 87.5%, `ArchiveImporter` 88.5%, `WorkspaceFileSystem` 82.4%, `GitProviderSupport` 71.6%, `GitHubProvider` 87.6%, `GitLabProvider` 94.1%, `LocalProvider` 74.2%, `BranchRules` 95.8%, `SafePaths` 94.4%, `CommitMessages` 93.3%. The 80% coverage gate is met.

| Test class | Tests | Failed | Skipped | Time (s) |
| --- | --- | --- | --- | --- |
| CodeRulesTest | 5 | 0 | 0 | 0.17 |
| ModularityTest | 3 | 0 | 0 | 9.01 |
| StartupConfigurationIT | 2 | 0 | 0 | 1.13 |
| access.AccessDecisionMatrixIT | 3 | 0 | 0 | 6.52 |
| access.CapabilityAdminIT | 6 | 0 | 0 | 6.78 |
| access.EndpointDeclarationIT | 2 | 0 | 0 | 1.02 |
| access.JobAuthorizationIT | 6 | 0 | 0 | 35.60 |
| agent.AgentRuntimeIT | 7 | 0 | 0 | 6.66 |
| ai.AiGatewayIT | 6 | 0 | 0 | 3.20 |
| ai.AnthropicLiveIT | 1 | 0 | 1 | 0.01 |
| ai.api.UntrustedContentTest | 3 | 0 | 0 | 0.01 |
| ai.application.CostAndBackoffTest | 2 | 0 | 0 | 0.00 |
| ai.infrastructure.ClaudeAIProviderContractTest | 13 | 0 | 0 | 5.34 |
| approval.ApprovalIT | 5 | 0 | 0 | 2.29 |
| approval.DestructiveAuthorizationIT | 1 | 0 | 0 | 1.57 |
| audit.infrastructure.AuditLogIT | 3 | 0 | 0 | 0.07 |
| audit.infrastructure.AuditTamperIT | 1 | 0 | 0 | 5.64 |
| execution.ManualRunIT | 2 | 0 | 0 | 3.17 |
| execution.SandboxIT | 5 | 0 | 0 | 15.38 |
| execution.infrastructure.SafeTarExtractorTest | 2 | 0 | 0 | 0.01 |
| governance.OptInIT | 2 | 0 | 0 | 6.19 |
| identity.AuthenticationIT | 16 | 0 | 0 | 6.54 |
| identity.BootstrapIT | 1 | 0 | 0 | 11.66 |
| identity.LastAdminIT | 1 | 0 | 0 | 1.90 |
| identity.PasswordResetIT | 3 | 0 | 0 | 1.56 |
| identity.SessionTimeoutIT | 1 | 0 | 0 | 8.79 |
| identity.UserAdminIT | 13 | 0 | 0 | 6.29 |
| identity.domain.PasswordPolicyTest | 4 | 0 | 0 | 0.01 |
| identity.domain.SessionStateRulesTest | 2 | 0 | 0 | 0.00 |
| identity.domain.TotpTest | 3 | 0 | 0 | 0.01 |
| identity.infrastructure.RateLimiterTest | 2 | 0 | 0 | 0.41 |
| intake.IntakeIT | 3 | 0 | 0 | 29.32 |
| intake.UnscannedUploadIT | 1 | 0 | 0 | 3.73 |
| intake.infrastructure.ContentTypeDetectorTest | 9 | 0 | 0 | 0.09 |
| jobs.infrastructure.JobQueueIT | 10 | 0 | 0 | 2.72 |
| notification.application.EventStreamIT | 2 | 0 | 0 | 1.97 |
| platform.api.SecretMaskerTest | 5 | 0 | 0 | 0.00 |
| platform.infrastructure.crypto.AesGcmCredentialCipherTest | 7 | 0 | 0 | 0.01 |
| platform.infrastructure.logging.MaskingJsonLogFormatterTest | 1 | 0 | 0 | 0.00 |
| platform.infrastructure.settings.SettingsServiceIT | 1 | 0 | 0 | 0.70 |
| platform.infrastructure.storage.FileSystemArtifactStoreTest | 7 | 0 | 0 | 0.04 |
| platform.infrastructure.web.WebFoundationIT | 8 | 0 | 0 | 1.25 |
| project.ProjectHardDeleteIT | 1 | 0 | 0 | 33.37 |
| project.ProjectIT | 10 | 0 | 0 | 4.65 |
| project.domain.ProjectStateRulesTest | 3 | 0 | 0 | 0.01 |
| requirements.AnalystIT | 1 | 0 | 0 | 7.63 |
| requirements.RequirementsIT | 4 | 0 | 0 | 8.43 |
| requirements.application.BaselineExporterTest | 1 | 0 | 0 | 0.00 |
| requirements.domain.RequirementDomainTest | 3 | 0 | 0 | 0.01 |
| scm.LocalRepositoryIT | 4 | 0 | 0 | 8.77 |
| scm.RemoteProvidersIT | 2 | 0 | 0 | 3.05 |
| scm.domain.ScmDomainTest | 3 | 0 | 0 | 0.01 |
| scm.infrastructure.ArchiveImporterTest | 3 | 0 | 0 | 0.29 |
| scm.infrastructure.GitHubAppJwtTest | 1 | 0 | 0 | 0.19 |
| scm.infrastructure.ScmLiveIT | 2 | 0 | 2 | 0.00 |
| scm.infrastructure.WorkspaceFileSystemTest | 2 | 0 | 0 | 0.02 |

## What the tests showed

**`ArchiveImporterTest`, `WorkspaceFileSystemTest`, `ScmDomainTest`, `GitHubAppJwtTest` (unit):**
- **Source ZIP import:** files become Git objects without touching disk. The single top folder is stripped, executable bits are kept, internal links are stored as links, and `.git`/`__MACOSX` entries are skipped.
- **Refused archives:** traversal (`../`), absolute and drive paths, links that escape or are absolute, too many files, too large (counted from bytes read), duplicates, file/folder clashes, an archive of only `.git` content, and non-ZIP files. A zipped repository with links is refused, and so is one without a repository.
- **File tools:** cannot leave the working copy, follow links or reach `.git`. They enforce size limits, detect binaries, and edit only when the text occurs exactly once.
- **Branches and commits:** branch-name rules and protection patterns are enforced, and only the platform sets commit trailers.
- **GitHub App JWT:** it verifies with the public key and carries iat −60 s, exp +540 s and iss = app ID, for both PKCS#1 and PKCS#8 keys.
- **Defects found and fixed (D-130):** an absolute path was reinterpreted as relative instead of refused, and a ZIP whose only top folder was `.git/` was imported.

**`LocalRepositoryIT` (real HTTP and PostgreSQL):**
- **Import and browsing:** ZIP import; browsing by working copy and by branch; history with bot author and trailers; ZIP export.
- **Refused import:** a hostile import is refused, changes nothing and is recorded in the operation log and in the audit chain with the commit SHA. Viewers read but cannot import; the owner without DEVELOPER cannot import; outsiders get 404.
- **Agent tools:** reads return untrusted SOURCE_CODE data, then write, edit and search run. A commit on `main` is refused; a commit on `aisep/login` succeeds, with forged trailers replaced. Non-developers are refused server-side.
- **Push authorizations:**
  - A feature branch is pushed through `open_pull_request`.
  - A push to `main` needs `GIT_PUSH_PROTECTED`, and the 403 names it. Once approved it works once, and the next push is refused again.
  - An amended branch is rejected as non-fast-forward; a force push needs `GIT_FORCE_PUSH`.
  - Branch deletion needs `GIT_BRANCH_DELETE`.
  - All of these are audited.
- **Repository archives:** a Git bundle brings `main` and `develop` with history, and a zipped repository works too.
- **Sandbox snapshot and clean-up:** the snapshot excludes `.git` and ignored files, and `ProjectDeleted` removes the repository and the working copy.

**`RemoteProvidersIT` (WireMock REST + real smart-HTTP Git server):**
- **GitHub App:**
  - The JWT is exchanged for an installation token, with `X-GitHub-Api-Version: 2026-03-10` verified.
  - A rejected credential is not stored, and only the owner configures.
  - A repository with a clone URL on another host is neither offered nor linkable (502).
  - The sync job clones over HTTP with `x-access-token`.
  - The agent commits on `aisep/cart`, and `open_pull_request` pushes and creates PR #7. Its body carries the summary, FR-001/FR-002, the task, the evidence and the commit SHA.
  - `develop` needs an authorization.
  - The private key and token are absent from responses, from the stored ciphertext and from all captured logs.
- **GitLab:**
  - A wrong token is refused, as is GitHub auth on a GitLab project. The hint shows only the last 4 characters, and re-saving without the secret keeps it.
  - Revalidation lists repositories.
  - A repository missing on the server fails the sync job after one retry, with the reason shown.
  - The merge request is created with `PRIVATE-TOKEN`, and Git uses `oauth2`.
- **Logs:** the token is absent from the logs.

**`ManualRunIT` (Docker):** the build sandbox now runs `build.sh` from the imported working copy instead of a stand-in.

**Browser smoke (`source-smoke-run.log`):**
- **Local project:** first admin with MFA, who grants itself DEVELOPER. A local project imports a 4-file ZIP in the Development section. Files and `src/Order.java` are browsed; history shows the trailers; branches show `main` as default, protected and checked out.
- **Hostile ZIP:** it is refused with the path named, and the repository log shows the success and the failure. The source ZIP downloads as a valid archive.
- **GitHub project:** the connection form refuses a non-HTTPS server URL. Nothing is stored, and the token is not in any response.

## Not verified live
- **GitHub (App and PAT) and GitLab:** NOT_LIVE_VERIFIED, because no test credentials are configured. `ScmLiveIT` runs read-only checks once `AISEP_TEST_GITHUB_PAT` or `AISEP_TEST_GITLAB_TOKEN` is set (FR-SCM-016, RSK-17).
