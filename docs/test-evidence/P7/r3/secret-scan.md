# Phase 7 R3 — Secret scan of the repository history

2026-11-23. All 54 commits of all branches and tags (`git log -p --all`, 35.8 MB of patches) were searched for added lines matching: Anthropic keys (`sk-ant-…`), GitHub tokens (`ghp_`, `github_pat_`), GitLab tokens (`glpat-`), AWS access keys (`AKIA…`), Slack tokens, PEM private keys, JWTs, and assignments of 16+ character values to names like password, secret, api key or token.

| Match | Where | Verdict |
| --- | --- | --- |
| `sk-ant-test-…-000…` (10 files) | integration tests | Placeholder keys sent to the WireMock simulator |
| `sk-ant-api03-abcdefghijklmnop`, `ghp_abcdef…0123456789`, `glpat-abcdef…`, `AKIAABCDEFGHIJKLMNOP`, PEM header with body `MIIEow` | `SecretMaskerTest`, `MaskingJsonLogFormatterTest` | Made-up values that prove the masker removes them |
| `AKIAIOSFODNN7EXAMPLE` | Trivy report fixture | AWS's documented example key |
| PEM private key | `GitHubAppJwtTest` | Generated at test run time from a fresh RSA key pair; the literal is only the PEM header |
| `password: AISEP_DB_PASSWORD` | `deployment/application.yml` | Reference to an environment variable, no value |
| `API_KEY=simulator-key-not-secret` | `e2e/drill/run-drill.sh` | Simulator placeholder |
| Test passwords and TOTP secrets (`Correct-Horse-Battery-9…`, `JBSWY3DPEHPK3PXP`, RFC 6238 test secret) | tests | Test fixtures for embedded databases and RFC test vectors |

No real credential has ever been committed. The application reads every secret from `/etc/ai-sep/secrets.env` or the environment (Administrator Manual 13.1), and `SecretsNeverLeakIT` proves secrets never appear in responses, logs or audit records.
