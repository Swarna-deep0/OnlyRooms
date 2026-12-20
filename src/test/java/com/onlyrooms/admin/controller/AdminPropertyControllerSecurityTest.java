
package com.onlyrooms.admin.controller;
import java.util.List;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import com.onlyrooms.admin.service.AdminPropertyVerificationService;
import com.onlyrooms.config.SecurityConfig;
import com.onlyrooms.admin.dto.PropertySuspensionRequest;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import org.junit.jupiter.api.Test;
import com.onlyrooms.property.service.PropertyLocationChangeService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;


import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AdminPropertyController.class)
@Import(SecurityConfig.class)
class AdminPropertyControllerSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AdminPropertyVerificationService verificationService;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @MockitoBean
    private PropertyLocationChangeService locationChangeService;

    @Test
    void shouldRejectTenantAccessingAdminEndpoint() throws Exception {

        mockMvc.perform(get("/api/admin/properties/pending")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_TENANT"))
                        )))
                .andExpect(status().isForbidden());

        verifyNoInteractions(verificationService);
    }

    @Test
    void shouldRejectLandlordAccessingAdminEndpoint() throws Exception {

        mockMvc.perform(get("/api/admin/properties/pending")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_LANDLORD"))
                        )))
                .andExpect(status().isForbidden());

        verifyNoInteractions(verificationService);
    }

    @Test
    void shouldAllowAdminAccessingPendingProperties() throws Exception {

        when(verificationService.getPendingProperties())
                .thenReturn(List.of());

        mockMvc.perform(get("/api/admin/properties/pending")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))
                        )))
                .andExpect(status().isOk());

        verify(verificationService).getPendingProperties();
    }


    @Test
    void tenantCannotSuspendProperty() throws Exception {
        mockMvc.perform(patch("/api/admin/properties/property-1/suspend")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_TENANT"))
                        ))
                        .contentType(APPLICATION_JSON)
                        .content("{\"reason\":\"Repeated customer complaints\"}"))
                .andExpect(status().isForbidden());

        verifyNoInteractions(verificationService);
    }

    @Test
    void landlordCannotRestoreProperty() throws Exception {
        mockMvc.perform(patch("/api/admin/properties/property-1/restore")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_LANDLORD"))
                        )))
                .andExpect(status().isForbidden());

        verifyNoInteractions(verificationService);
    }

    @Test
    void adminCanSuspendProperty() throws Exception {
        mockMvc.perform(patch("/api/admin/properties/property-1/suspend")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))
                        ))
                        .contentType(APPLICATION_JSON)
                        .content("{\"reason\":\"Repeated customer complaints\"}"))
                .andExpect(status().isOk());

        verify(verificationService).suspendProperty(
                eq("property-1"),
                anyString(),
                any(PropertySuspensionRequest.class)
        );
    }

    @Test
    void adminCanRestoreProperty() throws Exception {
        mockMvc.perform(patch("/api/admin/properties/property-1/restore")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))
                        )))
                .andExpect(status().isOk());

        verify(verificationService).restoreProperty(
                eq("property-1"),
                anyString()
        );
    }

    @Test
    void tenantCannotRestoreProperty() throws Exception {
        mockMvc.perform(
                patch("/api/admin/properties/property-1/restore")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_TENANT"))
                        ))
        ).andExpect(status().isForbidden());

        verifyNoInteractions(verificationService);
    }

    @Test
    void landlordCannotSuspendProperty() throws Exception {
        mockMvc.perform(
                patch("/api/admin/properties/property-1/suspend")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_LANDLORD"))
                        ))
                        .contentType(APPLICATION_JSON)
                        .content("{\"reason\":\"Repeated customer complaints\"}")
        ).andExpect(status().isForbidden());

        verifyNoInteractions(verificationService);
    }

    @Test
    void unauthenticatedUserCannotSuspendProperty() throws Exception {
        mockMvc.perform(
                patch("/api/admin/properties/property-1/suspend")
                        .contentType(APPLICATION_JSON)
                        .content("{\"reason\":\"Repeated customer complaints\"}")
        ).andExpect(status().isUnauthorized());

        verifyNoInteractions(verificationService);
    }

    @Test
    void unauthenticatedUserCannotRestoreProperty() throws Exception {
        mockMvc.perform(
                patch("/api/admin/properties/property-1/restore")
        ).andExpect(status().isUnauthorized());

        verifyNoInteractions(verificationService);
    }

    @Test
    void adminCannotSuspendPropertyWithInvalidReason() throws Exception {
        mockMvc.perform(
                patch("/api/admin/properties/property-1/suspend")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))
                        ))
                        .contentType(APPLICATION_JSON)
                        .content("{\"reason\":\"bad\"}")
        ).andExpect(status().isBadRequest());

        verifyNoInteractions(verificationService);
    }

    @Test
    void adminCanAccessHostedProperties() throws Exception {
        when(verificationService.getHostedProperties())
                .thenReturn(List.of());

        mockMvc.perform(
                get("/api/admin/properties/hosted")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))
                        ))
        ).andExpect(status().isOk());

        verify(verificationService).getHostedProperties();
    }

    @Test
    void tenantCannotAccessHostedProperties() throws Exception {
        mockMvc.perform(
                get("/api/admin/properties/hosted")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_TENANT"))
                        ))
        ).andExpect(status().isForbidden());

        verifyNoInteractions(verificationService);
    }

    @Test
    void landlordCannotAccessHostedProperties() throws Exception {
        mockMvc.perform(
                get("/api/admin/properties/hosted")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_LANDLORD"))
                        ))
        ).andExpect(status().isForbidden());

        verifyNoInteractions(verificationService);
    }

    @Test
    void unauthenticatedUserCannotAccessHostedProperties() throws Exception {
        mockMvc.perform(
                get("/api/admin/properties/hosted")
        ).andExpect(status().isUnauthorized());

        verifyNoInteractions(verificationService);
    }
}
