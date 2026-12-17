# AI-SEP User Manual

Version 0.1.0 (Phase 6). AI-SEP turns your requirements into delivered software with AI agents that work for you under your rights: the Requirements Analyst, the Orchestrator, the Architect, the Developer, the Tester, the Security Tester and the Documentation agent. This manual is for everyone who works in projects. Administrators also read the *Administrator Manual*.

## 1. Who may do what

Three things together decide what you can do; none of them can raise another.

- **Your role in the application:** User or Administrator. Administrators manage the platform; they do not automatically run agents.
- **Your role in a project:** Owner, Contributor or Viewer.

  | In a project | Owner | Contributor | Viewer |
  | --- | --- | --- | --- |
  | See all project content | Yes | Yes | Yes |
  | Edit requirements, answer clarifications | Yes | Yes | No |
  | Run agents (if you hold the capability) | Yes | Yes | No |
  | Approve or reject checkpoints | Yes | No | No |
  | Change autonomy mode, scope and settings; manage members; request cloud AI; archive | Yes | No | No |

- **Your agent capabilities:** Architect, Developer, Tester, Security Tester, Documentation, granted by an administrator. Planning (Orchestrator) and requirements analysis need none.

Your rights are checked again at every step of every piece of work. If a capability is revoked or you leave a project while an agent works for you, that work stops at its next step ("Stopped: permission withdrawn").

When a button is missing or disabled, AI-SEP says why next to it (for example "Cloud AI opt-in is not approved for this project", or which capability is needed).

## 2. Signing in

1. Open the address your administrator gave you and sign in with your username or e-mail and password.
2. If two-step verification is on for you, enter the 6-digit **Verification code** from your authenticator app. Each code works once.
3. At your first sign-in, change the temporary password, and set up two-step verification if it is required: scan the QR code with an authenticator app, enter a code, and **store the recovery codes** somewhere safe. A recovery code works once in place of a verification code.

Forgot your password? Use the link on the sign-in page if e-mail is configured; otherwise ask an administrator to reset it. After several failed attempts your account is locked for a while (15 minutes by default). Sessions end after 30 minutes without activity and after 12 hours in any case.

## 3. Home, notifications and projects

**Home** shows My projects, My jobs, what is awaiting your decision (approvals) and what is awaiting your answer (clarification questions). The bell shows notifications; open **Notifications** to see them all and mark them read.

**Projects** lists the projects you are a member of. Search, and include archived projects if needed. **Create** a project with a name, an optional key (a short code used in document numbers, generated if left empty), a description, the **autonomy mode** and the **repository**:

- **Approval-based:** the project stops for your approval after each stage: architecture, development plan, development, testing, and the final release.
- **Fully autonomous:** after you approve the requirements baseline, the project runs on its own and stops only at checkpoints an administrator made mandatory, before destructive operations, at budget limits, at the fix-loop limit, and when a required stage cannot be performed.
- **Repository:** a local Git repository kept by AI-SEP, or a GitHub or GitLab repository you connect under Development.

Someone may offer you ownership of a project: **Accept** or **Decline** it on the Projects page.

## 4. A project's workspace

A project has these sections: Overview, Requirements, Clarifications, Architecture, Development, Testing, Defects, Security, Documents, Generated documents, Traceability, Approvals, Release, Activity, Members, Settings and Cloud AI. Its state is shown at the top (Draft, Analysis, Clarification, Baseline pending, Baselined, In progress, Awaiting approval, Paused, Frozen, Ready for release, Released, Delivered (limited scope), Archived).

The usual path:

1. **Documents:** give AI-SEP your requirements. **Write requirements** in Markdown, or upload files (several at once; each refused file is listed with its reason). Uploads are scanned and parsed in a sandbox; the parse status of each file is shown.
2. **Cloud AI:** agents send project content to the AI provider only after the Owner requested it and an administrator approved it. The Owner chooses **Request**, reads the disclosure, confirms **I have read this disclosure** and **Send request**. Without approval, AI work is blocked with that reason.
3. **Requirements:** **Run requirements analysis**. The Requirements Analyst extracts requirements and asks one consolidated questionnaire.
4. **Clarifications:** answer the open questions (**Save draft** keeps your answers until you submit). Answers that raise new questions start a follow-up round. Optional questions can be turned into recorded assumptions; mandatory ones must be answered.
5. **Requirements:** when no mandatory question is open, the baseline is drafted. The Owner reviews it and approves it on **Approvals**. The approved baseline cannot change; later changes go through **New change request**.
6. **Overview:** **Ask the Orchestrator for a plan**. Review the delivery plan and the pre-flight check, then **Confirm and start**. The Overview shows the stages, the running task and the delivery summary; **Pause** and **Resume** control the run.
7. The agents work stage by stage (architecture, development, testing, security review, documentation). In approval-based projects, each stage ends at a checkpoint on **Approvals**: **Approve**, **Request changes** (the stage is reworked) or **Reject**.
8. **Release:** when every release criterion is met, **Prepare release**, check the readiness list, approve the final release on Approvals, and **Download** the package.

A stage that needs a capability nobody running the project holds is marked *not performed*: outside the target scope it is skipped, and the project ends as *Delivered (limited scope)*; inside the target scope the project pauses until someone with the capability continues.

## 5. Sections in detail

**Overview.** Name, description, autonomy mode, the delivery plan and execution. The Owner can **Transfer ownership** (the recipient accepts) and **Archive** the project.

**Requirements.** The requirement register with versions and history, **Add requirement**, edit a requirement (each save is a new version), baselines and change requests (**New change request**, **Submit for approval**).

**Clarifications.** The questionnaire, the register of answers and assumptions, and **Ask follow-up questions**.

**Architecture.** The architecture produced by the Architect and its change requests. An approved architecture changes only through a change request.

**Development.** The repository: branches, files, commits, uncommitted changes and pull requests. Connect GitHub (app ID and installation ID) or GitLab (server URL and token) with **Check and save**, or **Import** an archive into the local repository. **Push** sends the working branch. Agents work on `aisep/` branches and open pull requests; pushing to a protected branch (main, master, develop, release/*) needs a destructive-operation authorization (see Approvals). **Builds** runs the project's build commands in a sandbox (**Run build**); each run keeps its output and evidence (**Output**, **Live output** while it runs). A non-zero exit, a timeout or a resource limit is a result, not an error. A run stopped by the execution host or cancelled can be run again with **Retry**; the failed run is kept.

**Testing.** Test suites, cases (versioned), assets, runs and executions, requirement coverage and the test report. **Run tests** runs the test commands in a sandbox. **Record a manual result** for a manual case. A result recorded by mistake is not edited: **Correct** records a new result that replaces it, and the old one stays visible as "corrected later; not counted". **Raise defect** from a failed execution.

**Defects.** Raise a defect with steps to reproduce, expected and actual result, severity and links to requirements. Defects move NEW → ASSIGNED → IN PROGRESS → FIXED (with the fix commit) → RETEST → CLOSED or REOPENED. Only a re-execution closes a defect; deferring it or accepting the risk needs the Owner's approval.

**Security.** Scans run only against targets in an approved scope: **Propose a scope** with an authorization statement and a time window; the Owner approves it. **Run scan** (static analysis, dependency checks, or an active scan of a sandbox deployment); results become findings. AI-reported findings are marked unconfirmed until evidence confirms them. **Raise a defect for this finding** to get it fixed, then a verification scan.

**Documents.** Your uploaded and written source documents with their versions and parse status.

**Generated documents.** The 24 document types (SRS, SDD, test plan, test report, security assessment, user manual and others), the capability allowed to generate each, and their status. Generate a document; it is written from the project's evidence, and missing evidence is marked as a gap, never invented. Open a document to read its sections and files, edit its narrative (**Save narrative**) and **Submit for approval**.

**Traceability.** The requirements traceability matrix from requirements to design, code, tests, results and defects, coverage, and manual trace links (**Add a link**, **Remove**).

**Approvals.** Checkpoints, document deliverables and destructive-operation authorizations awaiting a decision. Destructive operations always need an explicit authorization for that one operation and target, in both modes, and it expires (24 hours by default): pushing to a protected or default branch, force-pushing, deleting a branch, deleting artifacts, evidence or documents, deploying outside a sandbox test environment, and scanning a target outside the sandbox.

**Release.** Release readiness (each criterion with its evidence), stage status, traceability deviations (**Record deviation** with a reason), **Prepare release**, packages to **Download**, **Verify deployment** results, and **Withdraw** a release.

**Activity.** The agent sessions of the project. **Start agent** runs an agent you hold the capability for, with a task. Open a session to see its conversation, its tool calls (allowed or refused, and why) and its live output. **Cancel session** stops a running session.

- *Paused: AI provider unavailable.* The provider did not answer after several retries. Nothing is lost: when the provider is back, open the session and choose **Resume session** (only the person who started it can). For a delivery run, use **Resume** on the Overview.
- *Paused: budget.* Your or the project's monthly AI budget is used up; ask an administrator.
- *Blocked: cloud AI not approved.* See step 2 of §4.
- *Step limit reached.* The agent used its maximum number of steps; start a new session with a narrower task.

**Members.** The Owner adds people (**Add a person**) as Contributor or Viewer, changes their role and removes them.

**Settings.** The Owner sets the build commands and test commands (one per line), the fix-loop cycle limit (how many fix-and-retest rounds before the project pauses for you) and the target scope.

## 6. Good to know

- Every action is audited, including what agents did on your behalf.
- Two people editing the same item: the second save is refused with "changed by someone else"; reload and redo your change.
- If something fails, the message carries a correlation ID; give it to your administrator.
- Times are stored in UTC and shown in your browser's time zone.
