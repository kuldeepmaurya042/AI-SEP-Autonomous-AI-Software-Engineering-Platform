# ADR walk-through: extensibility (NFR-MNT-04)

**Requirement.** Adding an agent type, a tool, a language image or a Git provider requires no change to unrelated modules.

**Method.** Each of the four additions is traced through the code as it stands at Phase 6 (commit after D-234). The trace lists every file that must change, and which module owns each file. "Unrelated" means a module whose responsibility the addition does not touch. Module boundaries are enforced by Spring Modulith (`ModularityTest.modulesRespectTheirBoundaries`): a module can reach another only through its `api` or `spi` package, so an addition cannot quietly reach into a third module.

Relevant decisions: ADR-01 (modular monolith), ADR-04 (execution host), ADR-05 (agent loop), ADR-06 (operation catalogue), ADR-07 (orchestrator plans), ADR-09 (Git in the JAR).

## 1. A new tool for agents

Example: a "list open pull requests" tool.

| Change | Module | Why |
| --- | --- | --- |
| Add a `Tool` to the module's `ToolProvider` implementation (`scm/application/ScmTools.java`) and handle it in `execute` | scm (owner of the data) | `agent.spi.ToolProvider` is the extension point. The agent runtime's `ToolRegistry` collects every `ToolProvider` bean. |
| Name an existing `Operation`, or add one to `access/api/Operation.java` | access | The runtime runs the access decision for `Tool.operation()` before every call (ADR-06). |
| List the tool key in the agent definitions that may use it (Administration > AI agents, a new definition version) | none (data) | Definitions are versioned records; no code change. |

**Not changed:** agent runtime, AI gateway, orchestration, identity, project, every other module. Nine modules already add tools this way (requirements, architecture, orchestration, scm, security testing, testing, defects, documents, execution).

## 2. A new language image

Example: a Go toolchain.

| Change | Module | Why |
| --- | --- | --- |
| Add `deployment/images/go/Dockerfile` and its name to `build-images.sh` | deployment (not a code module) | Images are built on the execution host from the local base (ADR-04, ADR-11). |
| Register the image in Administration > Execution (name, purpose BUILD/RUNTIME/TOOL, description) | none (data) | `ImageRegistry` stores images at run time; runs pick an active registered image. |
| Only if Go programs must also run as a test environment service: add a `go-app` profile to `testing/domain/TestEnvironmentDescriptor.java` | testing | The descriptor maps a runtime profile to the start command. |

**Not changed:** execution engine, job queue, agent runtime, scm, every other module. Builds and tests use the project's own commands (project settings), so a new toolchain needs no new code path.

## 3. A new Git provider

Example: Bitbucket.

| Change | Module | Why |
| --- | --- | --- |
| Add `scm/infrastructure/BitbucketProvider.java` extending `GitProviderSupport` (implements `scm.application.SourceControlProvider`) | scm | `RepositoryService` collects every `SourceControlProvider` bean by its `mode()`; HTTP, credentials and JGit transport are shared in `GitProviderSupport` and `ProviderHttp`. |
| Add the value to `project/api/RepositoryMode.java` and to the `CHECK` constraints of `projects.repository_mode` and `scm_repositories.provider` (one migration) | project (value only), scm | The repository mode is part of the project record that users choose. |
| Add the option to the project form's repository-mode list and the provider's credential types to the connection form (`DevelopmentSection.tsx`) | frontend | Users choose the mode and how AI-SEP signs in to the provider. |

**Not changed:** orchestration, agents, testing, release, documents, every other module: they reach Git only through `scm.api` (`CommitLookup`, `SourceArchive`, `SourceStatus`) and the scm tools, which do not depend on the provider.

## 4. A new agent type

Example: a "Performance Engineer" agent.

| Change | Module | Why |
| --- | --- | --- |
| Add the role to `ai/api/AgentRole.java` and a seeded definition (system prompt, tools, limits) in a migration | ai | The role catalogue and its versioned definitions belong to the AI module. |
| Map the role to its operations in `agent/api/AgentRoleOperations.java` and add its job handler in `agent/application/AgentJobHandlers.java` | agent | The runtime starts sessions per role. |
| If it needs its own right: add a `Capability` (`access/api/Capability.java`, seeded in `capabilities`) and the operations that require it | access | Capabilities are granted by administrators per user (BR-02). |
| If it is a stage of a delivery run: add the stage to `orchestration` (`ExecutionEngine`, `PreflightService`) | orchestration | The deterministic engine runs stages (ADR-07). |
| Give it tools: as in section 1, in the modules that own the data | owner modules | |

**Not changed:** identity, project, intake, scm, execution, jobs, audit, notification, release, documents, defects. The roles that act on defects and findings (`IssueLifecycle.Acting`) are named there because those lifecycles say who may move an issue; a new agent that does not act on defects leaves them unchanged.

## Result

Every addition stays inside the modules whose responsibility it is, plus a value in the access catalogue where a new right is needed. No addition requires a change to an unrelated module. Spring Modulith verification in every build keeps it so.

The one coupling worth noting is the agent type: four modules take part (ai, agent, access, orchestration) because a new agent is at once a model definition, a runtime role, a right and possibly a stage. That is by design (SDD 6, ADR-05, ADR-06, ADR-07), and each part sits in the module that owns that concern.
