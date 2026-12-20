package com.onlyrooms.admin.service;

import com.onlyrooms.admin.dto.PropertyLocationVerificationRequest;
import com.onlyrooms.admin.dto.PropertyLocationVerificationSnapshot;
import com.onlyrooms.property.entity.LocationChangeRequest;
import com.onlyrooms.property.entity.LocationChangeRequestStatus;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertyStatus;
import com.onlyrooms.property.entity.PropertyVerificationStatus;
import com.onlyrooms.property.repository.LocationChangeRequestRepository;
import com.onlyrooms.property.repository.PropertyRepository;
import com.onlyrooms.property.service.PropertyAtomicWriter;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.Set;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.geo.GeoJsonPoint;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AdminPropertyLocationVerificationServiceTest {

    @Mock private PropertyRepository properties;
    @Mock private UserRepository users;
    @Mock private LocationChangeRequestRepository locations;
    @Mock private PropertyAtomicWriter writer;
    @Mock private AdminAuditLogService audit;

    private AdminPropertyLocationVerificationService service;

    @BeforeEach
    void setUp() {
        service = new AdminPropertyLocationVerificationService(
                properties, users, locations, writer, audit);
    }

    @Test
    void deletedAdministratorCannotReadLocationSnapshot() {
        when(users.findById("admin-1")).thenReturn(Optional.empty());

        assertStatus(HttpStatus.UNAUTHORIZED,
                () -> service.preview("admin-1", "property-1"));

        verifyNoInteractions(properties, locations, writer, audit);
    }

    @Test
    void landlordCannotConfirmEvenWhenCallingServiceDirectly() {
        User user = new User();
        user.setRole(UserRole.LANDLORD);
        when(users.findById("landlord-1")).thenReturn(Optional.of(user));

        assertStatus(HttpStatus.FORBIDDEN,
                () -> service.confirm("landlord-1", "property-1", request(0L)));

        verifyNoInteractions(properties, locations, writer, audit);
    }

    @Test
    void snapshotIdentifiesLegacyMetadataWithoutChangingTheProperty() {
        Property property = eligible();
        authorize(property);

        PropertyLocationVerificationSnapshot result =
                service.preview("admin-1", property.getId());

        assertEquals(0L, result.expectedRevision());
        assertTrue(result.requiresConfirmation());
        assertEquals(property.getAddress(), result.address());
        assertEquals(property.getLatitude(), result.latitude());
        assertFalse(property.isLocationVerified());
        assertFalse(property.getLiveSession());
        verifyNoInteractions(writer, audit);
    }

    @Test
    void liveOrUnknownSessionMustBeExplicitlySwitchedOff() {
        Property property = eligible();
        property.setLiveSession(null);
        authorize(property);

        assertStatus(HttpStatus.CONFLICT,
                () -> service.confirm("admin-1", property.getId(), request(0L)));

        property.setLiveSession(true);
        assertStatus(HttpStatus.CONFLICT,
                () -> service.confirm("admin-1", property.getId(), request(0L)));
        verifyNoInteractions(writer, audit);
    }

    @Test
    void suspendedArchivedPendingAndInactivePropertiesCannotUseTheRepair() {
        Property property = eligible();
        authorize(property);
        property.setAdminSuspended(true);
        assertBlocked(property);
        property.setAdminSuspended(false);
        property.setArchived(true);
        assertBlocked(property);
        property.setArchived(false);
        property.setVerificationStatus(PropertyVerificationStatus.PENDING);
        assertBlocked(property);
        property.setVerificationStatus(PropertyVerificationStatus.VERIFIED);
        property.setStatus(PropertyStatus.INACTIVE);
        assertBlocked(property);
        verifyNoInteractions(writer, audit);
    }

    @Test
    void reservationOrPendingLocationRequestPreventsApproval() {
        Property property = eligible();
        property.setPendingLocationReservation(new LocationChangeRequest());
        authorize(property);
        assertBlocked(property);

        property.setPendingLocationReservation(null);
        when(locations.existsByPropertyIdAndStatus(
                property.getId(), LocationChangeRequestStatus.PENDING)).thenReturn(true);
        assertBlocked(property);
        verifyNoInteractions(writer, audit);
    }

    @Test
    void mismatchedStoredGeoJsonCannotBeApproved() {
        Property property = eligible();
        property.setLocation(new GeoJsonPoint(22.5726, 88.3639));
        authorize(property);

        assertBlocked(property);

        verifyNoInteractions(writer, audit);
    }

    @Test
    void staleSnapshotOrDifferentAddressCannotBeApproved() {
        Property property = eligible();
        property.setWriteRevision(4L);
        authorize(property);

        assertStatus(HttpStatus.CONFLICT,
                () -> service.confirm("admin-1", property.getId(), request(3L)));
        property.setAddress("A different address");
        assertStatus(HttpStatus.CONFLICT,
                () -> service.confirm("admin-1", property.getId(), request(4L)));
        verifyNoInteractions(writer, audit);
    }

    @Test
    void explicitAcknowledgementIsRequiredBeforeAnyPropertyRead() {
        authorizeAdmin();
        PropertyLocationVerificationRequest request = new PropertyLocationVerificationRequest(
                false, "Reviewed existing location", 0L,
                22.5726, 88.3639, "123 Park Street",
                "Kolkata", "West Bengal", "700001");

        assertStatus(HttpStatus.BAD_REQUEST,
                () -> service.confirm("admin-1", "property-1", request));

        verifyNoInteractions(properties, locations, writer, audit);
    }

    @Test
    void confirmationChangesOnlyApprovalMetadataAndReturnsAuthoritativeProperty() {
        Property original = eligible();
        original.setReviewedAt(LocalDateTime.of(2026, 11, 24, 15, 53));
        original.setReviewedBy("original-admin");
        authorize(original);
        stubAuditBegin();
        Property saved = eligible();
        saved.setLocationVerified(true);
        saved.setLocationLocked(true);
        saved.setWriteRevision(1L);
        when(writer.update(same(original), any(Update.class))).thenReturn(saved);

        PropertyLocationVerificationSnapshot result =
                service.confirm("admin-1", original.getId(), request(0L));

        ArgumentCaptor<Update> change = ArgumentCaptor.forClass(Update.class);
        verify(writer).update(same(original), change.capture());
        Document sets = change.getValue().getUpdateObject().get("$set", Document.class);
        assertEquals(Set.of("locationVerified", "locationLocked", "reviewedAt",
                "reviewedBy", "updatedAt"), sets.keySet());
        assertEquals(true, sets.get("locationVerified"));
        assertEquals(true, sets.get("locationLocked"));
        assertEquals("admin-1", sets.get("reviewedBy"));
        assertEquals(Set.of("$set"), change.getValue().getUpdateObject().keySet());
        assertFalse(original.isLocationVerified());
        assertFalse(original.getLiveSession());
        assertEquals(PropertyVerificationStatus.VERIFIED, original.getVerificationStatus());
        assertEquals("original-admin", original.getReviewedBy());
        assertEquals(new GeoJsonPoint(88.3639, 22.5726), original.getLocation());
        assertFalse(result.requiresConfirmation());
        assertTrue(result.locationVerified());
        assertEquals(1L, result.expectedRevision());
        assertEquals("property-1", result.property().getId());
        verify(audit).complete(eq("operation-1"), eq("admin-1"), anyString(),
                eq("property-1"), anyString(), eq("landlord-1"), isNull(),
                eq("Reviewed existing location"), contains("previousReviewedBy=original-admin"));
    }

    @Test
    void auditStartFailureDoesNotGrantApproval() {
        Property property = eligible();
        authorize(property);
        when(audit.begin(anyString(), anyString(), anyString(), anyString(),
                anyString(), isNull(), anyString(), anyString()))
                .thenThrow(new IllegalStateException("Audit unavailable"));

        assertThrows(IllegalStateException.class,
                () -> service.confirm("admin-1", property.getId(), request(0L)));

        verifyNoInteractions(writer);
    }

    @Test
    void concurrentMutationIsNotOverwrittenAndIsAuditedAsFailed() {
        Property property = eligible();
        authorize(property);
        stubAuditBegin();
        when(writer.update(same(property), any(Update.class))).thenThrow(
                new ResponseStatusException(HttpStatus.CONFLICT, "Property changed"));

        assertBlocked(property);

        verify(audit).fail(eq("operation-1"), eq("admin-1"), anyString(),
                eq("property-1"), anyString(), eq("landlord-1"), isNull(),
                anyString(), anyString());
        verify(audit, never()).complete(anyString(), anyString(), anyString(),
                anyString(), anyString(), anyString(), any(), anyString(), anyString());
    }

    @Test
    void completionFailureDoesNotFalselyReportThatThePropertyWriteFailed() {
        Property property = eligible();
        authorize(property);
        stubAuditBegin();
        Property saved = eligible();
        saved.setLocationVerified(true);
        saved.setLocationLocked(true);
        when(writer.update(same(property), any(Update.class))).thenReturn(saved);
        doThrow(new IllegalStateException("Completion unavailable"))
                .when(audit).complete(anyString(), anyString(), anyString(), anyString(),
                        anyString(), anyString(), isNull(), anyString(), anyString());

        assertThrows(IllegalStateException.class,
                () -> service.confirm("admin-1", property.getId(), request(0L)));

        verify(audit, never()).fail(anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString(), any(), anyString(), anyString());
    }

    private void assertBlocked(Property property) {
        assertStatus(HttpStatus.CONFLICT,
                () -> service.confirm("admin-1", property.getId(), request(0L)));
    }

    private void assertStatus(HttpStatus expected, Runnable action) {
        ResponseStatusException error = assertThrows(ResponseStatusException.class, action::run);
        assertEquals(expected, error.getStatusCode());
    }

    private void authorize(Property property) {
        authorizeAdmin();
        when(properties.findById(property.getId())).thenReturn(Optional.of(property));
    }

    private void authorizeAdmin() {
        User admin = new User();
        admin.setId("admin-1");
        admin.setRole(UserRole.ADMIN);
        when(users.findById("admin-1")).thenReturn(Optional.of(admin));
    }

    private void stubAuditBegin() {
        when(audit.begin(anyString(), anyString(), anyString(), anyString(),
                anyString(), isNull(), anyString(), anyString())).thenReturn("operation-1");
    }

    private Property eligible() {
        Property property = new Property();
        property.setId("property-1");
        property.setPropertyName("Legacy verified hotel");
        property.setLandlordId("landlord-1");
        property.setVerificationStatus(PropertyVerificationStatus.VERIFIED);
        property.setStatus(PropertyStatus.ACTIVE);
        property.setLiveSession(false);
        property.setLatitude(22.5726);
        property.setLongitude(88.3639);
        property.setLocation(new GeoJsonPoint(88.3639, 22.5726));
        property.setAddress("123 Park Street");
        property.setCity("Kolkata");
        property.setState("West Bengal");
        property.setPostalCode("700001");
        return property;
    }

    private PropertyLocationVerificationRequest request(long revision) {
        return new PropertyLocationVerificationRequest(
                true, "Reviewed existing location", revision,
                22.5726, 88.3639, "123 Park Street",
                "Kolkata", "West Bengal", "700001");
    }
}
