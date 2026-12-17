# Phase 6 S3 — System journeys per role, accessibility on every main screen

**Run:** 2026-11-16. `DRILL_MODE=system e2e/drill/run-drill.sh target/release/AI-SEP-0.1.0-SNAPSHOT.tar.gz`. The delivery package from the release build was installed with the Installation Guide commands on a clean Ubuntu 26.04 host (`app1`, systemd, PostgreSQL 18, HTTPS with its own certificate) and an execution host (`exec1`). Then `e2e/system/journeys.cjs` ran in Chromium (Playwright) with axe-core 4.11: WCAG 2.1 A and AA, colour contrast included.

| Role | Journey | Screens checked |
| --- | --- | --- |
| Anonymous | setup, sign-in | 2 |
| Administrator | MFA enrolment, home, the 12 administration screens, About, notifications, creates three users (API), user detail | 17 |
| Owner (Developer capability) | first sign-in with the temporary password, new-project dialog, creates the project, adds members, writes requirements (editor), every workspace section (17), projects list, notifications | 23 |
| Tester (Tester capability, contributor) | first sign-in, every workspace section (17) | 18 |
| Viewer (no capability, viewer) | first sign-in, every workspace section (17); is offered no "Write requirements"; is told why: "Adding documents is not available: Needs the Contributor project role (yours is Viewer)."; the administration API answers 403 | 18 |

**Result: 75 screens, 0 violations. SYSTEM JOURNEYS PASSED** (`journeys-transcript.txt`).

Defects found and fixed during S3 (D-237):
1. **aria-prohibited-attr (serious)** on the Release section: `aria-label` on a generic element (stage status). The same pattern was found and fixed in 11 more places (traceability coverage, test report, scope version, delivery summary, run output, live output, file content, disclosure texts, temporary password). `SourceRulesTest.labelledGenericElementsHaveARole` now fails the build when a labelled Box, Stack, Paper or Typography has no role or semantic component.
2. **color-contrast (serious)** on the Overview for non-owners: the helper text under a disabled field, which says why the field cannot be changed, used MUI's disabled colour. The theme now keeps helper text at the secondary text colour (about 7:1).

Component-level axe checks in Vitest did not catch either defect: jsdom does not compute colours, and those states were not rendered in the component tests. This is why the browser check on the installed package is the one of record for NFR-USE-01.
