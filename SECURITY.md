# Security policy

AI-SEP runs AI agents and untrusted code (in sandboxes), stores credentials and keeps an audit trail, so security reports are taken seriously.

## Reporting a vulnerability

Please **do not open a public issue** for a vulnerability. Report it privately:

1. On GitHub: the repository's **Security** tab → **Report a vulnerability** (private vulnerability reporting), or
2. By e-mail to kuldeepmaurya042@gmail.com with "AI-SEP security" in the subject.

Include the affected version or commit, the steps to reproduce, and the impact you expect. You will get an acknowledgement within 7 days. Please give a reasonable time to fix the issue before disclosing it publicly; reporters are credited in the release notes unless they prefer otherwise.

## Supported versions

| Version | Supported |
| --- | --- |
| 1.0 release candidates and the latest `main` | Yes |
| Older builds | No |

## Scope

In scope: the AI-SEP application, its deployment scripts and sandbox images in this repository. Out of scope: vulnerabilities in third-party services (Anthropic, GitHub, GitLab, SonarQube) and in a deployment's own infrastructure. The security design, threat model and the controls that are tested are described in the Software Design Document (section 15) and `docs/test-evidence/P7/`.
