package com.onlyrooms.admin.controller;

import com.onlyrooms.admin.dto.PropertyLocationVerificationRequest;
import com.onlyrooms.admin.service.AdminPropertyLocationVerificationService;
import com.onlyrooms.config.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(
        controllers = AdminPropertyLocationVerificationController.class,
        properties = "onlyrooms.session.api-enabled=true")
@Import(SecurityConfig.class)
class AdminPropertyLocationVerificationControllerSecurityTest {

    private static final String PATH =
            "/api/admin/properties/property-1/location-verification";

    private static final String CONFIRMATION = """
            {
                "confirmed": true,
                "reason": "Reviewed existing location",
                "expectedRevision": 0,
                "expectedLatitude": 22.5726,
                "expectedLongitude": 88.3639,
                "expectedAddress": "123 Park Street",
                "expectedCity": "Kolkata",
                "expectedState": "West Bengal",
                "expectedPostalCode": "700001"
            }
            """;

    @Autowired private MockMvc mvc;
    @MockitoBean private AdminPropertyLocationVerificationService service;
    @MockitoBean private JwtDecoder jwtDecoder;

    @Test
    void anonymousVisitorCannotReadOrConfirmLocation() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        mvc.perform(patch(PATH).contentType(MediaType.APPLICATION_JSON)
                        .content(CONFIRMATION))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @Test
    void landlordAndTenantCannotUseAdministratorApproval() throws Exception {
        for (String role : new String[] {"LANDLORD", "TENANT"}) {
            mvc.perform(get(PATH).with(jwt().authorities(
                            new SimpleGrantedAuthority("ROLE_" + role))))
                    .andExpect(status().isForbidden());
            mvc.perform(patch(PATH).with(jwt().authorities(
                            new SimpleGrantedAuthority("ROLE_" + role)))
                            .contentType(MediaType.APPLICATION_JSON).content(CONFIRMATION))
                    .andExpect(status().isForbidden());
        }
        verifyNoInteractions(service);
    }

    @Test
    void administratorCanPreviewWithNoStoreCachePolicy() throws Exception {
        mvc.perform(get(PATH).with(jwt().jwt(token -> token.subject("admin-1"))
                        .authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"));
        verify(service).preview("admin-1", "property-1");
    }

    @Test
    void administratorCanSubmitAnExplicitSnapshot() throws Exception {
        mvc.perform(patch(PATH).with(jwt().jwt(token -> token.subject("admin-1"))
                        .authorities(new SimpleGrantedAuthority("ROLE_ADMIN")))
                        .contentType(MediaType.APPLICATION_JSON).content(CONFIRMATION))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"));
        verify(service).confirm(eq("admin-1"), eq("property-1"),
                any(PropertyLocationVerificationRequest.class));
    }

    @Test
    void missingOrFalseAcknowledgementAndMissingSnapshotAreBadRequests() throws Exception {
        for (String json : new String[] {
                CONFIRMATION.replace("\"confirmed\": true", "\"confirmed\": false"),
                CONFIRMATION.replace("\"confirmed\": true,", ""),
                CONFIRMATION.replace("\"expectedRevision\": 0,", "")
        }) {
            mvc.perform(patch(PATH).with(jwt().authorities(
                            new SimpleGrantedAuthority("ROLE_ADMIN")))
                            .contentType(MediaType.APPLICATION_JSON).content(json))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(service);
    }
}
