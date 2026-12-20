package com.onlyrooms.property.service;

import com.onlyrooms.landlord.entity.LandlordProfile;
import com.onlyrooms.landlord.entity.LandlordVerificationStatus;
import com.onlyrooms.landlord.repository.LandlordProfileRepository;
import com.onlyrooms.property.dto.PropertyLiveSessionResponse;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertySessionEvent;
import com.onlyrooms.property.entity.PropertyStatus;
import com.onlyrooms.property.entity.PropertyVerificationStatus;
import com.onlyrooms.property.repository.LocationChangeRequestRepository;
import com.onlyrooms.property.repository.PropertyRepository;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.geo.GeoJsonPoint;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PropertyLiveSessionRetryRegressionTest {

    private static final Instant LAST_CHANGE = Instant.parse("2026-12-01T10:00:00Z");

    @Mock private PropertyRepository properties;
    @Mock private UserRepository users;
    @Mock private LandlordProfileRepository profiles;
    @Mock private LocationChangeRequestRepository locations;
    @Mock private PropertySessionActivityService activity;

    private PropertyLiveSessionService service;

    @BeforeEach
    void setUp() {
        service = new PropertyLiveSessionService(properties, users, profiles, locations, activity);
    }

    @Test
    void onAfterOffDrainsBothEventsWithoutWaitingForTheScheduler() {
        Property offline = property(false, 2L);
        PropertySessionEvent onEvent = event("on-1", false, true, 1L);
        PropertySessionEvent offEvent = event("off-1", true, false, 2L);
        offline.setPendingSessionEvent(onEvent);
        offline.setPendingSessionEndEvent(offEvent);
        Property promoted = property(false, 3L);
        promoted.setPendingSessionEvent(offEvent);
        Property clean = property(false, 4L);
        Property live = property(true, 5L);
        authorizeActivation(offline);
        when(activity.flushPending(offline)).thenReturn(promoted);
        when(activity.flushPending(promoted)).thenReturn(clean);
        when(activity.stageTransition(clean, true, "landlord-1")).thenReturn(live);

        PropertyLiveSessionResponse response =
                service.changeSession("landlord-1", "property-1", true);

        assertTrue(response.live());
        InOrder order = inOrder(activity);
        order.verify(activity).flushPending(offline);
        order.verify(activity).flushPending(promoted);
        order.verify(activity).stageTransition(clean, true, "landlord-1");
        verifyNoMoreInteractions(activity);
        for (Property snapshot : new Property[] {offline, promoted, clean, live}) {
            assertEquals(PropertyVerificationStatus.VERIFIED, snapshot.getVerificationStatus());
            assertTrue(snapshot.isLocationVerified());
            assertTrue(snapshot.isLocationLocked());
            assertEquals(new GeoJsonPoint(88.3639, 22.5726), snapshot.getLocation());
            assertEquals("123 Park Street", snapshot.getAddress());
            assertEquals("original-admin", snapshot.getReviewedBy());
            assertEquals(LocalDateTime.of(2026, 11, 24, 15, 53), snapshot.getReviewedAt());
        }
    }

    @Test
    void emergencyOffDoesNotWaitForAuditStorageOrActivationEligibility() {
        Property live = property(true, 1L);
        live.setPendingSessionEvent(event("on-1", false, true, 1L));
        live.setAdminSuspended(true);
        live.setLocationVerified(false);
        Property offline = property(false, 2L);
        authorizeOwner(live);
        when(activity.stageTransition(live, false, "landlord-1")).thenReturn(offline);

        assertFalse(service.changeSession("landlord-1", "property-1", false).live());

        verify(activity).stageTransition(live, false, "landlord-1");
        verify(activity, never()).flushPending(any());
        verifyNoInteractions(profiles, locations);
    }

    @Test
    void repeatingOffIsIdempotentEvenWhenBothAuditSlotsAreOccupied() {
        Property offline = property(false, 2L);
        offline.setPendingSessionEvent(event("on-1", false, true, 1L));
        offline.setPendingSessionEndEvent(event("off-1", true, false, 2L));
        authorizeOwner(offline);

        assertFalse(service.changeSession("landlord-1", "property-1", false).live());

        verifyNoInteractions(activity, profiles, locations);
    }

    @Test
    void schedulerCleanupConflictReloadsAndThenActivates() {
        Property offline = property(false, 2L);
        offline.setPendingSessionEvent(event("off-1", true, false, 2L));
        Property cleanedByScheduler = property(false, 3L);
        Property live = property(true, 4L);
        authorizeActivation(offline);
        when(properties.findByIdAndLandlordId("property-1", "landlord-1"))
                .thenReturn(Optional.of(offline), Optional.of(cleanedByScheduler));
        when(activity.flushPending(offline)).thenThrow(conflict());
        when(activity.stageTransition(cleanedByScheduler, true, "landlord-1")).thenReturn(live);

        assertTrue(service.changeSession("landlord-1", "property-1", true).live());

        verify(activity).stageTransition(cleanedByScheduler, true, "landlord-1");
    }

    @Test
    void archiveAppliedDuringCleanupIsRevalidatedBeforeAnyActivation() {
        Property offline = withPendingOff();
        Property archived = property(false, 3L);
        archived.setArchived(true);
        authorizeActivation(offline);
        when(properties.findByIdAndLandlordId("property-1", "landlord-1"))
                .thenReturn(Optional.of(offline), Optional.of(archived));
        when(activity.flushPending(offline)).thenThrow(conflict());

        assertStatus(HttpStatus.CONFLICT,
                () -> service.changeSession("landlord-1", "property-1", true));

        verify(activity, never()).stageTransition(any(), anyBoolean(), anyString());
    }

    @Test
    void anotherSessionTransitionCannotBeSilentlyOverwrittenAfterConflict() {
        Property offline = withPendingOff();
        Property newlyOffline = property(false, 6L);
        newlyOffline.setLiveSessionId("a-new-session");
        newlyOffline.setLiveSessionUpdatedAt(LAST_CHANGE.plusSeconds(2));
        authorizeActivation(offline);
        when(properties.findByIdAndLandlordId("property-1", "landlord-1"))
                .thenReturn(Optional.of(offline), Optional.of(newlyOffline));
        when(activity.flushPending(offline)).thenThrow(conflict());

        assertStatus(HttpStatus.CONFLICT,
                () -> service.changeSession("landlord-1", "property-1", true));

        verify(activity, never()).stageTransition(any(), anyBoolean(), anyString());
    }

    @Test
    void changedRoleIsRevalidatedAfterConflict() {
        Property offline = withPendingOff();
        authorizeActivation(offline);
        User revoked = landlord();
        revoked.setRole(UserRole.TENANT);
        when(users.findById("landlord-1"))
                .thenReturn(Optional.of(landlord()), Optional.of(revoked));
        when(activity.flushPending(offline)).thenThrow(conflict());

        assertStatus(HttpStatus.FORBIDDEN,
                () -> service.changeSession("landlord-1", "property-1", true));

        verify(activity, never()).stageTransition(any(), anyBoolean(), anyString());
    }

    @Test
    void lostOwnershipIsRecheckedAfterConflict() {
        Property offline = withPendingOff();
        authorizeActivation(offline);
        when(properties.findByIdAndLandlordId("property-1", "landlord-1"))
                .thenReturn(Optional.of(offline), Optional.empty());
        when(activity.flushPending(offline)).thenThrow(conflict());

        assertStatus(HttpStatus.NOT_FOUND,
                () -> service.changeSession("landlord-1", "property-1", true));

        verify(activity, never()).stageTransition(any(), anyBoolean(), anyString());
    }

    @Test
    void persistentAuditFailureRetainsTheEventAndReturnsServiceUnavailable() {
        Property offline = withPendingOff();
        PropertySessionEvent event = offline.getPendingSessionEvent();
        authorizeActivation(offline);
        when(activity.flushPending(offline)).thenThrow(new IllegalStateException("Storage unavailable"));

        assertStatus(HttpStatus.SERVICE_UNAVAILABLE,
                () -> service.changeSession("landlord-1", "property-1", true));

        assertSame(event, offline.getPendingSessionEvent());
        assertFalse(offline.getLiveSession());
        verify(activity, never()).stageTransition(any(), anyBoolean(), anyString());
    }

    @Test
    void orphanedEndEventIsNotDeletedOrOverwritten() {
        Property offline = property(false, 2L);
        offline.setPendingSessionEndEvent(event("off-1", true, false, 2L));
        authorizeActivation(offline);

        assertStatus(HttpStatus.SERVICE_UNAVAILABLE,
                () -> service.changeSession("landlord-1", "property-1", true));

        assertNotNull(offline.getPendingSessionEndEvent());
        verifyNoInteractions(activity);
    }

    @Test
    void retriesAreBoundedWhenSchedulerAndRequestContinueToConflict() {
        Property offline = withPendingOff();
        authorizeActivation(offline);
        when(activity.flushPending(offline)).thenThrow(conflict());

        assertStatus(HttpStatus.CONFLICT,
                () -> service.changeSession("landlord-1", "property-1", true));

        verify(activity, times(4)).flushPending(offline);
        verify(activity, never()).stageTransition(any(), anyBoolean(), anyString());
    }

    @Test
    void aConcurrentWriterAlreadyReachingTheRequestedStateIsIdempotent() {
        Property offline = property(false, 2L);
        Property alreadyLive = property(true, 3L);
        alreadyLive.setLiveSessionUpdatedAt(LAST_CHANGE.plusSeconds(1));
        authorizeActivation(offline);
        when(properties.findByIdAndLandlordId("property-1", "landlord-1"))
                .thenReturn(Optional.of(offline), Optional.of(alreadyLive));
        when(activity.stageTransition(offline, true, "landlord-1")).thenThrow(conflict());

        assertTrue(service.changeSession("landlord-1", "property-1", true).live());

        verify(activity, times(1)).stageTransition(any(), eq(true), eq("landlord-1"));
    }

    @Test
    void legacyMissingApprovalMetadataReportsItsActualCauseWithoutChangingIt() {
        Property offline = property(false, 2L);
        offline.setLocationVerified(false);
        offline.setLocationLocked(false);
        authorizeActivation(offline);

        ResponseStatusException failure = assertThrows(ResponseStatusException.class,
                () -> service.changeSession("landlord-1", "property-1", true));

        assertEquals(HttpStatus.CONFLICT, failure.getStatusCode());
        assertTrue(failure.getReason().contains("location approval metadata"));
        assertEquals(PropertyVerificationStatus.VERIFIED, offline.getVerificationStatus());
        assertFalse(offline.isLocationVerified());
        assertFalse(offline.isLocationLocked());
        assertFalse(offline.getLiveSession());
        verifyNoInteractions(activity);
    }

    private void assertStatus(HttpStatus expected, Runnable action) {
        ResponseStatusException failure = assertThrows(ResponseStatusException.class, action::run);
        assertEquals(expected, failure.getStatusCode());
    }

    private ResponseStatusException conflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Property changed");
    }

    private void authorizeOwner(Property property) {
        when(users.findById("landlord-1")).thenReturn(Optional.of(landlord()));
        when(properties.findByIdAndLandlordId("property-1", "landlord-1"))
                .thenReturn(Optional.of(property));
    }

    private void authorizeActivation(Property property) {
        authorizeOwner(property);
        LandlordProfile profile = new LandlordProfile();
        profile.setVerificationStatus(LandlordVerificationStatus.VERIFIED);
        profile.setProfileLocked(false);
        when(profiles.findByUserId("landlord-1")).thenReturn(Optional.of(profile));
    }

    private User landlord() {
        User landlord = new User();
        landlord.setId("landlord-1");
        landlord.setRole(UserRole.LANDLORD);
        landlord.setEmailVerified(true);
        landlord.setPhoneVerified(true);
        return landlord;
    }

    private Property withPendingOff() {
        Property property = property(false, 2L);
        property.setPendingSessionEvent(event("off-1", true, false, 2L));
        return property;
    }

    private Property property(boolean live, long revision) {
        Property property = new Property();
        property.setId("property-1");
        property.setLandlordId("landlord-1");
        property.setPropertyName("Verified test hotel");
        property.setStatus(PropertyStatus.ACTIVE);
        property.setVerificationStatus(PropertyVerificationStatus.VERIFIED);
        property.setLocationVerified(true);
        property.setLocationLocked(true);
        property.setAddress("123 Park Street");
        property.setLatitude(22.5726);
        property.setLongitude(88.3639);
        property.setLocation(new GeoJsonPoint(88.3639, 22.5726));
        property.setReviewedBy("original-admin");
        property.setReviewedAt(LocalDateTime.of(2026, 11, 24, 15, 53));
        property.setLiveSession(live);
        property.setLiveSessionId("session-1");
        property.setLiveSessionStartedAt(LAST_CHANGE.minusSeconds(10));
        property.setLiveSessionEndedAt(LAST_CHANGE);
        property.setLiveSessionUpdatedAt(LAST_CHANGE);
        property.setWriteRevision(revision);
        return property;
    }

    private PropertySessionEvent event(
            String operationId, boolean previous, boolean current, long revision) {
        return new PropertySessionEvent(operationId, "property-1", "landlord-1",
                "session-1", previous, current, LAST_CHANGE, revision);
    }
}
