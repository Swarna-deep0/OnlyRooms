package com.onlyrooms.property.service;

import com.onlyrooms.landlord.entity.LandlordProfile;
import com.onlyrooms.landlord.entity.LandlordVerificationStatus;
import com.onlyrooms.landlord.repository.LandlordProfileRepository;
import com.onlyrooms.property.dto.PropertyUpdateRequest;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertyVerificationStatus;
import com.onlyrooms.property.repository.PropertyRepository;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PropertyLocationLockRegressionTest {

    @Test
    void pendingReplacementLocationCannotBeEditedDirectly() {

        PropertyRepository properties =
                mock(PropertyRepository.class);

        LandlordProfileRepository profiles =
                mock(LandlordProfileRepository.class);

        UserRepository users =
                mock(UserRepository.class);

        MongoTemplate mongo =
                mock(MongoTemplate.class);

        User landlord = mock(User.class);

        when(landlord.getRole())
                .thenReturn(UserRole.LANDLORD);

        when(users.findById("landlord-1"))
                .thenReturn(Optional.of(landlord));

        LandlordProfile profile = mock(LandlordProfile.class);

        when(profile.getVerificationStatus())
                .thenReturn(LandlordVerificationStatus.VERIFIED);

        when(profile.isProfileLocked())
                .thenReturn(false);

        when(profiles.findByUserId("landlord-1"))
                .thenReturn(Optional.of(profile));

        Property property = new Property();

        property.setId("property-1");
        property.setLandlordId("landlord-1");
        property.setAddress("Approved replacement address");
        property.setCity("Kolkata");
        property.setState("West Bengal");
        property.setPostalCode("700001");
        property.setLatitude(22.5726);
        property.setLongitude(88.3639);

        property.setVerificationStatus(
                PropertyVerificationStatus.PENDING
        );

        property.setLocationVerified(false);
        property.setLocationLocked(true);
        property.setLiveSession(false);

        when(properties.findByIdAndLandlordId(
                "property-1", "landlord-1"
        )).thenReturn(Optional.of(property));

        PropertyUpdateRequest request =
                mock(PropertyUpdateRequest.class);

        when(request.getAddress())
                .thenReturn("Unauthorized changed address");

        when(request.getCity())
                .thenReturn("Kolkata");

        when(request.getState())
                .thenReturn("West Bengal");

        when(request.getPostalCode())
                .thenReturn("700001");

        when(request.getLatitude())
                .thenReturn(22.5726);

        when(request.getLongitude())
                .thenReturn(88.3639);

        PropertyService service = new PropertyService(
                properties,
                profiles,
                users,
                mongo
        );

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> service.updateProperty(
                        "landlord-1",
                        "property-1",
                        request
                )
        );

        assertEquals(
                HttpStatus.CONFLICT,
                error.getStatusCode()
        );

        assertEquals(
                "Approved replacement address",
                property.getAddress()
        );

        verify(properties, never())
                .save(any(Property.class));

        verifyNoInteractions(mongo);
    }
}
