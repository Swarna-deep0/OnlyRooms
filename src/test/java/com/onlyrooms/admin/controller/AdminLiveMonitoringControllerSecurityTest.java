package com.onlyrooms.admin.controller;

import com.onlyrooms.admin.dto.AdminLiveOwnerPage;
import com.onlyrooms.admin.dto.AdminLiveOwnerResponse;
import com.onlyrooms.admin.dto.AdminOwnerPropertiesResponse;
import com.onlyrooms.admin.service.AdminLiveMonitoringService;
import com.onlyrooms.config.SecurityConfig;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = AdminLiveMonitoringController.class,
        properties = {"onlyrooms.session.api-enabled=true",
                "onlyrooms.cors.allowed-origins=https://admin.onlyrooms.test"})
@Import(SecurityConfig.class)
class AdminLiveMonitoringControllerSecurityTest {
    @Autowired MockMvc mvc;
    @MockitoBean AdminLiveMonitoringService monitoring;
    @MockitoBean JwtDecoder decoder;

    @Test
    void anonymousCannotReadOwnerDirectory() throws Exception {
        mvc.perform(get("/api/admin/live-monitoring/owners"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(monitoring);
    }

    @Test
    void landlordAndTenantCannotReadOtherOwnersEvenWithAllScope() throws Exception {
        for (String role : List.of("LANDLORD", "TENANT")) {
            mvc.perform(get("/api/admin/live-monitoring/owners/owner-a/properties")
                    .param("scope", "all")
                    .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_" + role))))
                    .andExpect(status().isForbidden());
        }
        verifyNoInteractions(monitoring);
    }

    @Test
    void adminGetsOnlyTheOwnerSummaryContractAndNoStore() throws Exception {
        when(monitoring.getOwners("admin", 0, 20)).thenReturn(new AdminLiveOwnerPage(
                List.of(new AdminLiveOwnerResponse("owner-a", "Owner A", 3)), 0, 20, 1, 1));

        mvc.perform(get("/api/admin/live-monitoring/owners")
                .with(jwt().jwt(j -> j.subject("admin"))
                        .authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items[0].ownerId").value("owner-a"))
                .andExpect(jsonPath("$.items[0].ownerName").value("Owner A"))
                .andExpect(jsonPath("$.items[0].livePropertyCount").value(3))
                .andExpect(jsonPath("$.items[0].password").doesNotExist())
                .andExpect(jsonPath("$.items[0].email").doesNotExist());
    }

    @Test
    void ownerExpansionDefaultsToLiveScope() throws Exception {
        when(monitoring.getOwnerProperties("admin", "owner-a", "live", 0, 20))
                .thenReturn(new AdminOwnerPropertiesResponse(
                        "owner-a", "Owner A", "live", List.of(), 0, 20, 0, 0));
        mvc.perform(get("/api/admin/live-monitoring/owners/owner-a/properties")
                .with(jwt().jwt(j -> j.subject("admin"))
                        .authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scope").value("live"));
        verify(monitoring).getOwnerProperties("admin", "owner-a", "live", 0, 20);
    }

    @Test
    void malformedPageIsBadRequestWithoutInvokingService() throws Exception {
        mvc.perform(get("/api/admin/live-monitoring/owners").param("page", "abc")
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(monitoring);
    }

    @Test
    void configuredOriginCanPreflightMonitoringWithoutBypassingAuthentication() throws Exception {
        mvc.perform(options("/api/admin/live-monitoring/owners")
                .header("Origin", "https://admin.onlyrooms.test")
                .header("Access-Control-Request-Method", "GET")
                .header("Access-Control-Request-Headers", "Authorization"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "https://admin.onlyrooms.test"))
                .andExpect(header().doesNotExist("Access-Control-Allow-Credentials"));
        mvc.perform(get("/api/admin/live-monitoring/owners")
                .header("Origin", "https://admin.onlyrooms.test"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(monitoring);
    }

    @Test
    void untrustedOriginIsRejectedBeforeTheMonitoringService() throws Exception {
        mvc.perform(get("/api/admin/live-monitoring/owners")
                .header("Origin", "https://untrusted.example")
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isForbidden());
        verifyNoInteractions(monitoring);
    }

    @Test
    void configuredOriginCanPreflightTheNewAdminPatchRoute() throws Exception {
        mvc.perform(options("/api/admin/properties/property-1/location-verification")
                .header("Origin", "https://admin.onlyrooms.test")
                .header("Access-Control-Request-Method", "PATCH")
                .header("Access-Control-Request-Headers", "Authorization,Content-Type"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "https://admin.onlyrooms.test"));
        verifyNoInteractions(monitoring);
    }
}
