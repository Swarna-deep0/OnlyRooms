package com.onlyrooms.property.service;

import com.onlyrooms.property.entity.LocationChangeRequest;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.repository.LocationChangeRequestRepository;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PropertyLocationReservationServiceTest {

    private LocationChangeRequestRepository repository;
    private PropertyAtomicWriter writer;

    private PropertyLocationReservationService service;

    private Property property;
    private LocationChangeRequest request;

    @BeforeEach
    void setUp() {

        repository = mock(
                LocationChangeRequestRepository.class
        );

        writer = mock(PropertyAtomicWriter.class);

        service = new PropertyLocationReservationService(
                writer,
                repository
        );

        request = new LocationChangeRequest(
                "property-1",
                "landlord-1",
                "New address",
                "Howrah",
                "West Bengal",
                "711101",
                22.5958,
                88.2636,
                "Location correction"
        );

        request.setId("request-1");

        property = new Property();
        property.setId("property-1");
        property.setLandlordId("landlord-1");
        property.setLiveSession(false);
        property.setPendingLocationReservation(request);
    }

    @Test
    void publicationInsertsRatherThanReplacesRequest() {

        when(repository.insert(request))
                .thenReturn(request);

        assertSame(request, service.publish(property));

        verify(repository).insert(request);

        verify(repository, never())
                .save(any(LocationChangeRequest.class));

        verifyNoInteractions(writer);
    }

    @Test
    void identicalPreviouslyInsertedRequestIsIdempotent() {

        when(repository.insert(request))
                .thenThrow(
                        new DuplicateKeyException("Existing request")
                );

        when(repository.findById("request-1"))
                .thenReturn(Optional.of(request));

        assertSame(request, service.publish(property));

        verify(repository, never())
                .save(any(LocationChangeRequest.class));

        verifyNoInteractions(writer);
    }

    @Test
    void unrelatedDuplicateRequestIsRejected() {

        when(repository.insert(request))
                .thenThrow(
                        new DuplicateKeyException("Pending request conflict")
                );

        when(repository.findById("request-1"))
                .thenReturn(Optional.empty());

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> service.publish(property)
        );

        assertEquals(
                HttpStatus.CONFLICT,
                error.getStatusCode()
        );

        assertSame(
                request,
                property.getPendingLocationReservation()
        );

        verifyNoInteractions(writer);
    }

    @Test
    void mismatchedReservationOwnershipCannotBePublished() {

        property.setLandlordId("another-landlord");

        assertThrows(
                IllegalStateException.class,
                () -> service.publish(property)
        );

        verifyNoInteractions(repository, writer);
    }
}
