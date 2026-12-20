
package com.onlyrooms.admin.controller;

import com.onlyrooms.admin.dto.AdminAuditHistoryResponse;
import com.onlyrooms.admin.service.AdminAuditHistoryService;
import com.onlyrooms.config.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(AdminAuditHistoryController.class)
@Import(SecurityConfig.class)
class AdminAuditHistoryControllerSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AdminAuditHistoryService auditHistoryService;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @Test
    void shouldAllowAdminToReadAuditHistory() throws Exception {
        when(auditHistoryService.getHistory(0, 20, null))
                .thenReturn(new AdminAuditHistoryResponse(
                        List.of(), 0, 20, 0
                ));

        mockMvc.perform(get("/api/admin/audit-logs")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))
                        )))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalItems").value(0))
                .andExpect(jsonPath("$.totalPages").value(0));

        verify(auditHistoryService).getHistory(0, 20, null);
    }

    @Test
    void shouldRejectTenantAccess() throws Exception {
        mockMvc.perform(get("/api/admin/audit-logs")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_TENANT"))
                        )))
                .andExpect(status().isForbidden());

        verifyNoInteractions(auditHistoryService);
    }

    @Test
    void shouldRejectLandlordAccess() throws Exception {
        mockMvc.perform(get("/api/admin/audit-logs")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_LANDLORD"))
                        )))
                .andExpect(status().isForbidden());

        verifyNoInteractions(auditHistoryService);
    }

    @Test
    void shouldPassPaginationAndPropertyFilterToService() throws Exception {
        when(auditHistoryService.getHistory(1, 10, "property-7"))
                .thenReturn(new AdminAuditHistoryResponse(
                        List.of(), 1, 10, 15
                ));

        mockMvc.perform(get("/api/admin/audit-logs")
                        .param("page", "1")
                        .param("size", "10")
                        .param("propertyId", "property-7")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))
                        )))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(10))
                .andExpect(jsonPath("$.totalItems").value(15))
                .andExpect(jsonPath("$.totalPages").value(2));

        verify(auditHistoryService).getHistory(1, 10, "property-7");
    }

    @Test
    void shouldReturnBadRequestForNegativePage() throws Exception {
        mockMvc.perform(get("/api/admin/audit-logs")
                        .param("page", "-1")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))
                        )))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(auditHistoryService);
    }

    @Test
    void shouldReturnBadRequestForPageSizeAboveLimit() throws Exception {
        mockMvc.perform(get("/api/admin/audit-logs")
                        .param("size", "101")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))
                        )))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(auditHistoryService);
    }

    @Test
    void shouldRejectUnauthenticatedAuditAccess() throws Exception {
        mockMvc.perform(get("/api/admin/audit-logs"))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(auditHistoryService);
    }

    @Test
    void shouldRejectZeroPageSize() throws Exception {
        mockMvc.perform(get("/api/admin/audit-logs")
                        .param("size", "0")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))
                        )))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(auditHistoryService);
    }

    @Test
    void shouldRejectNegativePageSize() throws Exception {
        mockMvc.perform(get("/api/admin/audit-logs")
                        .param("size", "-1")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))
                        )))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(auditHistoryService);
    }

    @Test
    void shouldRejectNonNumericPaginationParameters() throws Exception {
        mockMvc.perform(get("/api/admin/audit-logs")
                        .param("page", "invalid")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))
                        )))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/admin/audit-logs")
                        .param("size", "invalid")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))
                        )))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(auditHistoryService);
    }

    @Test
    void shouldAcceptMaximumPageSize() throws Exception {
        when(auditHistoryService.getHistory(0, 100, null))
                .thenReturn(new AdminAuditHistoryResponse(
                        List.of(), 0, 100, 0
                ));

        mockMvc.perform(get("/api/admin/audit-logs")
                        .param("size", "100")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))
                        )))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.size").value(100));

        verify(auditHistoryService).getHistory(0, 100, null);
    }
}
