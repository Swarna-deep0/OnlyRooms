package com.onlyrooms.property.service;

import org.springframework.data.mongodb.core.query.Update;
import com.onlyrooms.admin.dto.LocationChangeReviewRequest;
import com.onlyrooms.admin.service.AdminAuditLogService;
import com.onlyrooms.property.dto.LocationChangeRequestCreateRequest;
import com.onlyrooms.property.entity.LocationChangeRequest;
import com.onlyrooms.property.entity.LocationChangeRequestStatus;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertyType;
import com.onlyrooms.property.entity.PropertyVerificationStatus;
import com.onlyrooms.property.repository.LocationChangeRequestRepository;
import com.onlyrooms.property.repository.PropertyRepository;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PropertyLocationChangeServiceTest {

    private static final String PROPOSED_REASON =
            "Property has moved to a new location.";

    @Mock
    private LocationChangeRequestRepository requestRepository;

    @Mock
    private PropertyRepository propertyRepository;

    @Mock
    private PropertyAtomicWriter atomicWriter;

    @Mock
    private AdminAuditLogService auditLogService;

    @InjectMocks
    private PropertyLocationChangeService service;

    private Property property;
    private LocationChangeRequestCreateRequest createRequest;

    @BeforeEach
    void setUp() {
        property = new Property(
                "landlord-1",
                "Test Hotel",
                PropertyType.HOTEL
        );

        property.setId("property-1");
        property.setAddress("Original Address");
        property.setCity("Kolkata");
        property.setState("West Bengal");
        property.setPostalCode("700001");
        property.setLatitude(22.5726);
        property.setLongitude(88.3639);
        property.setVerificationStatus(PropertyVerificationStatus.VERIFIED);
        property.setLocationVerified(true);
        property.setLocationLocked(true);

        createRequest = new LocationChangeRequestCreateRequest();
        createRequest.setAddress("New Address");
        createRequest.setCity("Howrah");
        createRequest.setState("West Bengal");
        createRequest.setPostalCode("711101");
        createRequest.setLatitude(22.5958);
        createRequest.setLongitude(88.2636);
        createRequest.setReason(PROPOSED_REASON);
    }

    private LocationChangeRequest pendingLocationRequest() {
        LocationChangeRequest request = new LocationChangeRequest(
                "property-1",
                "landlord-1",
                "New Address",
                "Howrah",
                "West Bengal",
                "711101",
                22.5958,
                88.2636,
                PROPOSED_REASON
        );
        request.setId("request-1");
        return request;
    }

    @Test
    void shouldSubmitRequestWithoutChangingExistingPropertyLocation() {
        when(propertyRepository.findByIdAndLandlordId(
                "property-1", "landlord-1"
        )).thenReturn(Optional.of(property));

        when(requestRepository.existsByPropertyIdAndStatus(
                "property-1", LocationChangeRequestStatus.PENDING
        )).thenReturn(false);

        when(requestRepository.save(any(LocationChangeRequest.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        LocationChangeRequest saved = service.submitRequest(
                "landlord-1",
                "property-1",
                createRequest
        );

        assertEquals("Original Address", property.getAddress());
        assertEquals("Kolkata", property.getCity());
        assertEquals(22.5726, property.getLatitude());
        assertEquals(88.3639, property.getLongitude());

        assertEquals("New Address", saved.getAddress());
        assertEquals("Howrah", saved.getCity());
        assertEquals(LocationChangeRequestStatus.PENDING, saved.getStatus());

        verify(propertyRepository, never()).save(any(Property.class));

        verify(atomicWriter, never())
                .update(any(Property.class), any(Update.class));
    }

    @Test
    void shouldRejectRequestForAnotherLandlordsProperty() {
        when(propertyRepository.findByIdAndLandlordId(
                "property-1", "landlord-2"
        )).thenReturn(Optional.empty());

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.submitRequest(
                        "landlord-2",
                        "property-1",
                        createRequest
                )
        );

        assertEquals(HttpStatus.NOT_FOUND, exception.getStatusCode());
        verifyNoInteractions(requestRepository);
    }

    @Test
    void shouldRejectRequestForArchivedProperty() {
        property.setArchived(true);

        when(propertyRepository.findByIdAndLandlordId(
                "property-1", "landlord-1"
        )).thenReturn(Optional.of(property));

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.submitRequest(
                        "landlord-1",
                        "property-1",
                        createRequest
                )
        );

        assertEquals(HttpStatus.CONFLICT, exception.getStatusCode());
        verify(requestRepository, never()).save(any());
    }

    @Test
    void shouldRejectRequestWhenLocationIsNotYetApproved() {
        property.setVerificationStatus(PropertyVerificationStatus.PENDING);
        property.setLocationVerified(false);
        property.setLocationLocked(false);

        when(propertyRepository.findByIdAndLandlordId(
                "property-1", "landlord-1"
        )).thenReturn(Optional.of(property));

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.submitRequest(
                        "landlord-1",
                        "property-1",
                        createRequest
                )
        );

        assertEquals(HttpStatus.CONFLICT, exception.getStatusCode());
        verify(requestRepository, never()).save(any());
    }

    @Test
    void shouldRejectDuplicatePendingRequest() {
        when(propertyRepository.findByIdAndLandlordId(
                "property-1", "landlord-1"
        )).thenReturn(Optional.of(property));

        when(requestRepository.existsByPropertyIdAndStatus(
                "property-1", LocationChangeRequestStatus.PENDING
        )).thenReturn(true);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.submitRequest(
                        "landlord-1",
                        "property-1",
                        createRequest
                )
        );

        assertEquals(HttpStatus.CONFLICT, exception.getStatusCode());
        verify(requestRepository, never()).save(any());
    }

    @Test
    void shouldApplyNewLocationAndRequirePropertyReverificationOnApproval() {
        LocationChangeRequest pendingRequest = pendingLocationRequest();

        when(requestRepository.findById("request-1"))
                .thenReturn(Optional.of(pendingRequest));

        when(propertyRepository.findByIdAndLandlordId(
                "property-1", "landlord-1"
        )).thenReturn(Optional.of(property));

        when(auditLogService.begin(
                eq("admin-1"),
                eq("LOCATION_CHANGE_APPROVAL"),
                eq("property-1"),
                eq("Test Hotel"),
                eq("landlord-1"),
                eq("request-1"),
                eq(PROPOSED_REASON),
                anyString()
        )).thenReturn("location-approval-1");

        when(atomicWriter.update(any(Property.class), any(Update.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        when(requestRepository.save(any(LocationChangeRequest.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        LocationChangeRequest approved = service.approveRequest(
                "request-1",
                "admin-1"
        );

        assertEquals("New Address", property.getAddress());
        assertEquals("Howrah", property.getCity());
        assertEquals("711101", property.getPostalCode());
        assertEquals(22.5958, property.getLatitude());
        assertEquals(88.2636, property.getLongitude());

        assertNotNull(property.getLocation());
        assertEquals(PropertyVerificationStatus.PENDING,
                property.getVerificationStatus());
        assertFalse(property.isLocationVerified());
        assertTrue(property.isLocationLocked());

        assertEquals(LocationChangeRequestStatus.APPROVED,
                approved.getStatus());
        assertEquals("admin-1", approved.getReviewedBy());

        verify(atomicWriter).update(
                eq(property),
                argThat(update -> update.getUpdateObject().equals(
                        new Update()
                        .set("address", property.getAddress())
                        .set("city", property.getCity())
                        .set("state", property.getState())
                        .set("postalCode", property.getPostalCode())
                        .set("latitude", property.getLatitude())
                        .set("longitude", property.getLongitude())
                        .set("location", property.getLocation())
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
        verify(requestRepository).save(pendingRequest);
        verify(auditLogService).complete(
                eq("location-approval-1"),
                eq("admin-1"),
                eq("LOCATION_CHANGE_APPROVAL"),
                eq("property-1"),
                eq("Test Hotel"),
                eq("landlord-1"),
                eq("request-1"),
                eq(PROPOSED_REASON),
                anyString()
        );
    }

    @Test
    void shouldRejectRequestWithoutChangingPropertyLocation() {
        LocationChangeRequest pendingRequest = pendingLocationRequest();
        String rejectionReason =
                "The proposed location details are insufficient.";

        LocationChangeReviewRequest reviewRequest =
                new LocationChangeReviewRequest();
        reviewRequest.setRejectionReason(rejectionReason);

        when(requestRepository.findById("request-1"))
                .thenReturn(Optional.of(pendingRequest));

        when(auditLogService.begin(
                eq("admin-1"),
                eq("LOCATION_CHANGE_REJECTION"),
                eq("property-1"),
                isNull(),
                eq("landlord-1"),
                eq("request-1"),
                eq(rejectionReason),
                anyString()
        )).thenReturn("location-rejection-1");

        when(requestRepository.save(any(LocationChangeRequest.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        LocationChangeRequest rejected = service.rejectRequest(
                "request-1",
                "admin-1",
                reviewRequest
        );

        assertEquals("Original Address", property.getAddress());
        assertEquals("Kolkata", property.getCity());
        assertEquals(22.5726, property.getLatitude());
        assertEquals(88.3639, property.getLongitude());

        assertEquals(LocationChangeRequestStatus.REJECTED,
                rejected.getStatus());
        assertEquals("admin-1", rejected.getReviewedBy());
        assertEquals(rejectionReason, rejected.getRejectionReason());

        verifyNoInteractions(propertyRepository);
        verifyNoInteractions(atomicWriter);
        verify(auditLogService).complete(
                eq("location-rejection-1"),
                eq("admin-1"),
                eq("LOCATION_CHANGE_REJECTION"),
                eq("property-1"),
                isNull(),
                eq("landlord-1"),
                eq("request-1"),
                eq(rejectionReason),
                anyString()
        );
    }

    @Test
    void shouldPreventReviewingRequestMoreThanOnce() {
        LocationChangeRequest alreadyApproved = pendingLocationRequest();
        alreadyApproved.setStatus(LocationChangeRequestStatus.APPROVED);

        when(requestRepository.findById("request-1"))
                .thenReturn(Optional.of(alreadyApproved));

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.approveRequest("request-1", "admin-1")
        );

        assertEquals(HttpStatus.CONFLICT, exception.getStatusCode());
        verify(propertyRepository, never()).save(any());
        verify(requestRepository, never()).save(any());
        verifyNoInteractions(auditLogService);
    }

    @Test
    void shouldRecordFailedAuditWhenLocationApprovalRequestSaveFails() {
        LocationChangeRequest pendingRequest = pendingLocationRequest();

        when(requestRepository.findById("request-1"))
                .thenReturn(Optional.of(pendingRequest));

        when(propertyRepository.findByIdAndLandlordId(
                "property-1", "landlord-1"
        )).thenReturn(Optional.of(property));

        when(auditLogService.begin(
                eq("admin-1"),
                eq("LOCATION_CHANGE_APPROVAL"),
                eq("property-1"),
                eq("Test Hotel"),
                eq("landlord-1"),
                eq("request-1"),
                eq(PROPOSED_REASON),
                anyString()
        )).thenReturn("location-failure-1");

        when(atomicWriter.update(any(Property.class), any(Update.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        RuntimeException saveFailure =
                new RuntimeException("Location request save failed");

        when(requestRepository.save(any(LocationChangeRequest.class)))
                .thenThrow(saveFailure);

        RuntimeException exception = assertThrows(
                RuntimeException.class,
                () -> service.approveRequest("request-1", "admin-1")
        );

        assertSame(saveFailure, exception);

        verify(auditLogService).fail(
                eq("location-failure-1"),
                eq("admin-1"),
                eq("LOCATION_CHANGE_APPROVAL"),
                eq("property-1"),
                eq("Test Hotel"),
                eq("landlord-1"),
                eq("request-1"),
                eq(PROPOSED_REASON),
                anyString()
        );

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
    void unchangedCoordinatesCannotCreateLocationRequest() {

        property.setLiveSession(false);

        createRequest.setLatitude(property.getLatitude());
        createRequest.setLongitude(property.getLongitude());

        when(propertyRepository.findByIdAndLandlordId(
                property.getId(), property.getLandlordId()
        )).thenReturn(java.util.Optional.of(property));

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> service.submitRequest(
                        property.getLandlordId(),
                        property.getId(),
                        createRequest
                )
        );

        assertEquals(
                HttpStatus.CONFLICT,
                error.getStatusCode()
        );

        assertEquals(
                "Proposed location is unchanged",
                error.getReason()
        );

        verifyNoInteractions(requestRepository);
    }

    @Test
    void minorCoordinateDriftIsRejectedBeforeRequestCreation() {

        property.setLiveSession(false);

        createRequest.setLatitude(
                property.getLatitude() + 0.00001
        );

        createRequest.setLongitude(
                property.getLongitude()
        );

        when(propertyRepository.findByIdAndLandlordId(
                property.getId(), property.getLandlordId()
        )).thenReturn(java.util.Optional.of(property));

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> service.submitRequest(
                        property.getLandlordId(),
                        property.getId(),
                        createRequest
                )
        );

        assertEquals(
                HttpStatus.CONFLICT,
                error.getStatusCode()
        );

        assertEquals(
                "Proposed location is unchanged",
                error.getReason()
        );

        verifyNoInteractions(requestRepository);
    }

    @Test
    void meaningfulCoordinateChangeIsRecognized() {

        assertFalse(
                PropertyLocationChangeService
                        .isSameRegisteredLocation(
                                22.5726, 88.3639,
                                22.5727, 88.3639
                        )
        );
    }
}
