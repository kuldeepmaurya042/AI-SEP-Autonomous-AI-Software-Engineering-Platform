# Phase 7 R3 — TLS and HTTP security headers of the installed service

Installed package on the drill host `app2` (Ubuntu 26.04, Java 25), checked with OpenSSL 3 and curl on 2026-11-23.

| Check | Result |
| --- | --- |
| TLS 1.0 / 1.1 offered with every cipher allowed on the client (`@SECLEVEL=0`) | Refused by the server (alert 70, protocol version) |
| TLS 1.2 | ECDHE-ECDSA-AES256-GCM-SHA384 |
| TLS 1.3 | TLS_AES_256_GCM_SHA384 |
| Non-AEAD TLS 1.2 suites (AES-CBC with SHA-1/SHA-256, static RSA) | Refused (alert 40, handshake failure) |
| `Strict-Transport-Security` | `max-age=31536000 ; includeSubDomains` on every response; added in Phase 7 to firewall-refused responses too (D-250) |
| `X-Content-Type-Options` | `nosniff` |
| `Cache-Control` on API responses | `no-cache, no-store, max-age=0, must-revalidate` |
| `Content-Security-Policy` | As SDD 15.3; `style-src 'unsafe-inline'` is a known, accepted design choice (R2 finding Z-01) |
| Cookies | `AISEP_SESSION` and `AISEP_ADMIN` HttpOnly, Secure, SameSite (Strict for the admin cookie); `XSRF-TOKEN` Secure, readable by script by design (double-submit CSRF) |
| Server identification | No `Server` version header; the container's bare 400 page names neither server nor version (`RequestFirewallIT`) |
