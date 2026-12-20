
package com.onlyrooms.property.service;

import com.onlyrooms.landlord.repository.LandlordProfileRepository;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertyType;
import com.onlyrooms.property.entity.PropertyVerificationStatus;
import com.onlyrooms.property.entity.PropertyStatus;
import com.onlyrooms.property.entity.PropertyAvailabilityStatus;
import com.onlyrooms.property.repository.PropertyRepository;
import com.onlyrooms.user.repository.UserRepository;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(org.mockito.junit.jupiter.MockitoExtension.class)
class PropertyServicePublicVisibilityTest {

    @org.mockito.Mock
    private PropertyRepository propertyRepository;

    @org.mockito.Mock
    private LandlordProfileRepository landlordProfileRepository;

    @org.mockito.Mock
    private UserRepository userRepository;

    @org.mockito.Mock
    private MongoTemplate mongoTemplate;

    @org.mockito.InjectMocks
    private PropertyService propertyService;

    @Test
    void shouldHideAdminSuspendedPropertyFromPublicDetails() {
        Property property = new Property(
                "landlord-1",
                "Suspended Hotel",
                PropertyType.HOTEL
        );
        property.setId("property-1");
        property.setVerificationStatus(PropertyVerificationStatus.VERIFIED);
        property.setStatus(PropertyStatus.ACTIVE);
        property.setAvailabilityStatus(PropertyAvailabilityStatus.AVAILABLE);
        property.setArchived(false);
        property.setAdminSuspended(true);

        when(propertyRepository.findById("property-1"))
                .thenReturn(Optional.of(property));

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> propertyService.getPublicPropertyById("property-1")
        );

        assertEquals(HttpStatus.NOT_FOUND, exception.getStatusCode());
    }

    @Test
    void shouldExcludeAdminSuspendedPropertiesFromNearbySearch() {
        when(mongoTemplate.find(any(Query.class), eq(Property.class)))
                .thenReturn(List.of());

        propertyService.findNearbyProperties(
                22.5726,
                88.3639,
                5,
                false,
                false
        );

        ArgumentCaptor<Query> queryCaptor =
                ArgumentCaptor.forClass(Query.class);

        verify(mongoTemplate).find(
                queryCaptor.capture(),
                eq(Property.class)
        );

        Document queryDocument =
                queryCaptor.getValue().getQueryObject();

        Document suspensionCriteria =
                (Document) queryDocument.get("adminSuspended");

        assertNotNull(suspensionCriteria);
        assertEquals(Boolean.TRUE, suspensionCriteria.get("$ne"));
    }
    @Test
    void shouldRejectNearbySearchRadiusAbove25Km() {
        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> propertyService.findNearbyProperties(
                        22.5726,
                        88.3639,
                        26,
                        false,
                        false
                )
        );

        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatusCode());
        verifyNoInteractions(mongoTemplate);
    }

    @Test
    void shouldAcceptMaximumNearbySearchRadiusOf25Km() {
        when(mongoTemplate.find(any(Query.class), eq(Property.class)))
                .thenReturn(List.of());

        assertTrue(propertyService.findNearbyProperties(
                22.5726,
                88.3639,
                25,
                false,
                false
        ).isEmpty());

        verify(mongoTemplate).find(any(Query.class), eq(Property.class));
    }

    @Test
    void shouldExposeEligiblePropertyAfterSuspensionIsCleared() {
        Property property = new Property(
                "landlord-1",
                "Restored Hotel",
                PropertyType.HOTEL
        );

        property.setId("property-1");
        property.setVerificationStatus(PropertyVerificationStatus.VERIFIED);
        property.setStatus(PropertyStatus.ACTIVE);
        property.setAvailabilityStatus(PropertyAvailabilityStatus.AVAILABLE);
        property.setArchived(false);
        property.setAdminSuspended(true);

        when(propertyRepository.findById("property-1"))
                .thenReturn(Optional.of(property));

        assertThrows(
                ResponseStatusException.class,
                () -> propertyService.getPublicPropertyById("property-1")
        );

        property.setAdminSuspended(false);

        var response = propertyService.getPublicPropertyById("property-1");

        assertEquals("property-1", response.getId());
        assertEquals("Restored Hotel", response.getPropertyName());
    }

    @Test
    void shouldKeepUnverifiedPropertyHiddenAfterSuspensionIsCleared() {
        Property property = new Property(
                "landlord-1",
                "Pending Hotel",
                PropertyType.HOTEL
        );

        property.setId("property-1");
        property.setVerificationStatus(PropertyVerificationStatus.PENDING);
        property.setAdminSuspended(false);

        when(propertyRepository.findById("property-1"))
                .thenReturn(Optional.of(property));

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> propertyService.getPublicPropertyById("property-1")
        );

        assertEquals(HttpStatus.NOT_FOUND, exception.getStatusCode());
    }

    @Test
    void shouldKeepArchivedPropertyHiddenAfterSuspensionIsCleared() {
        Property property = new Property(
                "landlord-1",
                "Archived Hotel",
                PropertyType.HOTEL
        );

        property.setId("property-1");
        property.setVerificationStatus(PropertyVerificationStatus.VERIFIED);
        property.setStatus(PropertyStatus.ACTIVE);
        property.setAvailabilityStatus(PropertyAvailabilityStatus.AVAILABLE);
        property.setArchived(true);
        property.setAdminSuspended(false);

        when(propertyRepository.findById("property-1"))
                .thenReturn(Optional.of(property));

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> propertyService.getPublicPropertyById("property-1")
        );

        assertEquals(HttpStatus.NOT_FOUND, exception.getStatusCode());
    }

    @Test
    void shouldRejectNonFiniteSearchParameters() {

        double[] invalidValues = {
                Double.NaN,
                Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY
        };

        for (double invalid : invalidValues) {

            double[][] requests = {
                    {invalid, 88.3639, 5},
                    {22.5726, invalid, 5},
                    {22.5726, 88.3639, invalid}
            };

            for (double[] request : requests) {

                ResponseStatusException error = assertThrows(
                        ResponseStatusException.class,
                        () -> propertyService.findNearbyProperties(
                                request[0],
                                request[1],
                                request[2],
                                false,
                                false
                        )
                );

                assertEquals(
                        HttpStatus.BAD_REQUEST,
                        error.getStatusCode()
                );
            }
        }

        verifyNoInteractions(mongoTemplate);
    }

}
