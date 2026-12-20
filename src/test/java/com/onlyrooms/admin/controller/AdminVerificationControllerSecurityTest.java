
package com.onlyrooms.admin.controller;

import com.onlyrooms.admin.service.AdminVerificationService;
import com.onlyrooms.config.SecurityConfig;
import com.onlyrooms.document.dto.DocumentReviewRequest;
import com.onlyrooms.document.dto.TenantDocumentResponse;
import com.onlyrooms.document.entity.DocumentVerificationStatus;
import com.onlyrooms.document.entity.TenantDocumentType;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(AdminVerificationController.class)
@Import(SecurityConfig.class)
class AdminVerificationControllerSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AdminVerificationService verificationService;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    private TenantDocumentResponse sampleResponse() {
        return new TenantDocumentResponse(
                "doc-123",
                "user-123",
                TenantDocumentType.IDENTITY,
                "identity.pdf",
                "application/pdf",
                1024,
                DocumentVerificationStatus.PENDING,
                null,
                null,
                null,
                null
        );
    }

    @Test
    void shouldRejectUnauthenticatedAccess() throws Exception {

        mockMvc.perform(get("/api/admin/documents/pending"))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(verificationService);
    }

    @Test
    void shouldRejectTenantAccessingAdminDocuments() throws Exception {

        mockMvc.perform(get("/api/admin/documents/pending")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_TENANT"))
                        )))
                .andExpect(status().isForbidden());

        verifyNoInteractions(verificationService);
    }

    @Test
    void shouldRejectLandlordAccessingAdminDocuments() throws Exception {

        mockMvc.perform(get("/api/admin/documents/pending")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_LANDLORD"))
                        )))
                .andExpect(status().isForbidden());

        verifyNoInteractions(verificationService);
    }

    @Test
    void shouldAllowAdminToGetPendingDocuments() throws Exception {

        when(verificationService.getPendingDocuments())
                .thenReturn(List.of(sampleResponse()));

        mockMvc.perform(get("/api/admin/documents/pending")
                        .with(jwt().authorities(
                                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))
                        )))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value("doc-123"))
                .andExpect(jsonPath("$[0].verificationStatus").value("PENDING"));

        verify(verificationService).getPendingDocuments();
    }

    @Test
    void shouldAllowAdminToApproveDocument() throws Exception {

        when(verificationService.approveDocument("doc-123", "admin-123"))
                .thenReturn(sampleResponse());

        mockMvc.perform(post("/api/admin/documents/doc-123/approve")
                        .with(jwt()
                                .jwt(token -> token.subject("admin-123"))
                                .authorities(List.of(
                                        new SimpleGrantedAuthority("ROLE_ADMIN")
                                ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("doc-123"));

        verify(verificationService)
                .approveDocument("doc-123", "admin-123");
    }

    @Test
    void shouldAllowAdminToRejectDocument() throws Exception {

        DocumentReviewRequest request = new DocumentReviewRequest();
        request.setRejectionReason("Document image is unclear");

        when(verificationService.rejectDocument(
                eq("doc-123"),
                eq("admin-123"),
                any(DocumentReviewRequest.class)
        )).thenReturn(sampleResponse());

        mockMvc.perform(post("/api/admin/documents/doc-123/reject")
                        .with(jwt()
                                .jwt(token -> token.subject("admin-123"))
                                .authorities(List.of(
                                        new SimpleGrantedAuthority("ROLE_ADMIN")
                                )))
                        .contentType("application/json")
                        .content("""
                                {
                                  "rejectionReason": "Document image is unclear"
                                }
                                """))
                .andExpect(status().isOk());

        verify(verificationService).rejectDocument(
                eq("doc-123"),
                eq("admin-123"),
                any(DocumentReviewRequest.class)
        );
    }

    @Test
    void shouldRejectInvalidRejectionRequestBeforeServiceCall()
            throws Exception {

        mockMvc.perform(post("/api/admin/documents/doc-123/reject")
                        .with(jwt().authorities(List.of(
                                new SimpleGrantedAuthority("ROLE_ADMIN")
                        )))
                        .contentType("application/json")
                        .content("""
                                {
                                  "rejectionReason": "Bad"
                                }
                                """))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(verificationService);
    }

    @Test
    void shouldAllowAdminToViewDocumentFile() throws Exception {

        ByteArrayResource resource =
                new ByteArrayResource("test-document".getBytes());

        when(verificationService.getDocumentFile("doc-123"))
                .thenReturn(ResponseEntity.ok(resource));

        mockMvc.perform(get("/api/admin/documents/doc-123/file")
                        .with(jwt().authorities(List.of(
                                new SimpleGrantedAuthority("ROLE_ADMIN")
                        ))))
                .andExpect(status().isOk());

        verify(verificationService).getDocumentFile("doc-123");
    }
}
