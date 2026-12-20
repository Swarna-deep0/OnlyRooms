package com.onlyrooms.admin.service;

import com.onlyrooms.property.service.PropertyAtomicWriter;
import org.springframework.data.mongodb.core.query.Update;
import com.onlyrooms.admin.dto.PropertyReviewRequest;
import com.onlyrooms.property.dto.PropertyResponse;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertyType;
import com.onlyrooms.property.entity.PropertyVerificationStatus;
import com.onlyrooms.property.repository.PropertyRepository;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import com.onlyrooms.admin.dto.PropertySuspensionRequest;
import com.onlyrooms.property.entity.PropertyAvailabilityStatus;
import com.onlyrooms.property.entity.PropertyStatus;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AdminPropertyVerificationServiceTest {

    @Mock
    private PropertyRepository propertyRepository;

    @Mock
    private PropertyAtomicWriter atomicWriter;

    @Mock
    private AdminAuditLogService auditLogService;

    @InjectMocks
    private AdminPropertyVerificationService verificationService;

    private Property pendingProperty() {
        Property property = new Property(
                "landlord-1",
                "Test Hotel",
                PropertyType.HOTEL
        );
        property.setId("property-1");
        property.setVerificationStatus(PropertyVerificationStatus.PENDING);
        return property;
    }

    private void stubBeginApproval(String operationId) {
        when(auditLogService.begin(
                eq("admin-1"),
                eq("PROPERTY_APPROVAL"),
                eq("property-1"),
                eq("Test Hotel"),
                eq("landlord-1"),
                isNull(),
                isNull(),
                anyString()
        )).thenReturn(operationId);
    }

    private void verifyBeginApproval() {
        verify(auditLogService).begin(
                eq("admin-1"),
                eq("PROPERTY_APPROVAL"),
                eq("property-1"),
                eq("Test Hotel"),
                eq("landlord-1"),
                isNull(),
                isNull(),
                anyString()
        );
    }

    private void verifyNeverCompletedAudit() {
        verify(auditLogService, never()).complete(
                anyString(),
                anyString(),
                anyString(),
                anyString(),
                anyString(),
                anyString(),
                any(),
                any(),
                anyString()
        );
    }

    @Test
    void shouldApprovePendingProperty() {
        Property property = pendingProperty();

        when(propertyRepository.findById("property-1"))
                .thenReturn(Optional.of(property));
        when(atomicWriter.update(any(Property.class), any(Update.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        stubBeginApproval("operation-1");

        verificationService.approveProperty("property-1", "admin-1");

        assertEquals(
                PropertyVerificationStatus.VERIFIED,
                property.getVerificationStatus()
        );
        assertEquals("admin-1", property.getReviewedBy());
        assertNotNull(property.getReviewedAt());
        assertTrue(property.isLocationVerified());
        assertTrue(property.isLocationLocked());

        verify(atomicWriter).update(
                eq(property),
                argThat(update -> update.getUpdateObject().equals(
                        new Update()
                        .set("verificationStatus", property.getVerificationStatus())
                        .set("locationVerified", property.isLocationVerified())
                        .set("locationLocked", property.isLocationLocked())
                        .set("reviewedAt", property.getReviewedAt())
                        .set("reviewedBy", property.getReviewedBy())
                        .set("rejectionReason", property.getRejectionReason())
                        .set("updatedAt", property.getUpdatedAt())
                                .getUpdateObject()))
        );

        verify(propertyRepository, never())
                .save(any(Property.class));
        verifyBeginApproval();
        verify(auditLogService).complete(
                eq("operation-1"),
                eq("admin-1"),
                eq("PROPERTY_APPROVAL"),
                eq("property-1"),
                eq("Test Hotel"),
                eq("landlord-1"),
                isNull(),
                isNull(),
                anyString()
        );
    }

    @Test
    void shouldReturnOnlyVerifiedNonArchivedHostedProperties() {
        Property hosted = new Property(
                "landlord-1", "Hosted Hotel", PropertyType.HOTEL
        );
        hosted.setId("hosted-1");
        hosted.setVerificationStatus(PropertyVerificationStatus.VERIFIED);

        Property archived = new Property(
                "landlord-2", "Archived Hotel", PropertyType.HOTEL
        );
        archived.setId("archived-1");
        archived.setVerificationStatus(PropertyVerificationStatus.VERIFIED);
        archived.setArchived(true);

        when(propertyRepository
                .findAdminHostedProperties())
                .thenReturn(List.of(hosted));

        List<PropertyResponse> result = verificationService.getHostedProperties();

        assertEquals(1, result.size());
        assertEquals("hosted-1", result.getFirst().getId());
        assertEquals(
                "VERIFIED",
                result.getFirst().getVerificationStatus().name()
        );

        verify(propertyRepository)
                .findAdminHostedProperties();
    }

    @Test
    void shouldPreventReviewingAlreadyVerifiedProperty() {
        Property property = pendingProperty();
        property.setVerificationStatus(PropertyVerificationStatus.VERIFIED);

        when(propertyRepository.findById("property-1"))
                .thenReturn(Optional.of(property));

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> verificationService.approveProperty("property-1", "admin-1")
        );

        assertEquals(HttpStatus.CONFLICT, exception.getStatusCode());
        verify(propertyRepository, never()).save(any(Property.class));

        verify(atomicWriter, never())
                .update(any(Property.class), any(Update.class));
        verifyNoInteractions(auditLogService);
    }

    @Test
    void shouldPreventReviewingArchivedProperty() {
        Property property = pendingProperty();
        property.setArchived(true);

        when(propertyRepository.findById("property-1"))
                .thenReturn(Optional.of(property));

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> verificationService.approveProperty("property-1", "admin-1")
        );

        assertEquals(HttpStatus.CONFLICT, exception.getStatusCode());
        verify(propertyRepository, never()).save(any(Property.class));

        verify(atomicWriter, never())
                .update(any(Property.class), any(Update.class));
        verifyNoInteractions(auditLogService);
    }

    @Test
    void shouldRejectPendingPropertyAndRecordAuditHistory() {
        Property property = pendingProperty();
        String rejectionReason = "Address details are incorrect";

        PropertyReviewRequest request = new PropertyReviewRequest();
        request.setRejectionReason(rejectionReason);

        when(propertyRepository.findById("property-1"))
                .thenReturn(Optional.of(property));
        when(auditLogService.begin(
                eq("admin-1"),
                eq("PROPERTY_REJECTION"),
                eq("property-1"),
                eq("Test Hotel"),
                eq("landlord-1"),
                isNull(),
                eq(rejectionReason),
                anyString()
        )).thenReturn("operation-reject-1");
        when(atomicWriter.update(any(Property.class), any(Update.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        verificationService.rejectProperty("property-1", "admin-1", request);

        assertEquals(
                PropertyVerificationStatus.REJECTED,
                property.getVerificationStatus()
        );
        assertEquals("admin-1", property.getReviewedBy());
        assertEquals(rejectionReason, property.getRejectionReason());

        verify(atomicWriter).update(
                eq(property),
                argThat(update -> update.getUpdateObject().equals(
                        new Update()
                        .set("verificationStatus", property.getVerificationStatus())
                        .set("reviewedAt", property.getReviewedAt())
                        .set("reviewedBy", property.getReviewedBy())
                        .set("rejectionReason", property.getRejectionReason())
                        .set("updatedAt", property.getUpdatedAt())
                                .getUpdateObject()))
        );

        verify(propertyRepository, never())
                .save(any(Property.class));
        verify(auditLogService).begin(
                eq("admin-1"),
                eq("PROPERTY_REJECTION"),
                eq("property-1"),
                eq("Test Hotel"),
                eq("landlord-1"),
                isNull(),
                eq(rejectionReason),
                anyString()
        );
        verify(auditLogService).complete(
                eq("operation-reject-1"),
                eq("admin-1"),
                eq("PROPERTY_REJECTION"),
                eq("property-1"),
                eq("Test Hotel"),
                eq("landlord-1"),
                isNull(),
                eq(rejectionReason),
                anyString()
        );
    }

    @Test
    void shouldRecordFailedAuditOutcomeWhenPropertySaveFails() {
        Property property = pendingProperty();
        RuntimeException saveFailure =
                new RuntimeException("Simulated database save failure");

        when(propertyRepository.findById("property-1"))
                .thenReturn(Optional.of(property));
        stubBeginApproval("operation-failed-1");
        when(atomicWriter.update(any(Property.class), any(Update.class)))
                .thenThrow(saveFailure);

        RuntimeException exception = assertThrows(
                RuntimeException.class,
                () -> verificationService.approveProperty("property-1", "admin-1")
        );

        assertSame(saveFailure, exception);
        verify(auditLogService).fail(
                eq("operation-failed-1"),
                eq("admin-1"),
                eq("PROPERTY_APPROVAL"),
                eq("property-1"),
                eq("Test Hotel"),
                eq("landlord-1"),
                isNull(),
                isNull(),
                anyString()
        );
        verifyNeverCompletedAudit();
    }

    @Test
    void shouldNotSavePropertyWhenInitialAuditWriteFails() {
        Property property = pendingProperty();
        RuntimeException auditFailure =
                new RuntimeException("Audit storage unavailable");

        when(propertyRepository.findById("property-1"))
                .thenReturn(Optional.of(property));
        when(auditLogService.begin(
                eq("admin-1"),
                eq("PROPERTY_APPROVAL"),
                eq("property-1"),
                eq("Test Hotel"),
                eq("landlord-1"),
                isNull(),
                isNull(),
                anyString()
        )).thenThrow(auditFailure);

        RuntimeException exception = assertThrows(
                RuntimeException.class,
                () -> verificationService.approveProperty("property-1", "admin-1")
        );

        assertSame(auditFailure, exception);
        verify(propertyRepository, never()).save(any(Property.class));

        verify(atomicWriter, never())
                .update(any(Property.class), any(Update.class));
        verifyNeverCompletedAudit();
    }


    @Test
    void shouldSuspendOnlyTheRequestedPropertyAndRecordAudit() {
        Property property = pendingProperty();

        Property anotherProperty = new Property(
                "landlord-1", "Another Hotel", PropertyType.HOTEL
        );
        anotherProperty.setId("property-2");

        PropertySuspensionRequest request = new PropertySuspensionRequest();
        request.setReason("Repeated customer complaints");

        when(propertyRepository.findById("property-1"))
                .thenReturn(Optional.of(property));
        when(auditLogService.begin(
                eq("admin-1"),
                eq("PROPERTY_SUSPENSION"),
                eq("property-1"),
                eq("Test Hotel"),
                eq("landlord-1"),
                isNull(),
                eq("Repeated customer complaints"),
                anyString()
        )).thenReturn("operation-suspend-1");
        when(atomicWriter.update(any(Property.class), any(Update.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        verificationService.suspendProperty(
                "property-1", "admin-1", request
        );

        assertTrue(property.isAdminSuspended());
        assertEquals("admin-1", property.getAdminSuspendedBy());
        assertEquals(
                "Repeated customer complaints",
                property.getAdminSuspensionReason()
        );
        assertNotNull(property.getAdminSuspendedAt());

        assertFalse(anotherProperty.isAdminSuspended());

        verify(atomicWriter).update(
                eq(property),
                argThat(update -> update.getUpdateObject().equals(
                        new Update()
                        .set("adminSuspended", property.isAdminSuspended())
                        .set("adminSuspendedAt", property.getAdminSuspendedAt())
                        .set("adminSuspendedBy", property.getAdminSuspendedBy())
                        .set("adminSuspensionReason", property.getAdminSuspensionReason())
                        .set("updatedAt", property.getUpdatedAt())
                                .getUpdateObject()))
        );

        verify(propertyRepository, never())
                .save(any(Property.class));
        verify(auditLogService).complete(
                eq("operation-suspend-1"),
                eq("admin-1"),
                eq("PROPERTY_SUSPENSION"),
                eq("property-1"),
                eq("Test Hotel"),
                eq("landlord-1"),
                isNull(),
                eq("Repeated customer complaints"),
                anyString()
        );
    }

    @Test
    void shouldRejectSuspensionWhenReasonIsMissingOrTooShort() {
        Property property = pendingProperty();

        when(propertyRepository.findById("property-1"))
                .thenReturn(Optional.of(property));

        PropertySuspensionRequest missingReason = new PropertySuspensionRequest();

        ResponseStatusException missingException = assertThrows(
                ResponseStatusException.class,
                () -> verificationService.suspendProperty(
                        "property-1", "admin-1", missingReason
                )
        );

        assertEquals(HttpStatus.BAD_REQUEST, missingException.getStatusCode());

        PropertySuspensionRequest shortReason = new PropertySuspensionRequest();
        shortReason.setReason("bad");

        ResponseStatusException shortException = assertThrows(
                ResponseStatusException.class,
                () -> verificationService.suspendProperty(
                        "property-1", "admin-1", shortReason
                )
        );

        assertEquals(HttpStatus.BAD_REQUEST, shortException.getStatusCode());

        verify(propertyRepository, never()).save(any(Property.class));

        verify(atomicWriter, never())
                .update(any(Property.class), any(Update.class));
        verifyNoInteractions(auditLogService);
    }

    @Test
    void shouldRejectRepeatedSuspensionWithConflict() {
        Property property = pendingProperty();
        property.setAdminSuspended(true);

        when(propertyRepository.findById("property-1"))
                .thenReturn(Optional.of(property));

        PropertySuspensionRequest request = new PropertySuspensionRequest();
        request.setReason("Repeated customer complaints");

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> verificationService.suspendProperty(
                        "property-1", "admin-1", request
                )
        );

        assertEquals(HttpStatus.CONFLICT, exception.getStatusCode());
        verify(propertyRepository, never()).save(any(Property.class));

        verify(atomicWriter, never())
                .update(any(Property.class), any(Update.class));
        verifyNoInteractions(auditLogService);
    }

    @Test
    void shouldRejectSuspensionOfArchivedProperty() {
        Property property = pendingProperty();
        property.setArchived(true);

        when(propertyRepository.findById("property-1"))
                .thenReturn(Optional.of(property));

        PropertySuspensionRequest request = new PropertySuspensionRequest();
        request.setReason("Repeated customer complaints");

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> verificationService.suspendProperty(
                        "property-1", "admin-1", request
                )
        );

        assertEquals(HttpStatus.CONFLICT, exception.getStatusCode());
        verify(propertyRepository, never()).save(any(Property.class));

        verify(atomicWriter, never())
                .update(any(Property.class), any(Update.class));
        verifyNoInteractions(auditLogService);
    }

    @Test
    void shouldRestoreArchivedPropertyWithoutChangingOtherBusinessFields() {
        Property property = pendingProperty();

        property.setAdminSuspended(true);
        property.setAdminSuspendedAt(java.time.LocalDateTime.now());
        property.setAdminSuspendedBy("admin-1");
        property.setAdminSuspensionReason("Previous complaint");

        property.setArchived(true);
        java.time.LocalDateTime archivedAt =
                java.time.LocalDateTime.now().minusDays(2);
        property.setArchivedAt(archivedAt);

        property.setVerificationStatus(PropertyVerificationStatus.REJECTED);
        property.setStatus(PropertyStatus.INACTIVE);
        property.setAvailabilityStatus(PropertyAvailabilityStatus.OCCUPIED);
        property.setHourlyStayAvailable(true);
        property.setDailyStayAvailable(false);

        when(propertyRepository.findById("property-1"))
                .thenReturn(Optional.of(property));
        when(auditLogService.begin(
                eq("admin-1"),
                eq("PROPERTY_RESTORATION"),
                eq("property-1"),
                eq("Test Hotel"),
                eq("landlord-1"),
                isNull(),
                isNull(),
                anyString()
        )).thenReturn("operation-restore-1");
        when(atomicWriter.update(any(Property.class), any(Update.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        verificationService.restoreProperty("property-1", "admin-1");

        assertFalse(property.isAdminSuspended());
        assertNull(property.getAdminSuspendedAt());
        assertNull(property.getAdminSuspendedBy());
        assertNull(property.getAdminSuspensionReason());

        assertTrue(property.isArchived());
        assertEquals(archivedAt, property.getArchivedAt());
        assertEquals(
                PropertyVerificationStatus.REJECTED,
                property.getVerificationStatus()
        );
        assertEquals(PropertyStatus.INACTIVE, property.getStatus());
        assertEquals(
                PropertyAvailabilityStatus.OCCUPIED,
                property.getAvailabilityStatus()
        );
        assertTrue(property.isHourlyStayAvailable());
        assertFalse(property.isDailyStayAvailable());

        verify(atomicWriter).update(
                eq(property),
                argThat(update -> update.getUpdateObject().equals(
                        new Update()
                        .set("adminSuspended", property.isAdminSuspended())
                        .set("adminSuspendedAt", property.getAdminSuspendedAt())
                        .set("adminSuspendedBy", property.getAdminSuspendedBy())
                        .set("adminSuspensionReason", property.getAdminSuspensionReason())
                        .set("updatedAt", property.getUpdatedAt())
                                .getUpdateObject()))
        );

        verify(propertyRepository, never())
                .save(any(Property.class));
        verify(auditLogService).complete(
                eq("operation-restore-1"),
                eq("admin-1"),
                eq("PROPERTY_RESTORATION"),
                eq("property-1"),
                eq("Test Hotel"),
                eq("landlord-1"),
                isNull(),
                isNull(),
                anyString()
        );
    }

    @Test
    void shouldRejectRepeatedRestorationWithConflict() {
        Property property = pendingProperty();

        when(propertyRepository.findById("property-1"))
                .thenReturn(Optional.of(property));

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> verificationService.restoreProperty(
                        "property-1", "admin-1"
                )
        );

        assertEquals(HttpStatus.CONFLICT, exception.getStatusCode());
        verify(propertyRepository, never()).save(any(Property.class));

        verify(atomicWriter, never())
                .update(any(Property.class), any(Update.class));
        verifyNoInteractions(auditLogService);
    }

    @Test
    void shouldRecordFailedSuspensionAuditWhenPropertySaveFails() {
        Property property = pendingProperty();
        RuntimeException saveFailure =
                new RuntimeException("Simulated database save failure");

        PropertySuspensionRequest request = new PropertySuspensionRequest();
        request.setReason("Repeated customer complaints");

        when(propertyRepository.findById("property-1"))
                .thenReturn(Optional.of(property));
        when(auditLogService.begin(
                eq("admin-1"),
                eq("PROPERTY_SUSPENSION"),
                eq("property-1"),
                eq("Test Hotel"),
                eq("landlord-1"),
                isNull(),
                eq("Repeated customer complaints"),
                anyString()
        )).thenReturn("operation-suspend-failed-1");
        when(atomicWriter.update(any(Property.class), any(Update.class)))
                .thenThrow(saveFailure);

        RuntimeException exception = assertThrows(
                RuntimeException.class,
                () -> verificationService.suspendProperty(
                        "property-1", "admin-1", request
                )
        );

        assertSame(saveFailure, exception);

        verify(auditLogService).fail(
                eq("operation-suspend-failed-1"),
                eq("admin-1"),
                eq("PROPERTY_SUSPENSION"),
                eq("property-1"),
                eq("Test Hotel"),
                eq("landlord-1"),
                isNull(),
                eq("Repeated customer complaints"),
                anyString()
        );

        verifyNeverCompletedAudit();
    }

    @Test
    void shouldNotMarkSuspensionFailedWhenCompletionAuditWriteFails() {
        Property property = pendingProperty();
        RuntimeException auditFailure =
                new RuntimeException("Audit completion storage unavailable");

        PropertySuspensionRequest request = new PropertySuspensionRequest();
        request.setReason("Repeated customer complaints");

        when(propertyRepository.findById("property-1"))
                .thenReturn(Optional.of(property));
        when(auditLogService.begin(
                eq("admin-1"),
                eq("PROPERTY_SUSPENSION"),
                eq("property-1"),
                eq("Test Hotel"),
                eq("landlord-1"),
                isNull(),
                eq("Repeated customer complaints"),
                anyString()
        )).thenReturn("operation-suspend-completion-failure-1");
        when(atomicWriter.update(any(Property.class), any(Update.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        doThrow(auditFailure).when(auditLogService).complete(
                eq("operation-suspend-completion-failure-1"),
                eq("admin-1"),
                eq("PROPERTY_SUSPENSION"),
                eq("property-1"),
                eq("Test Hotel"),
                eq("landlord-1"),
                isNull(),
                eq("Repeated customer complaints"),
                anyString()
        );

        RuntimeException exception = assertThrows(
                RuntimeException.class,
                () -> verificationService.suspendProperty(
                        "property-1", "admin-1", request
                )
        );

        assertSame(auditFailure, exception);
        assertTrue(property.isAdminSuspended());

        verify(atomicWriter).update(
                eq(property),
                argThat(update -> update.getUpdateObject().equals(
                        new Update()
                        .set("adminSuspended", property.isAdminSuspended())
                        .set("adminSuspendedAt", property.getAdminSuspendedAt())
                        .set("adminSuspendedBy", property.getAdminSuspendedBy())
                        .set("adminSuspensionReason", property.getAdminSuspensionReason())
                        .set("updatedAt", property.getUpdatedAt())
                                .getUpdateObject()))
        );

        verify(propertyRepository, never())
                .save(any(Property.class));
        verify(auditLogService, never()).fail(
                anyString(),
                anyString(),
                anyString(),
                anyString(),
                anyString(),
                anyString(),
                any(),
                any(),
                anyString()
        );
    }

    @Test
    void shouldIncludeVerifiedSuspendedPropertiesInHostedCatalogue() {
        Property property = pendingProperty();

        property.setVerificationStatus(PropertyVerificationStatus.VERIFIED);
        property.setAdminSuspended(true);
        property.setArchived(false);

        when(propertyRepository
                .findAdminHostedProperties())
                .thenReturn(List.of(property));

        List<PropertyResponse> result =
                verificationService.getHostedProperties();

        assertEquals(1, result.size());
        assertEquals("property-1", result.getFirst().getId());
    }

    @Test
    void shouldIncludeArchivedSuspendedPropertiesForAdminRestoration() {
        Property property = pendingProperty();

        property.setVerificationStatus(PropertyVerificationStatus.VERIFIED);
        property.setAdminSuspended(true);
        property.setArchived(true);

        when(propertyRepository
                .findAdminHostedProperties())
                .thenReturn(List.of(property));

        List<PropertyResponse> result =
                verificationService.getHostedProperties();

        assertEquals(1, result.size());
        assertEquals("property-1", result.getFirst().getId());
    }

    @Test
    void shouldRetrieveSuspendedPropertiesRegardlessOfVerificationStatus() {
        Property verified = pendingProperty();
        verified.setId("verified-1");
        verified.setVerificationStatus(
                PropertyVerificationStatus.VERIFIED
        );
        verified.setAdminSuspended(true);

        Property pending = pendingProperty();
        pending.setId("pending-1");
        pending.setVerificationStatus(
                PropertyVerificationStatus.PENDING
        );
        pending.setAdminSuspended(true);

        Property rejected = pendingProperty();
        rejected.setId("rejected-1");
        rejected.setVerificationStatus(
                PropertyVerificationStatus.REJECTED
        );
        rejected.setAdminSuspended(true);

        when(propertyRepository
                        .findAdminHostedProperties())
                .thenReturn(List.of(verified, pending, rejected));

        List<PropertyResponse> result =
                verificationService.getHostedProperties();

        assertEquals(3, result.size());

        List<String> propertyIds = result.stream()
                .map(PropertyResponse::getId)
                .toList();

        assertTrue(propertyIds.contains("verified-1"));
        assertTrue(propertyIds.contains("pending-1"));
        assertTrue(propertyIds.contains("rejected-1"));
    }
}
