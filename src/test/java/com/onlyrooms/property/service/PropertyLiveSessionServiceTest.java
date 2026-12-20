package com.onlyrooms.property.service;

import com.onlyrooms.landlord.entity.LandlordProfile;
import com.onlyrooms.landlord.entity.LandlordVerificationStatus;
import com.onlyrooms.landlord.repository.LandlordProfileRepository;
import com.onlyrooms.property.entity.LocationChangeRequestStatus;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertyStatus;
import com.onlyrooms.property.entity.PropertyVerificationStatus;
import com.onlyrooms.property.repository.LocationChangeRequestRepository;
import com.onlyrooms.property.repository.PropertyRepository;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.geo.GeoJsonPoint;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PropertyLiveSessionServiceTest {

    private PropertyRepository properties;
    private UserRepository users;
    private LandlordProfileRepository profiles;
    private LocationChangeRequestRepository locations;
    private PropertySessionActivityService activity;

    private PropertyLiveSessionService service;

    private User landlord;
    private LandlordProfile profile;
    private Property property;

    @BeforeEach
    void setUp() {

        properties = mock(PropertyRepository.class);
        users = mock(UserRepository.class);
        profiles = mock(LandlordProfileRepository.class);
        locations = mock(LocationChangeRequestRepository.class);

        activity = mock(PropertySessionActivityService.class);

        service = new PropertyLiveSessionService(
                properties,
                users,
                profiles,
                locations,
                activity
        );

        landlord = mock(User.class);

        when(landlord.getId()).thenReturn("landlord-1");
        when(landlord.getRole()).thenReturn(UserRole.LANDLORD);
        when(landlord.isEmailVerified()).thenReturn(true);
        when(landlord.isPhoneVerified()).thenReturn(true);

        when(users.findById("landlord-1"))
                .thenReturn(Optional.of(landlord));

        profile = mock(LandlordProfile.class);

        when(profile.getVerificationStatus())
                .thenReturn(LandlordVerificationStatus.VERIFIED);

        when(profile.isProfileLocked()).thenReturn(false);

        when(profiles.findByUserId("landlord-1"))
                .thenReturn(Optional.of(profile));

        property = new Property();

        property.setId("property-1");
        property.setLandlordId("landlord-1");
        property.setLiveSession(false);
        property.setWriteRevision(0L);

        property.setVerificationStatus(
                PropertyVerificationStatus.VERIFIED
        );

        property.setStatus(PropertyStatus.ACTIVE);
        property.setLocationVerified(true);
        property.setLocationLocked(true);

        property.setLatitude(22.5726);
        property.setLongitude(88.3639);

        property.setLocation(
                new GeoJsonPoint(88.3639, 22.5726)
        );

        when(properties.findByIdAndLandlordId(
                "property-1", "landlord-1"
        )).thenReturn(Optional.of(property));
    }

    private void assertRejected(
            HttpStatus status,
            Boolean state) {

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> service.changeSession(
                        "landlord-1",
                        "property-1",
                        state
                )
        );

        assertEquals(status, error.getStatusCode());

        verifyNoInteractions(activity);
    }

    @Test
    void eligibleLandlordCanActivateProperty() {

        Property updated = new Property();

        updated.setId("property-1");
        updated.setLiveSession(true);

        when(activity.stageTransition(
                property, true, "landlord-1"
        )).thenReturn(updated);

        var response = service.changeSession(
                "landlord-1", "property-1", true
        );

        assertTrue(response.live());

        verify(activity).stageTransition(
                property, true, "landlord-1"
        );
    }

    @Test
    void tenantAndAdministratorCannotControlSession() {

        when(landlord.getRole()).thenReturn(UserRole.TENANT);

        assertRejected(HttpStatus.FORBIDDEN, true);

        when(landlord.getRole()).thenReturn(UserRole.ADMIN);

        assertRejected(HttpStatus.FORBIDDEN, false);

        verifyNoInteractions(properties);
    }

    @Test
    void anotherLandlordsPropertyCannotBeAccessed() {

        when(properties.findByIdAndLandlordId(
                "property-1", "landlord-1"
        )).thenReturn(Optional.empty());

        assertRejected(HttpStatus.NOT_FOUND, true);

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> service.getSession(
                        "landlord-1", "property-1"
                )
        );

        assertEquals(
                HttpStatus.NOT_FOUND,
                error.getStatusCode()
        );
    }

    @Test
    void nullSessionStateIsRejected() {

        assertRejected(HttpStatus.BAD_REQUEST, null);
    }

    @Test
    void suspendedPropertyCannotGoLive() {

        property.setAdminSuspended(true);

        assertRejected(HttpStatus.CONFLICT, true);
    }

    @Test
    void pendingPropertyCannotGoLive() {

        property.setVerificationStatus(
                PropertyVerificationStatus.PENDING
        );

        assertRejected(HttpStatus.CONFLICT, true);
    }

    @Test
    void archivedPropertyCannotChangeSession() {

        property.setArchived(true);

        assertRejected(HttpStatus.CONFLICT, true);
    }

    @Test
    void pendingLocationRequestPreventsActivation() {

        when(locations.existsByPropertyIdAndStatus(
                "property-1",
                LocationChangeRequestStatus.PENDING
        )).thenReturn(true);

        assertRejected(HttpStatus.CONFLICT, true);
    }

    @Test
    void mismatchedGeoJsonCoordinatesPreventActivation() {

        property.setLocation(
                new GeoJsonPoint(88.2636, 22.5958)
        );

        assertRejected(HttpStatus.CONFLICT, true);
    }

    @Test
    void lockedLandlordCannotActivateProperty() {

        when(profile.isProfileLocked()).thenReturn(true);

        assertRejected(HttpStatus.FORBIDDEN, true);
    }

    @Test
    void ownerCanGoOfflineDespiteProfileLockAndSuspension() {

        property.setLiveSession(true);
        property.setAdminSuspended(true);

        when(profile.isProfileLocked()).thenReturn(true);

        Property updated = new Property();

        updated.setId("property-1");
        updated.setLiveSession(false);
        updated.setAdminSuspended(true);

        when(activity.stageTransition(
                property, false, "landlord-1"
        )).thenReturn(updated);

        var response = service.changeSession(
                "landlord-1", "property-1", false
        );

        assertFalse(response.live());

        verify(activity).stageTransition(
                property, false, "landlord-1"
        );

        verifyNoInteractions(profiles, locations);
    }

    @Test
    void repeatedOfflineRequestDoesNotCreateAnotherEvent() {

        property.setLiveSession(false);

        var response = service.changeSession(
                "landlord-1", "property-1", false
        );

        assertFalse(response.live());

        verifyNoInteractions(activity);
    }
}
