package com.aisep.securitytesting.infrastructure;

import com.aisep.platform.api.CredentialCipher;
import com.aisep.platform.api.SettingsService;
import com.aisep.platform.spi.ConnectionCheck;
import com.aisep.shared.Errors;
import com.aisep.securitytesting.domain.FindingNormalizers;
import com.aisep.securitytesting.domain.NormalizedFinding;
import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The administrator's SonarQube server (FR-SCN-003, "when configured"). Reads open issues of a project
 * key with the Web API ({@code GET api/issues/search}, bearer token) and the CWE of each security rule
 * ({@code GET api/rules/show}). The token is stored encrypted and never returned.
 */
@Component
public class SonarQubeClient implements ConnectionCheck {

    public static final String SETTINGS_KEY = "security.sonarqube";
    private static final String CONTEXT = "platform_settings:security.sonarqube";

    /** Stored settings; the token is sealed. */
    public record Stored(String baseUrl, String tokenSealed, String tokenHint) {}

    /** What the administrator sees. */
    public record View(boolean configured, @Nullable String baseUrl, @Nullable String tokenHint) {}

    public record Fetched(List<NormalizedFinding> findings, int issuesRead, int pages, String rawJson) {}

    private final SettingsService settings;
    private final CredentialCipher cipher;
    private final JsonMapper json;
    private final HttpClient client;

    SonarQubeClient(SettingsService settings, CredentialCipher cipher, JsonMapper json) {
        this.settings = settings;
        this.cipher = cipher;
        this.json = json;
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).proxy(ProxySelector.getDefault())
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    private Optional<Stored> stored() {
        return settings.rawJson(SETTINGS_KEY).map(s -> json.readValue(s, Stored.class)).filter(s -> !s.baseUrl().isBlank());
    }

    public View view() {
        return stored().map(s -> new View(true, s.baseUrl(), s.tokenHint())).orElse(new View(false, null, null));
    }

    public boolean configured() {
        return stored().isPresent();
    }

    /** Saves the server; an empty base URL removes it. The URL must be https (or http on loopback, for tests). */
    public void save(@Nullable String baseUrl, @Nullable String token, UUID actorId) {
        String url = baseUrl == null ? "" : baseUrl.strip().replaceAll("/+$", "");
        if (url.isEmpty()) {
            settings.put(SETTINGS_KEY, new Stored("", "", ""), actorId);
            return;
        }
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new Errors.BadRequest("INVALID_URL", "Give the SonarQube base URL, for example https://sonar.example.com.");
        }
        boolean loopback = "http".equals(uri.getScheme()) && ("127.0.0.1".equals(uri.getHost()) || "localhost".equals(uri.getHost()));
        if (uri.getHost() == null || !("https".equals(uri.getScheme()) || loopback) || uri.getUserInfo() != null
                || uri.getQuery() != null) {
            throw new Errors.BadRequest("INVALID_URL", "The SonarQube URL must be https://host[:port][/path].");
        }
        String sealed;
        String hint;
        if (token == null || token.isBlank()) {
            Stored existing = stored().orElseThrow(() -> new Errors.BadRequest("TOKEN_REQUIRED", "Give a SonarQube user token."));
            sealed = existing.tokenSealed();
            hint = existing.tokenHint();
        } else {
            sealed = cipher.encrypt(token.strip(), CONTEXT);
            hint = "…" + token.strip().substring(Math.max(0, token.strip().length() - 4));
        }
        settings.put(SETTINGS_KEY, new Stored(url, sealed, hint), actorId);
    }

    private JsonNode get(Stored s, String pathAndQuery, String token) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(s.baseUrl() + pathAndQuery)).timeout(Duration.ofSeconds(60))
                .header("Authorization", "Bearer " + token).header("Accept", "application/json").header("User-Agent", "AI-SEP")
                .GET().build();
        HttpResponse<String> r;
        try {
            r = client.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new Errors.RuleViolation("SONARQUBE_UNREACHABLE", "SonarQube could not be reached.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Errors.RuleViolation("SONARQUBE_UNREACHABLE", "SonarQube did not answer in time.");
        }
        if (r.statusCode() == 401 || r.statusCode() == 403) {
            throw new Errors.RuleViolation("SONARQUBE_DENIED", "SonarQube refused the token (HTTP " + r.statusCode() + ").");
        }
        if (r.statusCode() == 404) {
            throw new Errors.RuleViolation("SONARQUBE_NOT_FOUND", "SonarQube does not know that project (HTTP 404).");
        }
        if (r.statusCode() >= 400) {
            throw new Errors.RuleViolation("SONARQUBE_ERROR", "SonarQube returned HTTP " + r.statusCode() + ".");
        }
        try {
            return json.readTree(r.body());
        } catch (RuntimeException e) {
            throw new Errors.RuleViolation("SONARQUBE_ERROR", "SonarQube's answer is not JSON.");
        }
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    /** All open issues of {@code projectKey}, security issues normalized (up to 10 pages of 500). */
    public Fetched fetch(String projectKey) {
        Stored s = stored().orElseThrow(() -> new Errors.RuleViolation("SONARQUBE_NOT_CONFIGURED",
                "No SonarQube server is configured; an administrator adds one under Security settings."));
        String token = cipher.decrypt(s.tokenSealed(), CONTEXT);
        List<JsonNode> pages = new ArrayList<>();
        int total = Integer.MAX_VALUE;
        int read = 0;
        for (int p = 1; p <= 10 && read < total; p++) {
            JsonNode page = get(s, "/api/issues/search?componentKeys=" + enc(projectKey) + "&resolved=false&ps=500&p=" + p, token);
            pages.add(page);
            total = page.path("paging").path("total").asInt(page.path("total").asInt(0));
            int n = page.path("issues").size();
            read += n;
            if (n == 0) {
                break;
            }
        }
        Map<String, Integer> cwe = new HashMap<>();
        List<NormalizedFinding> out = new ArrayList<>();
        for (JsonNode page : pages) {
            for (JsonNode i : page.path("issues")) {
                String rule = i.path("rule").asString("");
                if (FindingNormalizers.sonarSecurity(i) && !rule.isEmpty() && !cwe.containsKey(rule)) {
                    Integer c = FindingNormalizers.sonarRuleCwe(get(s, "/api/rules/show?key=" + enc(rule), token));
                    if (c != null) {
                        cwe.put(rule, c);
                    }
                }
            }
            try {
                out.addAll(FindingNormalizers.sonarQube(page, cwe));
            } catch (FindingNormalizers.UnreadableReport e) {
                throw new Errors.RuleViolation("SONARQUBE_ERROR", "SonarQube's issue list " + e.getMessage() + ".");
            }
        }
        return new Fetched(out, read, pages.size(), json.writeValueAsString(pages));
    }

    // Test connection (FR-CFG-003) ------------------------------------------------------------------

    @Override
    public String name() {
        return "sonarqube";
    }

    @Override
    public String title() {
        return "SonarQube";
    }

    /**
     * {@code GET api/system/status} must answer {@code UP}, then {@code GET api/issues/search?ps=1}
     * (the call findings are read with) must accept the token.
     */
    @Override
    public ConnectionCheck.Result check() {
        long start = System.nanoTime();
        Optional<Stored> found = stored();
        if (found.isEmpty()) {
            return new ConnectionCheck.Result(ConnectionCheck.Status.NOT_CONFIGURED, "No SonarQube server is configured.", Duration.ZERO);
        }
        Stored s = found.get();
        try {
            String token = cipher.decrypt(s.tokenSealed(), CONTEXT);
            JsonNode status = get(s, "/api/system/status", token);
            String state = status.path("status").asString("");
            if (!"UP".equals(state)) {
                return ConnectionCheck.Result.failed("SonarQube reports status " + (state.isEmpty() ? "unknown" : state) + ".",
                        Duration.ofNanos(System.nanoTime() - start));
            }
            get(s, "/api/issues/search?ps=1", token);
            return ConnectionCheck.Result.ok("SonarQube " + status.path("version").asString("") + " at " + URI.create(s.baseUrl()).getHost()
                    + " is UP and accepted the token", Duration.ofNanos(System.nanoTime() - start));
        } catch (Errors.RuleViolation e) {
            return ConnectionCheck.Result.failed(e.getMessage(), Duration.ofNanos(System.nanoTime() - start));
        }
    }
}
