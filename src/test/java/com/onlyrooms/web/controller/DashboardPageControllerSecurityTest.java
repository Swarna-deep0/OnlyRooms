package com.onlyrooms.web.controller;

import com.onlyrooms.config.SecurityConfig;
import jakarta.servlet.DispatcherType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(DashboardPageController.class)
@Import({SecurityConfig.class, DashboardPageControllerSecurityTest.ProtectedEndpointProbe.class})
@TestPropertySource(properties =
        "onlyrooms.cors.allowed-origins=http://localhost:5173,http://localhost:8081")
class DashboardPageControllerSecurityTest {

    @Autowired private MockMvc mvc;
    @MockitoBean private JwtDecoder jwtDecoder;

    @ParameterizedTest
    @ValueSource(strings = {
            "/dashboard", "/dashboard/", "/dashboard/sign-in", "/dashboard/register",
            "/dashboard/profile", "/dashboard/properties", "/dashboard/properties/new",
            "/dashboard/summary", "/dashboard/terms"
    })
    void directNavigationAndRefreshServeTheSamePublicLandlordShell(String path) throws Exception {
        mvc.perform(get(path).accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().string(containsString("OnlyRooms | Landlord Dashboard")))
                .andExpect(content().string(containsString("id=\"loginView\"")))
                .andExpect(content().string(matchesPattern(
                        "(?s).*src=\"/js/landlord\\.js(?:\\?[^\"]*)?\".*")));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/dashboard", "/dashboard/", "/dashboard/sign-in", "/dashboard/register",
            "/dashboard/profile", "/dashboard/properties", "/dashboard/properties/new",
            "/dashboard/summary", "/dashboard/terms"
    })
    void headRequestsArePublicAndDoNotReturnTheHtmlBody(String path) throws Exception {
        mvc.perform(head(path).accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().string(""));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/dashboard", "/dashboard/summary", "/dashboard/terms"})
    void dashboardIsNotAMutationEndpoint(String path) throws Exception {
        mvc.perform(post(path)).andExpect(status().isUnauthorized());
        mvc.perform(post(path).with(role("LANDLORD")))
                .andExpect(status().isMethodNotAllowed());
    }

    @Test
    void unknownRoutesAreNotRewrittenToCustomerOrLandlordHtml() throws Exception {
        mvc.perform(get("/dashboard/not-a-view").with(role("LANDLORD")))
                .andExpect(status().isNotFound())
                .andExpect(content().string(not(containsString("<!DOCTYPE html>"))));
        mvc.perform(get("/api/landlord/not-an-api").with(role("LANDLORD")))
                .andExpect(status().isNotFound())
                .andExpect(content().string(not(containsString("<!DOCTYPE html>"))));
    }

    @Test
    void shellAccessDoesNotGrantLandlordOrAdminApiAccess() throws Exception {
        mvc.perform(get("/api/landlord/dashboard-route-test"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/dashboard-route-test"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/tenant/dashboard-route-test"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/landlord/dashboard-route-test").with(role("TENANT")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/landlord/dashboard-route-test").with(role("ADMIN")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/dashboard-route-test").with(role("LANDLORD")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/dashboard-route-test").with(role("TENANT")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/tenant/dashboard-route-test").with(role("LANDLORD")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/tenant/dashboard-route-test").with(role("ADMIN")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/landlord/dashboard-route-test").with(role("LANDLORD")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scope").value("landlord"));
        mvc.perform(get("/api/admin/dashboard-route-test").with(role("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scope").value("admin"));
        mvc.perform(get("/api/tenant/dashboard-route-test").with(role("TENANT")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scope").value("tenant"));
    }

    @Test
    void forwardingDoesNotBypassProtectedApiAuthorization() throws Exception {
        mvc.perform(get("/api/admin/dashboard-route-test").with(request -> {
                    request.setDispatcherType(DispatcherType.FORWARD);
                    return request;
                }).with(role("LANDLORD")))
                .andExpect(status().isForbidden());
    }

    @Test
    void configuredBearerPreflightWorksAndUntrustedOriginsRemainRejected() throws Exception {
        mvc.perform(options("/api/landlord/profile")
                        .header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "Authorization,Content-Type"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"))
                .andExpect(header().doesNotExist("Access-Control-Allow-Credentials"));
        mvc.perform(options("/api/landlord/profile")
                        .header("Origin", "https://untrusted.example")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "Authorization,Content-Type"))
                .andExpect(status().isForbidden());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/landlord/requests", "/api/landlord/requests/request-1",
            "/api/landlord/properties", "/api/landlord/dashboard/summary"
    })
    void landlordReadPreflightsUseTheConfiguredLocalOrigin(String path) throws Exception {
        mvc.perform(options(path)
                        .header("Origin", "http://localhost:8081")
                        .header("Access-Control-Request-Method", "GET")
                        .header("Access-Control-Request-Headers", "Authorization,Accept"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:8081"))
                .andExpect(header().string("Access-Control-Max-Age", "600"))
                .andExpect(header().doesNotExist("Access-Control-Allow-Credentials"));
    }

    @Test
    void requestMutationPreflightAllowsOnlyTheExistingBearerHeaders() throws Exception {
        mvc.perform(options("/api/landlord/requests/request-1")
                        .header("Origin", "http://localhost:8081")
                        .header("Access-Control-Request-Method", "PATCH")
                        .header("Access-Control-Request-Headers", "Authorization,Content-Type,Accept"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:8081"))
                .andExpect(header().string("Access-Control-Allow-Methods", containsString("PATCH")))
                .andExpect(header().doesNotExist("Access-Control-Allow-Credentials"));

        mvc.perform(options("/api/landlord/requests/request-1")
                        .header("Origin", "http://localhost:8081")
                        .header("Access-Control-Request-Method", "PATCH")
                        .header("Access-Control-Request-Headers", "X-Forwarded-User"))
                .andExpect(status().isForbidden());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://untrusted.example", "http://localhost:8081.untrusted.example",
            "http://localhost:8082", "null"
    })
    void landlordRequestPreflightRejectsUnconfiguredOrigins(String origin) throws Exception {
        mvc.perform(options("/api/landlord/requests/request-1")
                        .header("Origin", origin)
                        .header("Access-Control-Request-Method", "PATCH")
                        .header("Access-Control-Request-Headers", "Authorization,Content-Type"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }

    @Test
    void actualLandlordResponsesKeepCorsAndAuthenticationSeparate() throws Exception {
        mvc.perform(get("/api/landlord/dashboard-route-test")
                        .header("Origin", "http://localhost:8081")
                        .with(role("LANDLORD")))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:8081"))
                .andExpect(header().doesNotExist("Access-Control-Allow-Credentials"));

        mvc.perform(patch("/api/landlord/dashboard-route-test")
                        .header("Origin", "http://localhost:8081")
                        .with(role("LANDLORD")))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:8081"));

        mvc.perform(get("/api/landlord/dashboard-route-test")
                        .header("Origin", "http://localhost:8081"))
                .andExpect(status().isUnauthorized());

        mvc.perform(get("/api/landlord/dashboard-route-test")
                        .header("Origin", "https://untrusted.example")
                        .with(role("LANDLORD")))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }

    private static RequestPostProcessor role(String role) {
        return jwt().jwt(value -> value.subject("routing-test-user"))
                .authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    // Test-only handlers prove the real filter chain still enforces each role.
    @RestController
    static class ProtectedEndpointProbe {
        @GetMapping("/api/landlord/dashboard-route-test")
        Map<String, String> landlord() {
            return Map.of("scope", "landlord");
        }

        @PatchMapping("/api/landlord/dashboard-route-test")
        Map<String, String> landlordMutation() {
            return Map.of("scope", "landlord");
        }

        @GetMapping("/api/admin/dashboard-route-test")
        Map<String, String> admin() {
            return Map.of("scope", "admin");
        }

        @GetMapping("/api/tenant/dashboard-route-test")
        Map<String, String> tenant() {
            return Map.of("scope", "tenant");
        }
    }
}
