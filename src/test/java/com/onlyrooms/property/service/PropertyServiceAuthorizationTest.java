package com.onlyrooms.property.service;

import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import com.onlyrooms.landlord.entity.LandlordProfile;
import com.onlyrooms.landlord.entity.LandlordVerificationStatus;
import com.onlyrooms.landlord.repository.LandlordProfileRepository;
import com.onlyrooms.property.dto.PropertyCreateRequest;
import com.onlyrooms.property.dto.PropertyUpdateRequest;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertyType;
import com.onlyrooms.property.entity.PropertyVerificationStatus;
import com.onlyrooms.property.repository.PropertyRepository;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PropertyServiceAuthorizationTest {

    @Mock
    private PropertyRepository propertyRepository;

    @Mock
    private LandlordProfileRepository landlordProfileRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private MongoTemplate mongoTemplate;

    @InjectMocks
    private PropertyService propertyService;

    private PropertyCreateRequest createRequest;

    @BeforeEach
    void setUp() {
        createRequest = new PropertyCreateRequest();

        createRequest.setPropertyName("Test Hotel");
        createRequest.setPropertyType(PropertyType.HOTEL);
        createRequest.setAddress("Test Address");
        createRequest.setCity("Kolkata");
        createRequest.setState("West Bengal");
        createRequest.setPostalCode("700001");
        createRequest.setLatitude(22.5726);
        createRequest.setLongitude(88.3639);
    }

    private void authenticateLandlord(String userId, boolean locked) {
        authenticateLandlord(
                userId,
                locked,
                LandlordVerificationStatus.VERIFIED
        );
    }

    private void authenticateLandlord(
            String userId,
            boolean locked,
            LandlordVerificationStatus verificationStatus) {

        User landlord = new User(
                "Test Landlord",
                "landlord@example.com",
                "9876543210",
                "password",
                UserRole.LANDLORD
        );

        landlord.setId(userId);
        landlord.setEmailVerified(true);
        landlord.setPhoneVerified(true);

        LandlordProfile profile =
                new LandlordProfile(userId, "INDIVIDUAL");

        profile.setVerificationStatus(verificationStatus);
        profile.setProfileLocked(locked);

        when(userRepository.findById(userId))
                .thenReturn(Optional.of(landlord));

        when(landlordProfileRepository.findByUserId(userId))
                .thenReturn(Optional.of(profile));
    }

    @Test
    void shouldRejectTenantCreatingProperty() {
        User tenant = new User(
                "Test Tenant",
                "tenant@example.com",
                "9876543211",
                "password",
                UserRole.TENANT
        );

        when(userRepository.findById("tenant-1"))
                .thenReturn(Optional.of(tenant));

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> propertyService.createProperty(
                        "tenant-1",
                        createRequest
                )
        );

        assertEquals(HttpStatus.FORBIDDEN, exception.getStatusCode());

        verifyNoInteractions(landlordProfileRepository);
        verify(propertyRepository, never()).save(any(Property.class));
    }

    @Test
    void shouldAllowPendingLandlordWithVerifiedContactsCreatingProperty() {
        authenticateLandlord(
                "landlord-1",
                false,
                LandlordVerificationStatus.PENDING
        );

        when(propertyRepository.save(any(Property.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        propertyService.createProperty("landlord-1", createRequest);

        verify(propertyRepository).save(argThat(property ->
                "landlord-1".equals(property.getLandlordId())
                        && property.getVerificationStatus()
                        == PropertyVerificationStatus.PENDING
                        && Boolean.FALSE.equals(property.getLiveSession())
                        && Long.valueOf(0L).equals(property.getWriteRevision())
        ));
    }

    @Test
    void shouldRejectLandlordWithUnverifiedEmail() {
        User landlord = new User(
                "Test Landlord",
                "landlord@example.com",
                "9876543210",
                "password",
                UserRole.LANDLORD
        );

        landlord.setEmailVerified(false);
        landlord.setPhoneVerified(true);

        when(userRepository.findById("landlord-1"))
                .thenReturn(Optional.of(landlord));

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> propertyService.createProperty("landlord-1", createRequest)
        );

        assertEquals(HttpStatus.FORBIDDEN, exception.getStatusCode());
        verifyNoInteractions(landlordProfileRepository);
        verify(propertyRepository, never()).save(any(Property.class));
    }

    @Test
    void shouldRejectLandlordWithUnverifiedPhone() {
        User landlord = new User(
                "Test Landlord",
                "landlord@example.com",
                "9876543210",
                "password",
                UserRole.LANDLORD
        );

        landlord.setEmailVerified(true);
        landlord.setPhoneVerified(false);

        when(userRepository.findById("landlord-1"))
                .thenReturn(Optional.of(landlord));

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> propertyService.createProperty("landlord-1", createRequest)
        );

        assertEquals(HttpStatus.FORBIDDEN, exception.getStatusCode());
        verifyNoInteractions(landlordProfileRepository);
        verify(propertyRepository, never()).save(any(Property.class));
    }

    @Test
    void shouldRejectLockedLandlordCreatingProperty() {
        authenticateLandlord("landlord-1", true);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> propertyService.createProperty(
                        "landlord-1",
                        createRequest
                )
        );

        assertEquals(HttpStatus.FORBIDDEN, exception.getStatusCode());

        verify(propertyRepository, never()).save(any(Property.class));
    }

    @Test
    void shouldAllowVerifiedUnlockedLandlordCreatingProperty() {
        authenticateLandlord("landlord-1", false);

        when(propertyRepository.save(any(Property.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        propertyService.createProperty("landlord-1", createRequest);

        verify(propertyRepository).save(argThat(property ->
                "landlord-1".equals(property.getLandlordId())
                        && property.getVerificationStatus()
                        == PropertyVerificationStatus.PENDING
                        && Boolean.FALSE.equals(property.getLiveSession())
                        && Long.valueOf(0L).equals(property.getWriteRevision())
        ));
    }

    @Test
    void shouldPreventLandlordUpdatingAnotherLandlordsProperty() {
        authenticateLandlord("landlord-A", false);

        when(propertyRepository.findByIdAndLandlordId(
                "property-B",
                "landlord-A"
        )).thenReturn(Optional.empty());

        PropertyUpdateRequest updateRequest =
                new PropertyUpdateRequest();

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> propertyService.updateProperty(
                        "landlord-A",
                        "property-B",
                        updateRequest
                )
        );

        assertEquals(HttpStatus.NOT_FOUND, exception.getStatusCode());

        verify(propertyRepository, never()).save(any(Property.class));
    }

    @Test
    void shouldRejectLocationChangeForVerifiedProperty() {
        authenticateLandlord("landlord-1", false);

        Property property = new Property(
                "landlord-1",
                "Test Hotel",
                PropertyType.HOTEL
        );

        property.setId("property-1");
        property.setVerificationStatus(PropertyVerificationStatus.VERIFIED);
        property.setAddress("Original Address");
        property.setCity("Kolkata");
        property.setState("West Bengal");
        property.setPostalCode("700001");
        property.setLatitude(22.5726);
        property.setLongitude(88.3639);

        when(propertyRepository.findByIdAndLandlordId(
                "property-1", "landlord-1"
        )).thenReturn(Optional.of(property));

        PropertyUpdateRequest request = new PropertyUpdateRequest();
        request.setPropertyName("Test Hotel Updated");
        request.setPropertyType(PropertyType.HOTEL);
        request.setAddress("Different Address");
        request.setCity("Kolkata");
        request.setState("West Bengal");
        request.setPostalCode("700001");
        request.setLatitude(22.5726);
        request.setLongitude(88.3639);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> propertyService.updateProperty(
                        "landlord-1", "property-1", request
                )
        );

        assertEquals(HttpStatus.CONFLICT, exception.getStatusCode());
        assertEquals("Original Address", property.getAddress());
        verify(propertyRepository, never()).save(any(Property.class));
    }

    @Test
    void shouldPreserveLocationLockWhenOwnerEditsOtherDetails() {
        authenticateLandlord("landlord-1", false);

        Property property = new Property(
                "landlord-1",
                "Test Hotel",
                PropertyType.HOTEL
        );

        property.setId("property-1");
        property.setVerificationStatus(PropertyVerificationStatus.VERIFIED);
        property.setAddress("Original Address");
        property.setCity("Kolkata");
        property.setState("West Bengal");
        property.setPostalCode("700001");
        property.setLatitude(22.5726);
        property.setLongitude(88.3639);

        when(propertyRepository.findByIdAndLandlordId(
                "property-1", "landlord-1"
        )).thenReturn(Optional.of(property));

        when(mongoTemplate.findAndModify(
                any(Query.class),
                any(Update.class),
                any(FindAndModifyOptions.class),
                eq(Property.class)
        )).thenReturn(property);

        PropertyUpdateRequest request = new PropertyUpdateRequest();
        request.setPropertyName("Updated Hotel Name");
        request.setPropertyType(PropertyType.HOTEL);
        request.setAddress("Original Address");
        request.setCity("Kolkata");
        request.setState("West Bengal");
        request.setPostalCode("700001");
        request.setLatitude(22.5726);
        request.setLongitude(88.3639);

        propertyService.updateProperty("landlord-1", "property-1", request);

        assertEquals("Original Address", property.getAddress());
        assertTrue(property.isLocationVerified());
        assertTrue(property.isLocationLocked());
        assertEquals(
                PropertyVerificationStatus.PENDING,
                property.getVerificationStatus()
        );
        verify(mongoTemplate).findAndModify(
                argThat(query ->
                        "property-1".equals(
                                query.getQueryObject().get("_id"))
                        && query.getQueryObject().containsKey(
                                "writeRevision")
                        && query.getQueryObject().get(
                                "writeRevision") == null),
                argThat(update -> update.getUpdateObject().equals(
                        new Update()
                        .set("propertyName", property.getPropertyName())
                        .set("propertyType", property.getPropertyType())
                        .set("description", property.getDescription())
                        .set("address", property.getAddress())
                        .set("city", property.getCity())
                        .set("state", property.getState())
                        .set("postalCode", property.getPostalCode())
                        .set("latitude", property.getLatitude())
                        .set("longitude", property.getLongitude())
                        .set("location", property.getLocation())
                        .set("nightlyPrice", property.getNightlyPrice())
                        .set("hourlyStayAvailable", property.isHourlyStayAvailable())
                        .set("dailyStayAvailable", property.isDailyStayAvailable())
                        .set("roomPhotos", property.getRoomPhotos())
                        .set("roomDescription", property.getRoomDescription())
                        .set("amenities", property.getAmenities())
                        .set("verificationStatus", property.getVerificationStatus())
                        .set("locationVerified", property.isLocationVerified())
                        .set("locationLocked", property.isLocationLocked())
                        .set("reviewedAt", property.getReviewedAt())
                        .set("reviewedBy", property.getReviewedBy())
                        .set("rejectionReason", property.getRejectionReason())
                        .set("updatedAt", property.getUpdatedAt())
                        .set("writeRevision", 1L)
                                .getUpdateObject())),
                any(FindAndModifyOptions.class),
                eq(Property.class)
        );

        verify(propertyRepository, never())
                .save(any(Property.class));
    }
}