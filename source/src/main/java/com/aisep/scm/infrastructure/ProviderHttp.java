package com.aisep.scm.infrastructure;

import com.aisep.scm.domain.ScmErrors;
import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * JSON over HTTPS for the provider REST APIs. Headers carrying credentials are passed per call and
 * never logged; provider error messages are shortened before they reach users.
 */
@Component
class ProviderHttp {

    record Response(int status, JsonNode body) {}

    private final HttpClient client;
    private final JsonMapper json;
    private final Duration timeout;

    ProviderHttp(JsonMapper json, ScmProperties properties) {
        this.json = json;
        this.timeout = properties.gitTimeout();
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).proxy(ProxySelector.getDefault())
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    Response send(String provider, String method, String url, Map<String, String> headers, @Nullable Object body) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(timeout)
                .header("User-Agent", "AI-SEP");
        headers.forEach(b::header);
        if (body == null) {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            b.header("Content-Type", "application/json");
            b.method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        }
        HttpResponse<String> r;
        try {
            r = client.send(b.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new ScmErrors.ProviderError(provider + " could not be reached.", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ScmErrors.ProviderError(provider + " did not answer in time.");
        }
        JsonNode parsed;
        try {
            parsed = r.body() == null || r.body().isBlank() ? json.createObjectNode() : json.readTree(r.body());
        } catch (RuntimeException e) {
            parsed = json.createObjectNode();
        }
        if (r.statusCode() == 401) {
            throw new ScmErrors.InvalidCredential(provider + " rejected the credential (HTTP 401).");
        }
        if (r.statusCode() >= 400) {
            String message = parsed.path("message").isString() ? parsed.path("message").asString()
                    : parsed.path("message").isArray() || parsed.path("message").isObject() ? parsed.path("message").toString()
                            : parsed.path("error").asString("");
            if (message.length() > 300) {
                message = message.substring(0, 300) + "…";
            }
            if (r.statusCode() == 403 || r.statusCode() == 404) {
                throw new ScmErrors.InvalidCredential(provider + " refused access (HTTP " + r.statusCode() + ")"
                        + (message.isEmpty() ? "." : ": " + message));
            }
            throw new ScmErrors.ProviderError(provider + " returned HTTP " + r.statusCode()
                    + (message.isEmpty() ? "." : ": " + message));
        }
        return new Response(r.statusCode(), parsed);
    }
}
