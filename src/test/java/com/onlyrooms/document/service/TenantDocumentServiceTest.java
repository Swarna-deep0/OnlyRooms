package com.onlyrooms.document.service;

import com.onlyrooms.document.dto.TenantDocumentResponse;
import com.onlyrooms.document.entity.DocumentVerificationStatus;
import com.onlyrooms.document.entity.TenantDocument;
import com.onlyrooms.document.entity.TenantDocumentType;
import com.onlyrooms.document.repository.TenantDocumentRepository;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.springframework.core.io.Resource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TenantDocumentServiceTest {

    private static final String TENANT_ID = "tenant-1";
    private static final String LANDLORD_ID = "landlord-1";
    private static final String IDENTITY_PDF_FILENAME = "identity.pdf";

    private static final byte[] PDF_BYTES =
            "%PDF-1.7 test document".getBytes();

    private static final byte[] PNG_BYTES = {
            (byte) 0x89, 0x50, 0x4E, 0x47,
            0x0D, 0x0A, 0x1A, 0x0A,
            0x01, 0x02
    };

    private static final byte[] JPG_BYTES = {
            (byte) 0xFF, (byte) 0xD8, (byte) 0xFF,
            0x01, 0x02
    };

    @TempDir
    Path tempDirectory;

    @Mock
    private TenantDocumentRepository documentRepository;

    @Mock
    private UserRepository userRepository;

    private TenantDocumentService service;

    @BeforeEach
    void setUp() {
        service = new TenantDocumentService(
                documentRepository,
                userRepository,
                tempDirectory.toString()
        );
    }

    @Test
    void shouldUploadValidTenantPdfAndSavePendingMetadata() {
        mockUser(TENANT_ID, UserRole.TENANT);
        allowUpload(TENANT_ID, TenantDocumentType.IDENTITY);

        when(documentRepository.save(any(TenantDocument.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        TenantDocumentResponse response = service.uploadTenantDocument(
                TENANT_ID,
                TenantDocumentType.IDENTITY,
                pdfFile(IDENTITY_PDF_FILENAME, PDF_BYTES)
        );

        assertNotNull(response);
        assertEquals(TENANT_ID, response.getUserId());
        assertEquals(
                TenantDocumentType.IDENTITY,
                response.getDocumentType()
        );
        assertEquals(
                DocumentVerificationStatus.PENDING,
                response.getVerificationStatus()
        );

        verify(documentRepository).save(argThat(document ->
                document.getUserId().equals(TENANT_ID)
                        && document.getOriginalFilename().equals(IDENTITY_PDF_FILENAME)
                        && document.getContentType().equals("application/pdf")
                        && document.getFileSize() == PDF_BYTES.length
                        && document.getStoredFilename().matches(
                        "[0-9a-fA-F-]{36}\\.pdf"
                )
                        && document.getVerificationStatus()
                        == DocumentVerificationStatus.PENDING
        ));

        assertEquals(1, storedFileCount());
    }

    @Test
    void shouldUploadValidLandlordPng() {
        mockUser(LANDLORD_ID, UserRole.LANDLORD);
        allowUpload(LANDLORD_ID, TenantDocumentType.ADDRESS_PROOF);

        when(documentRepository.save(any(TenantDocument.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        TenantDocumentResponse response = service.uploadLandlordDocument(
                LANDLORD_ID,
                TenantDocumentType.ADDRESS_PROOF,
                new MockMultipartFile(
                        "file",
                        "address.png",
                        "image/png",
                        PNG_BYTES
                )
        );

        assertNotNull(response);
        assertEquals(LANDLORD_ID, response.getUserId());
        assertEquals(
                DocumentVerificationStatus.PENDING,
                response.getVerificationStatus()
        );

        assertEquals(1, storedFileCount());
    }

    @Test
    void shouldNormalizeJpegExtensionToJpg() {
        mockUser(TENANT_ID, UserRole.TENANT);
        allowUpload(TENANT_ID, TenantDocumentType.IDENTITY);

        when(documentRepository.save(any(TenantDocument.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        service.uploadTenantDocument(
                TENANT_ID,
                TenantDocumentType.IDENTITY,
                new MockMultipartFile(
                        "file",
                        "identity.jpeg",
                        "image/jpeg",
                        JPG_BYTES
                )
        );

        verify(documentRepository).save(argThat(document ->
                document.getStoredFilename().endsWith(".jpg")
                        && document.getContentType().equals("image/jpeg")
        ));
    }

    @Test
    void shouldRejectMissingUser() {
        when(userRepository.findById(TENANT_ID))
                .thenReturn(Optional.empty());

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.uploadTenantDocument(
                        TENANT_ID,
                        TenantDocumentType.IDENTITY,
                        pdfFile(IDENTITY_PDF_FILENAME, PDF_BYTES)
                )
        );

        assertEquals(HttpStatus.NOT_FOUND, exception.getStatusCode());
        verifyNoInteractions(documentRepository);
    }

    @Test
    void shouldRejectWrongRoleForTenantUpload() {
        mockUser(TENANT_ID, UserRole.LANDLORD);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.uploadTenantDocument(
                        TENANT_ID,
                        TenantDocumentType.IDENTITY,
                        pdfFile(IDENTITY_PDF_FILENAME, PDF_BYTES)
                )
        );

        assertEquals(HttpStatus.FORBIDDEN, exception.getStatusCode());
    }

    @Test
    void shouldRejectWrongRoleForLandlordUpload() {
        mockUser(LANDLORD_ID, UserRole.TENANT);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.uploadLandlordDocument(
                        LANDLORD_ID,
                        TenantDocumentType.IDENTITY,
                        pdfFile(IDENTITY_PDF_FILENAME, PDF_BYTES)
                )
        );

        assertEquals(HttpStatus.FORBIDDEN, exception.getStatusCode());
    }

    @Test
    void shouldRejectNullDocumentType() {
        mockUser(TENANT_ID, UserRole.TENANT);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.uploadTenantDocument(
                        TENANT_ID,
                        null,
                        pdfFile(IDENTITY_PDF_FILENAME, PDF_BYTES)
                )
        );

        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatusCode());
    }

    @Test
    void shouldRejectEmptyFile() {
        mockUser(TENANT_ID, UserRole.TENANT);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.uploadTenantDocument(
                        TENANT_ID,
                        TenantDocumentType.IDENTITY,
                        new MockMultipartFile(
                                "file",
                                "empty.pdf",
                                "application/pdf",
                                new byte[0]
                        )
                )
        );

        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatusCode());
    }

    @Test
    void shouldRejectFileLargerThanFiveMb() {
        mockUser(TENANT_ID, UserRole.TENANT);

        byte[] oversized = new byte[5 * 1024 * 1024 + 1];
        System.arraycopy(PDF_BYTES, 0, oversized, 0, PDF_BYTES.length);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.uploadTenantDocument(
                        TENANT_ID,
                        TenantDocumentType.IDENTITY,
                        pdfFile("large.pdf", oversized)
                )
        );

        assertEquals(HttpStatus.PAYLOAD_TOO_LARGE, exception.getStatusCode());
    }

    @Test
    void shouldRejectUnsupportedFileSignature() {
        mockUser(TENANT_ID, UserRole.TENANT);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.uploadTenantDocument(
                        TENANT_ID,
                        TenantDocumentType.IDENTITY,
                        pdfFile(IDENTITY_PDF_FILENAME, "not a PDF".getBytes())
                )
        );

        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatusCode());
    }

    @Test
    void shouldRejectMismatchedFileExtension() {
        mockUser(TENANT_ID, UserRole.TENANT);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.uploadTenantDocument(
                        TENANT_ID,
                        TenantDocumentType.IDENTITY,
                        pdfFile("identity.png", PDF_BYTES)
                )
        );

        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatusCode());
    }

    @Test
    void shouldRejectMismatchedMimeType() {
        mockUser(TENANT_ID, UserRole.TENANT);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.uploadTenantDocument(
                        TENANT_ID,
                        TenantDocumentType.IDENTITY,
                        new MockMultipartFile(
                                "file",
                                IDENTITY_PDF_FILENAME,
                                "image/png",
                                PDF_BYTES
                        )
                )
        );

        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatusCode());
    }

    @Test
    void shouldRejectDuplicatePendingOrVerifiedDocument() {
        mockUser(TENANT_ID, UserRole.TENANT);

        when(documentRepository
                .existsByUserIdAndDocumentTypeAndVerificationStatusIn(
                        eq(TENANT_ID),
                        eq(TenantDocumentType.IDENTITY),
                        anyList()
                )).thenReturn(true);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.uploadTenantDocument(
                        TENANT_ID,
                        TenantDocumentType.IDENTITY,
                        pdfFile(IDENTITY_PDF_FILENAME, PDF_BYTES)
                )
        );

        assertEquals(HttpStatus.CONFLICT, exception.getStatusCode());
        assertEquals(0, storedFileCount());
        verify(documentRepository, never()).save(any());
    }

    @Test
    void shouldAllowUploadWhenRejectedDocumentDoesNotBlockResubmission() {
        mockUser(TENANT_ID, UserRole.TENANT);
        allowUpload(TENANT_ID, TenantDocumentType.IDENTITY);

        when(documentRepository.save(any(TenantDocument.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        TenantDocumentResponse response = service.uploadTenantDocument(
                TENANT_ID,
                TenantDocumentType.IDENTITY,
                pdfFile(IDENTITY_PDF_FILENAME, PDF_BYTES)
        );

        assertNotNull(response);

        verify(documentRepository)
                .existsByUserIdAndDocumentTypeAndVerificationStatusIn(
                        eq(TENANT_ID),
                        eq(TenantDocumentType.IDENTITY),
                        argThat(statuses ->
                                statuses.contains(DocumentVerificationStatus.PENDING)
                                        && statuses.contains(
                                        DocumentVerificationStatus.VERIFIED
                                )
                                        && !statuses.contains(
                                        DocumentVerificationStatus.REJECTED
                                )
                        )
                );
    }

    @Test
    void shouldDeleteStoredFileWhenMetadataSaveFails() {
        mockUser(TENANT_ID, UserRole.TENANT);
        allowUpload(TENANT_ID, TenantDocumentType.IDENTITY);

        when(documentRepository.save(any(TenantDocument.class)))
                .thenThrow(new DataAccessResourceFailureException("database unavailable"));

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.uploadTenantDocument(
                        TENANT_ID,
                        TenantDocumentType.IDENTITY,
                        pdfFile(IDENTITY_PDF_FILENAME, PDF_BYTES)
                )
        );

        assertEquals(
                HttpStatus.INTERNAL_SERVER_ERROR,
                exception.getStatusCode()
        );
        assertEquals(0, storedFileCount());
    }

    @Test
    void shouldReturnTenantDocumentListForTenant() {
        mockUser(TENANT_ID, UserRole.TENANT);

        when(documentRepository.findByUserIdOrderBySubmittedAtDesc(TENANT_ID))
                .thenReturn(List.of());

        List<TenantDocumentResponse> responses =
                service.getMyDocuments(TENANT_ID);

        assertNotNull(responses);
        assertTrue(responses.isEmpty());
    }

    @Test
    void shouldRejectLandlordWhenRequestingTenantDocumentList() {
        mockUser(LANDLORD_ID, UserRole.LANDLORD);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.getMyDocuments(LANDLORD_ID)
        );

        assertEquals(HttpStatus.FORBIDDEN, exception.getStatusCode());
    }

    @Test
    void shouldReturnLandlordDocumentListForLandlord() {
        mockUser(LANDLORD_ID, UserRole.LANDLORD);

        when(documentRepository.findByUserIdOrderBySubmittedAtDesc(LANDLORD_ID))
                .thenReturn(List.of());

        List<TenantDocumentResponse> responses =
                service.getMyLandlordDocuments(LANDLORD_ID);

        assertNotNull(responses);
        assertTrue(responses.isEmpty());
    }

    @Test
    void shouldRejectTenantWhenRequestingLandlordDocumentList() {
        mockUser(TENANT_ID, UserRole.TENANT);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.getMyLandlordDocuments(TENANT_ID)
        );

        assertEquals(HttpStatus.FORBIDDEN, exception.getStatusCode());
    }

    @Test
    void shouldDownloadOwnedTenantDocument() throws Exception {
        mockUser(TENANT_ID, UserRole.TENANT);

        Path storedFile = tempDirectory.resolve("stored.pdf");
        Files.write(storedFile, PDF_BYTES);

        TenantDocument document = document("stored.pdf");

        when(documentRepository.findByIdAndUserId("document-1", TENANT_ID))
                .thenReturn(Optional.of(document));

        ResponseEntity<Resource> response =
                service.getDocumentFile(TENANT_ID, "document-1");

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertNotNull(response.getBody());
        assertTrue(response.getBody().exists());
    }

    @Test
    void shouldRejectDownloadByAnotherUser() {
        mockUser(TENANT_ID, UserRole.TENANT);

        when(documentRepository.findByIdAndUserId("document-1", TENANT_ID))
                .thenReturn(Optional.empty());

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.getDocumentFile(TENANT_ID, "document-1")
        );

        assertEquals(HttpStatus.NOT_FOUND, exception.getStatusCode());
    }

    @Test
    void shouldReturnNotFoundWhenStoredFileIsMissing() {
        mockUser(TENANT_ID, UserRole.TENANT);

        TenantDocument document = document("missing.pdf");

        when(documentRepository.findByIdAndUserId("document-1", TENANT_ID))
                .thenReturn(Optional.of(document));

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.getDocumentFile(TENANT_ID, "document-1")
        );

        assertEquals(HttpStatus.NOT_FOUND, exception.getStatusCode());
    }

    @Test
    void shouldRejectStoredPathOutsideUploadDirectory() {
        mockUser(TENANT_ID, UserRole.TENANT);

        TenantDocument document = document("../outside.pdf");

        when(documentRepository.findByIdAndUserId("document-1", TENANT_ID))
                .thenReturn(Optional.of(document));

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.getDocumentFile(TENANT_ID, "document-1")
        );

        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatusCode());
    }

    private void mockUser(String userId, UserRole role) {
        User user = new User();
        user.setId(userId);
        user.setRole(role);

        when(userRepository.findById(userId))
                .thenReturn(Optional.of(user));
    }

    private void allowUpload(
            String userId,
            TenantDocumentType documentType) {

        when(documentRepository
                .existsByUserIdAndDocumentTypeAndVerificationStatusIn(
                        userId,
                        documentType,
                        List.of(
                                DocumentVerificationStatus.PENDING,
                                DocumentVerificationStatus.VERIFIED
                        )
                )).thenReturn(false);
    }

    private MockMultipartFile pdfFile(String filename, byte[] bytes) {
        return new MockMultipartFile(
                "file",
                filename,
                "application/pdf",
                bytes
        );
    }

    private TenantDocument document(String storedFilename) {
        TenantDocument document = new TenantDocument(
                TENANT_ID,
                TenantDocumentType.IDENTITY,
                IDENTITY_PDF_FILENAME,
                storedFilename,
                "application/pdf",
                PDF_BYTES.length
        );

        document.setId("document-1");
        return document;
    }

    private long storedFileCount() {
        if (!Files.exists(tempDirectory)) {
            return 0;
        }

        try (var files = Files.list(tempDirectory)) {
            return files.count();
        } catch (Exception exception) {
            throw new AssertionError(
                    "Unable to inspect temporary upload directory",
                    exception
            );
        }
    }
}