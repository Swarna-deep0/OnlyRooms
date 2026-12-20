package com.onlyrooms.landlord.controller;

import com.onlyrooms.admin.controller.AdminHostApplicationController;
import com.onlyrooms.config.SecurityConfig;
import com.onlyrooms.landlord.dto.HostApplicationCapabilities;
import com.onlyrooms.landlord.dto.HostApplicationDecisionRequest;
import com.onlyrooms.landlord.service.HostApplicationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest({HostApplicationController.class, AdminHostApplicationController.class})
@Import(SecurityConfig.class)
class HostApplicationControllerSecurityTest {
    @Autowired MockMvc mvc;
    @MockitoBean HostApplicationService applications;
    @MockitoBean JwtDecoder jwtDecoder;

    @Test
    void anonymousUsersCannotAccessOwnerOrAdminApplications() throws Exception {
        mvc.perform(get("/api/landlord/host-application")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/landlord/host-application").contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/host-applications")).andExpect(status().isUnauthorized());
        verifyNoInteractions(applications);
    }

    @Test
    void tenantCannotRegisterHostApplicationUsingExistingTenantToken() throws Exception {
        mvc.perform(post("/api/landlord/host-application")
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_TENANT"))))
                .andExpect(status().isForbidden());
        verifyNoInteractions(applications);
    }

    @Test
    void landlordCannotReadOrApproveAdminQueue() throws Exception {
        mvc.perform(get("/api/admin/host-applications")
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_LANDLORD"))))
                .andExpect(status().isForbidden());
        mvc.perform(patch("/api/admin/host-applications/a/approve")
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_LANDLORD")))
                .contentType(APPLICATION_JSON).content("{\"expectedRevision\":0}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(applications);
    }

    @Test
    void applicationOwnerAlwaysComesFromAuthenticatedSubject() throws Exception {
        mvc.perform(post("/api/landlord/host-application")
                .with(jwt().jwt(value -> value.subject("owner-1"))
                        .authorities(new SimpleGrantedAuthority("ROLE_LANDLORD")))
                .contentType(APPLICATION_JSON).content("{\"landlordId\":\"other-owner\",\"status\":\"APPROVED\"}"))
                .andExpect(status().isCreated()).andExpect(header().string("Cache-Control", "no-store"));
        verify(applications).submit("owner-1");
        verifyNoMoreInteractions(applications);
    }

    @Test
    void administratorIdentityAndExpectedRevisionArePassedToService() throws Exception {
        mvc.perform(patch("/api/admin/host-applications/app-1/approve")
                .with(jwt().jwt(value -> value.subject("admin-1"))
                        .authorities(new SimpleGrantedAuthority("ROLE_ADMIN")))
                .contentType(APPLICATION_JSON).content("{\"expectedRevision\":0}"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"));
        verify(applications).review(eq("admin-1"), eq("app-1"),
                eq(new HostApplicationDecisionRequest(0L, null)), eq(true));
    }

    @Test
    void missingExpectedRevisionIs400WithoutExecutingDecision() throws Exception {
        mvc.perform(patch("/api/admin/host-applications/app-1/approve")
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN")))
                .contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(applications);
    }

    @Test
    void nonNumericPaginationIs400() throws Exception {
        mvc.perform(get("/api/admin/host-applications?page=abc")
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(applications);
    }

    @Test
    void capabilityAllowsClientsToHideDisabledDemoFlow() throws Exception {
        when(applications.capabilities()).thenReturn(new HostApplicationCapabilities(false, "DEMO_MANUAL_REVIEW"));
        mvc.perform(get("/api/landlord/host-application/capabilities")
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_LANDLORD"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(false));
        mvc.perform(get("/api/admin/host-applications/capabilities")
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.mode").value("DEMO_MANUAL_REVIEW"));
    }
}
