# Contributing to AI-SEP

Thank you for your interest in AI-SEP — Autonomous AI Software Engineering Platform.

## Before you start

- Open an issue to discuss a larger change before writing it.
- Requirements are in `docs/srs/`, the design in `docs/sdd/`. A change that alters behaviour should say which requirement (for example `FR-AI-020`) it implements or changes.
- Security issues: follow [SECURITY.md](SECURITY.md), not a public issue.

## Building and testing

You need JDK 25, Maven 3.9+, Node.js 22 or newer, and Docker for the sandbox integration tests.

```bash
cd source
mvn clean verify          # backend and frontend tests, architecture rules, 80% coverage gate
```

To run AI-SEP locally, see [docs/manuals/developer-setup.md](docs/manuals/developer-setup.md).

## Pull requests

- Keep each pull request focused, with tests for new behaviour; `mvn clean verify` must pass.
- Follow the existing module boundaries (Spring Modulith; `ModularityTest` checks them) and the rules enforced by `SourceRulesTest` and `CodeRulesTest`.
- Every endpoint declares its operation (`@RequiresAccess`); every security-relevant action is audited.
- Never commit secrets, real credentials or personal data. Test fixtures use obvious placeholders.
- Update the manuals when you change behaviour users or administrators see.

By contributing you agree that your contribution is licensed under the Apache License 2.0, the licence of this project.
