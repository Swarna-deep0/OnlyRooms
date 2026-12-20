
package com.onlyrooms.admin.service;

import com.onlyrooms.document.dto.DocumentReviewRequest;
import com.onlyrooms.document.dto.TenantDocumentResponse;
import com.onlyrooms.document.entity.DocumentVerificationStatus;
import com.onlyrooms.document.entity.TenantDocument;
import com.onlyrooms.document.entity.TenantDocumentType;
import com.onlyrooms.document.repository.TenantDocumentRepository;
import com.onlyrooms.landlord.repository.LandlordProfileRepository;
import com.onlyrooms.landlord.service.LandlordProfileWriter;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AdminVerificationServiceTest {

    @Mock
    private TenantDocumentRepository documentRepository;

    @Mock
    private LandlordProfileRepository landlordProfileRepository;

    @Mock
    private LandlordProfileWriter profileWriter;

    @TempDir
    Path tempDir;

    private AdminVerificationService createService() {
        return new AdminVerificationService(
                documentRepository,
                landlordProfileRepository,
                tempDir.toString(),
                profileWriter
        );
    }

    private TenantDocument createDocument(String id) {
        TenantDocument document = new TenantDocument(
                "tenant-1",
                TenantDocumentType.IDENTITY,
                "identity.pdf",
                "stored-identity.pdf",
                "application/pdf",
                1024L
        );

        document.setId(id);
        document.setVerificationStatus(DocumentVerificationStatus.PENDING);
        document.setSubmittedAt(LocalDateTime.now());

        return document;
    }

    private ResponseStatusException expectStatus(
            HttpStatus expectedStatus,
            Runnable action
    ) {
        ResponseStatusException exception =
                assertThrows(ResponseStatusException.class, action::run);

        assertEquals(expectedStatus, exception.getStatusCode());

        return exception;
    }

    @Test
    void getPendingDocumentsReturnsRepositoryOrder() {
        TenantDocument first = createDocument("doc-1");
        TenantDocument second = createDocument("doc-2");

        when(documentRepository.findByVerificationStatusOrderBySubmittedAtAsc(
                DocumentVerificationStatus.PENDING
        )).thenReturn(List.of(first, second));

        List<TenantDocumentResponse> result =
                createService().getPendingDocuments();

        assertEquals(2, result.size());
        assertEquals("doc-1", result.get(0).getId());
        assertEquals("doc-2", result.get(1).getId());
        assertEquals(
                DocumentVerificationStatus.PENDING,
                result.get(0).getVerificationStatus()
        );
    }

    @Test
    void approvePendingDocumentUpdatesReviewMetadata() {
        TenantDocument document = createDocument("doc-1");
        document.setRejectionReason("Previous rejection");

        when(documentRepository.findById("doc-1"))
                .thenReturn(Optional.of(document));

        when(documentRepository.save(document))
                .thenReturn(document);

        when(landlordProfileRepository.findByUserId("tenant-1"))
                .thenReturn(Optional.empty());

        TenantDocumentResponse result =
                createService().approveDocument("doc-1", "admin-1");

        assertEquals(
                DocumentVerificationStatus.VERIFIED,
                document.getVerificationStatus()
        );
        assertEquals("admin-1", document.getReviewedBy());
        assertNotNull(document.getReviewedAt());
        assertNull(document.getRejectionReason());

        assertEquals(
                DocumentVerificationStatus.VERIFIED,
                result.getVerificationStatus()
        );

        verify(documentRepository).save(document);
    }

    @Test
    void rejectPendingDocumentTrimsAndStoresReason() {
        TenantDocument document = createDocument("doc-1");

        DocumentReviewRequest request = new DocumentReviewRequest();
        request.setRejectionReason("  Image is unclear  ");

        when(documentRepository.findById("doc-1"))
                .thenReturn(Optional.of(document));

        when(documentRepository.save(document))
                .thenReturn(document);

        when(landlordProfileRepository.findByUserId("tenant-1"))
                .thenReturn(Optional.empty());

        TenantDocumentResponse result =
                createService().rejectDocument(
                        "doc-1",
                        "admin-1",
                        request
                );

        assertEquals(
                DocumentVerificationStatus.REJECTED,
                document.getVerificationStatus()
        );
        assertEquals("Image is unclear", document.getRejectionReason());
        assertEquals("admin-1", document.getReviewedBy());
        assertNotNull(document.getReviewedAt());

        assertEquals(
                "Image is unclear",
                result.getRejectionReason()
        );

        verify(documentRepository).save(document);
    }

    @Test
    void rejectDocumentRejectsBlankReason() {
        TenantDocument document = createDocument("doc-1");

        DocumentReviewRequest request = new DocumentReviewRequest();
        request.setRejectionReason("   ");

        when(documentRepository.findById("doc-1"))
                .thenReturn(Optional.of(document));

        expectStatus(
                HttpStatus.BAD_REQUEST,
                () -> createService().rejectDocument(
                        "doc-1",
                        "admin-1",
                        request
                )
        );

        verify(documentRepository, never()).save(any());
    }

    @Test
    void rejectDocumentRejectsReasonShorterThanFiveCharacters() {
        TenantDocument document = createDocument("doc-1");

        DocumentReviewRequest request = new DocumentReviewRequest();
        request.setRejectionReason("Bad");

        when(documentRepository.findById("doc-1"))
                .thenReturn(Optional.of(document));

        expectStatus(
                HttpStatus.BAD_REQUEST,
                () -> createService().rejectDocument(
                        "doc-1",
                        "admin-1",
                        request
                )
        );

        verify(documentRepository, never()).save(any());
    }

    @Test
    void rejectDocumentRejectsReasonLongerThanFiveHundredCharacters() {
        TenantDocument document = createDocument("doc-1");

        DocumentReviewRequest request = new DocumentReviewRequest();
        request.setRejectionReason("x".repeat(501));

        when(documentRepository.findById("doc-1"))
                .thenReturn(Optional.of(document));

        expectStatus(
                HttpStatus.BAD_REQUEST,
                () -> createService().rejectDocument(
                        "doc-1",
                        "admin-1",
                        request
                )
        );

        verify(documentRepository, never()).save(any());
    }

    @Test
    void alreadyReviewedDocumentCannotBeApprovedAgain() {
        TenantDocument document = createDocument("doc-1");
        document.setVerificationStatus(DocumentVerificationStatus.VERIFIED);

        when(documentRepository.findById("doc-1"))
                .thenReturn(Optional.of(document));

        expectStatus(
                HttpStatus.CONFLICT,
                () -> createService().approveDocument("doc-1", "admin-1")
        );

        verify(documentRepository, never()).save(any());
    }

    @Test
    void nonexistentDocumentReturnsNotFound() {
        when(documentRepository.findById("missing"))
                .thenReturn(Optional.empty());

        expectStatus(
                HttpStatus.NOT_FOUND,
                () -> createService().approveDocument("missing", "admin-1")
        );

        verify(documentRepository, never()).save(any());
    }

    @Test
    void documentDownloadReturnsNotFoundWhenFileDoesNotExist() {
        TenantDocument document = createDocument("doc-1");

        when(documentRepository.findById("doc-1"))
                .thenReturn(Optional.of(document));

        expectStatus(
                HttpStatus.NOT_FOUND,
                () -> createService().getDocumentFile("doc-1")
        );
    }

    @Test
    void documentDownloadRejectsPathOutsideUploadDirectory() {
        TenantDocument document = createDocument("doc-1");
        document.setStoredFilename("../outside.pdf");

        when(documentRepository.findById("doc-1"))
                .thenReturn(Optional.of(document));

        expectStatus(
                HttpStatus.BAD_REQUEST,
                () -> createService().getDocumentFile("doc-1")
        );
    }
}
