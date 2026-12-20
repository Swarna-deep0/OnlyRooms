
package com.onlyrooms.admin.service;

import com.onlyrooms.admin.service.AdminVerificationService;
import com.onlyrooms.document.dto.DocumentReviewRequest;
import com.onlyrooms.document.dto.TenantDocumentResponse;
import com.onlyrooms.document.entity.DocumentVerificationStatus;
import com.onlyrooms.document.entity.TenantDocument;
import com.onlyrooms.document.entity.TenantDocumentType;
import com.onlyrooms.document.repository.TenantDocumentRepository;
import com.onlyrooms.landlord.entity.LandlordProfile;
import com.onlyrooms.landlord.entity.HostApplication;
import com.onlyrooms.landlord.entity.HostApplicationStatus;
import com.onlyrooms.landlord.entity.LandlordVerificationStatus;
import com.onlyrooms.landlord.repository.LandlordProfileRepository;
import com.onlyrooms.landlord.service.LandlordProfileWriter;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AdminVerificationServiceLandlordSyncTest {

    private static final String LANDLORD_ID = "landlord-1";
    private static final String ADMIN_ID = "admin-1";

    @Mock
    private TenantDocumentRepository documentRepository;

    @Mock
    private LandlordProfileRepository landlordProfileRepository;

    @Mock
    private LandlordProfileWriter profileWriter;

    private AdminVerificationService verificationService;

    private LandlordProfile landlordProfile;

    @BeforeEach
    void setUp() {
        verificationService = new AdminVerificationService(
                documentRepository,
                landlordProfileRepository,
                "./test-uploads",
                profileWriter
        );

        landlordProfile = new LandlordProfile(
                LANDLORD_ID,
                "INDIVIDUAL"
        );

        when(landlordProfileRepository.findByUserId(LANDLORD_ID))
                .thenReturn(Optional.of(landlordProfile));

        when(documentRepository.save(any(TenantDocument.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void shouldRemainPendingWhenOnlyIdentityDocumentIsVerified() {
        TenantDocument identity = document(
                "identity-1",
                TenantDocumentType.IDENTITY,
                DocumentVerificationStatus.PENDING,
                LocalDateTime.of(2026, 1, 1, 10, 0)
        );

        approveAndSynchronize(identity, List.of(identity));

        assertEquals(
                LandlordVerificationStatus.PENDING,
                landlordProfile.getVerificationStatus()
        );

        verify(profileWriter).synchronizeDocumentVerification(landlordProfile);
    }

    @Test
    void shouldRemainPendingWhenOnlyAddressDocumentIsVerified() {
        TenantDocument address = document(
                "address-1",
                TenantDocumentType.ADDRESS_PROOF,
                DocumentVerificationStatus.PENDING,
                LocalDateTime.of(2026, 1, 1, 10, 0)
        );

        approveAndSynchronize(address, List.of(address));

        assertEquals(
                LandlordVerificationStatus.PENDING,
                landlordProfile.getVerificationStatus()
        );

        verify(profileWriter).synchronizeDocumentVerification(landlordProfile);
    }

    @Test
    void shouldBecomeVerifiedWhenBothLatestDocumentsAreVerified() {
        TenantDocument identity = document(
                "identity-1",
                TenantDocumentType.IDENTITY,
                DocumentVerificationStatus.PENDING,
                LocalDateTime.of(2026, 1, 1, 10, 0)
        );

        TenantDocument address = document(
                "address-1",
                TenantDocumentType.ADDRESS_PROOF,
                DocumentVerificationStatus.VERIFIED,
                LocalDateTime.of(2026, 1, 2, 10, 0)
        );

        approveAndSynchronize(
                identity,
                List.of(address, identity)
        );

        assertEquals(
                LandlordVerificationStatus.VERIFIED,
                landlordProfile.getVerificationStatus()
        );

        verify(profileWriter).synchronizeDocumentVerification(landlordProfile);
    }

    @Test
    void shouldBecomeRejectedWhenLatestIdentityDocumentIsRejected() {
        TenantDocument identity = document(
                "identity-1",
                TenantDocumentType.IDENTITY,
                DocumentVerificationStatus.PENDING,
                LocalDateTime.of(2026, 1, 1, 10, 0)
        );

        TenantDocument address = document(
                "address-1",
                TenantDocumentType.ADDRESS_PROOF,
                DocumentVerificationStatus.VERIFIED,
                LocalDateTime.of(2026, 1, 2, 10, 0)
        );

        DocumentReviewRequest request = new DocumentReviewRequest();
        request.setRejectionReason("Document is not valid");

        when(documentRepository.findById("identity-1"))
                .thenReturn(Optional.of(identity));

        when(documentRepository.findByUserIdOrderBySubmittedAtDesc(LANDLORD_ID))
                .thenAnswer(invocation -> List.of(address, identity));

        TenantDocumentResponse response =
                verificationService.rejectDocument(
                        "identity-1",
                        ADMIN_ID,
                        request
                );

        assertEquals(
                DocumentVerificationStatus.REJECTED,
                response.getVerificationStatus()
        );

        assertEquals(
                LandlordVerificationStatus.REJECTED,
                landlordProfile.getVerificationStatus()
        );

        assertEquals(
                "Document is not valid",
                identity.getRejectionReason()
        );

        verify(profileWriter).synchronizeDocumentVerification(landlordProfile);
    }

    @Test
    void shouldRemainPendingWhenNoDocumentsExist() {
        when(documentRepository.findByUserIdOrderBySubmittedAtDesc(LANDLORD_ID))
                .thenReturn(List.of());

        // Trigger synchronization through a reviewed document.
        TenantDocument identity = document(
                "identity-1",
                TenantDocumentType.IDENTITY,
                DocumentVerificationStatus.PENDING,
                LocalDateTime.of(2026, 1, 1, 10, 0)
        );

        when(documentRepository.findById("identity-1"))
                .thenReturn(Optional.of(identity));

        verificationService.approveDocument("identity-1", ADMIN_ID);

        assertEquals(
                LandlordVerificationStatus.PENDING,
                landlordProfile.getVerificationStatus()
        );

        verify(profileWriter).synchronizeDocumentVerification(landlordProfile);
    }

    @Test
    void shouldRemainPendingWhenNewerPendingDocumentSupersedesOlderVerifiedDocument() {
        TenantDocument address = document(
                "address-1",
                TenantDocumentType.ADDRESS_PROOF,
                DocumentVerificationStatus.PENDING,
                LocalDateTime.of(2026, 1, 3, 10, 0)
        );

        TenantDocument olderVerifiedIdentity = document(
                "identity-old",
                TenantDocumentType.IDENTITY,
                DocumentVerificationStatus.VERIFIED,
                LocalDateTime.of(2026, 1, 1, 10, 0)
        );

        TenantDocument newerPendingIdentity = document(
                "identity-new",
                TenantDocumentType.IDENTITY,
                DocumentVerificationStatus.PENDING,
                LocalDateTime.of(2026, 1, 2, 10, 0)
        );

        approveAndSynchronize(
                address,
                List.of(
                        address,
                        newerPendingIdentity,
                        olderVerifiedIdentity
                )
        );

        assertEquals(
                LandlordVerificationStatus.PENDING,
                landlordProfile.getVerificationStatus()
        );

        verify(profileWriter).synchronizeDocumentVerification(landlordProfile);
    }

    private void approveAndSynchronize(
            TenantDocument document,
            List<TenantDocument> currentDocuments) {

        when(documentRepository.findById(document.getId()))
                .thenReturn(Optional.of(document));

        when(documentRepository.findByUserIdOrderBySubmittedAtDesc(LANDLORD_ID))
                .thenReturn(currentDocuments);

        TenantDocumentResponse response =
                verificationService.approveDocument(
                        document.getId(),
                        ADMIN_ID
                );

        assertEquals(
                DocumentVerificationStatus.VERIFIED,
                response.getVerificationStatus()
        );
    }

    @Test
    void documentDecisionDoesNotReplaceAnExplicitDemoHostReview() {
        landlordProfile.setVerificationStatus(LandlordVerificationStatus.VERIFIED);
        landlordProfile.setHostApplication(new HostApplication("application", 1,
                HostApplicationStatus.APPROVED, "Host", "HOTEL_OWNER", "Host address",
                "Kolkata", "West Bengal", "700001", LocalDateTime.now().minusDays(1),
                LocalDateTime.now(), ADMIN_ID, null, false));
        TenantDocument identity = document("identity-demo", TenantDocumentType.IDENTITY,
                DocumentVerificationStatus.PENDING, LocalDateTime.now());
        when(documentRepository.findById(identity.getId())).thenReturn(Optional.of(identity));
        DocumentReviewRequest request = new DocumentReviewRequest();
        request.setRejectionReason("Document is incomplete");
        verificationService.rejectDocument(identity.getId(), ADMIN_ID, request);
        assertEquals(DocumentVerificationStatus.REJECTED, identity.getVerificationStatus());
        assertEquals(LandlordVerificationStatus.VERIFIED, landlordProfile.getVerificationStatus());
        assertEquals(HostApplicationStatus.APPROVED, landlordProfile.getHostApplication().status());
        verifyNoInteractions(profileWriter);
        verify(documentRepository, never()).findByUserIdOrderBySubmittedAtDesc(LANDLORD_ID);
    }

    private TenantDocument document(
            String id,
            TenantDocumentType type,
            DocumentVerificationStatus status,
            LocalDateTime submittedAt) {

        TenantDocument document = new TenantDocument(
                LANDLORD_ID,
                type,
                "test-document.pdf",
                id + ".pdf",
                "application/pdf",
                1024L
        );

        document.setId(id);
        document.setVerificationStatus(status);
        document.setSubmittedAt(submittedAt);

        return document;
    }
}
