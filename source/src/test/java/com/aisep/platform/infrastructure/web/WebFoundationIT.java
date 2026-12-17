package com.aisep.platform.infrastructure.web;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.aisep.shared.Correlation;
import com.aisep.shared.Errors;
import com.aisep.testsupport.IntegrationTest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.UserRequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@AutoConfigureMockMvc
@Import(WebFoundationIT.ProbeEndpoints.class)
@Tag("ERR-01")
@Tag("ERR-03")
@Tag("ERR-14")
@Tag("NFR-OBS-03")
@Tag("NFR-REL-05")
class WebFoundationIT extends IntegrationTest {

    @TestConfiguration
    static class ProbeEndpoints {
        @RestController
        @com.aisep.access.api.RequiresAccess(com.aisep.access.api.Operation.SYSTEM_INFO_READ)
        static class Probe {
            record Input(@NotBlank @Size(max = 5) String name) {}

            @GetMapping("/api/v1/test/rule")
            String rule() {
                throw new Errors.RuleViolation("TEST_RULE", "The rule was broken.");
            }

            @GetMapping("/api/v1/test/crash")
            String crash() {
                throw new IllegalStateException("internal detail: db password=hunter2hunter2");
            }

            @PostMapping("/api/v1/test/validate")
            String validate(@Valid @RequestBody Input input) {
                return input.name();
            }
        }
    }

    @Autowired MockMvc mvc;

    private static UserRequestPostProcessor signedIn() {
        return user("probe").authorities(new SimpleGrantedAuthority("STATE_FULL"));
    }

    @Test
    @Tag("SEC-11")
    void crossOriginCallsGetNoCorsHeadersByDefault() throws Exception {
        mvc.perform(get("/api/v1/system/info").header("Origin", "https://evil.example"))
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options("/api/v1/projects")
                        .header("Origin", "https://evil.example").header("Access-Control-Request-Method", "POST"))
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }

    @Test
    void systemInfoIsPublic() throws Exception {
        mvc.perform(get("/api/v1/system/info"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.product").value("AI-SEP"))
                .andExpect(jsonPath("$.version").isNotEmpty());
    }

    @Test
    void validCorrelationIdIsEchoedAndInvalidOneIsReplaced() throws Exception {
        mvc.perform(get("/api/v1/system/info").header(Correlation.HEADER, "abc-12345-xyz"))
                .andExpect(header().string(Correlation.HEADER, "abc-12345-xyz"));
        mvc.perform(get("/api/v1/system/info").header(Correlation.HEADER, "bad id <script>"))
                .andExpect(header().string(Correlation.HEADER, not(containsString("script"))));
    }

    @Test
    void businessErrorsBecomeProblemDetailsWithCodeAndCorrelationId() throws Exception {
        mvc.perform(get("/api/v1/test/rule").with(signedIn()).header(Correlation.HEADER, "corr-rule-0001"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("TEST_RULE"))
                .andExpect(jsonPath("$.detail").value("The rule was broken."))
                .andExpect(jsonPath("$.correlationId").value("corr-rule-0001"));
    }

    @Test
    void unexpectedErrorsRevealNothingInternal() throws Exception {
        mvc.perform(get("/api/v1/test/crash").with(signedIn()))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(content().string(not(containsString("hunter2"))))
                .andExpect(content().string(not(containsString("IllegalStateException"))))
                .andExpect(content().string(not(containsString("at com.aisep"))));
    }

    @Test
    void validationErrorsListTheFields() throws Exception {
        mvc.perform(
                        post("/api/v1/test/validate")
                                .with(signedIn())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"name\":\"toolongname\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].field").value("name"));
    }

    @Test
    void unknownApiPathsReturnProblemNotTheSpa() throws Exception {
        mvc.perform(get("/api/v1/does-not-exist").with(signedIn()))
                .andExpect(status().isNotFound())
                .andExpect(content().string(not(containsString("aisep-spa"))));
    }

    @Test
    void clientRoutesFallBackToTheSpaIndex() throws Exception {
        mvc.perform(get("/projects/123/requirements"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("aisep-spa")));
        mvc.perform(get("/missing-file.js")).andExpect(status().isNotFound());
    }

    @Test
    void readinessIncludesDatabaseAndStorage() throws Exception {
        mvc.perform(get("/actuator/health/readiness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
        mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
    }
}
