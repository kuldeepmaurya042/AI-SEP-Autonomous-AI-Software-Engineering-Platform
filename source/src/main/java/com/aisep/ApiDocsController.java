package com.aisep;

import com.aisep.access.api.Operation;
import com.aisep.access.api.RequiresAccess;
import com.fasterxml.jackson.core.JsonProcessingException;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Locale;
import org.springdoc.webmvc.api.OpenApiWebMvcResource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The REST API's OpenAPI 3 document, generated from the code by springdoc (SRS 7.4, SDD 10.1) and
 * served to administrators only. It lives under {@code /api/v1/admin}, so it needs the
 * administrator role, a fully signed-in session and the administrator cookie like every other
 * administration endpoint.
 */
@RestController
class ApiDocsController {

    static final String PATH = "/api/v1/admin/openapi.json";

    private final OpenApiWebMvcResource springdoc;

    ApiDocsController(OpenApiWebMvcResource springdoc) {
        this.springdoc = springdoc;
    }

    @GetMapping(value = PATH, produces = MediaType.APPLICATION_JSON_VALUE)
    @RequiresAccess(Operation.API_DOCS_READ)
    byte[] openApi(HttpServletRequest request, Locale locale) throws JsonProcessingException {
        return springdoc.openapiJson(request, PATH, locale);
    }

    @Configuration(proxyBeanMethods = false)
    static class Document {

        @Bean
        OpenAPI aisepOpenApi(ObjectProvider<BuildProperties> buildProperties) {
            BuildProperties build = buildProperties.getIfAvailable();
            String version = build != null && build.getVersion() != null ? build.getVersion() : "development";
            return new OpenAPI()
                    .info(new Info()
                            .title("AI-SEP API")
                            .version(version)
                            .description("""
                                    REST/JSON API of AI-SEP under /api/v1. Requests are authenticated by the \
                                    session cookie AISEP_SESSION set at sign-in (POST /api/v1/auth/login, then \
                                    two-step verification). State-changing requests carry the value of the \
                                    XSRF-TOKEN cookie in the X-XSRF-TOKEN header. Administration endpoints \
                                    (/api/v1/admin) also need the AISEP_ADMIN cookie set at sign-in. Errors are \
                                    Problem Details (RFC 9457). Operations that update a versioned record take \
                                    If-Match; operations that start work accept Idempotency-Key."""))
                    .components(new Components().addSecuritySchemes("session", new SecurityScheme()
                            .type(SecurityScheme.Type.APIKEY)
                            .in(SecurityScheme.In.COOKIE)
                            .name("AISEP_SESSION")))
                    .addSecurityItem(new SecurityRequirement().addList("session"))
                    // Relative to the installation's public base URL, so the document is the same everywhere.
                    .servers(List.of(new Server().url("/").description("This AI-SEP installation")));
        }
    }
}
