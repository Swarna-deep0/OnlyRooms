package com.onlyrooms.property.service;

import com.onlyrooms.property.entity.LocationChangeRequest;
import com.onlyrooms.property.entity.LocationChangeRequestStatus;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.repository.LocationChangeRequestRepository;

import java.util.Objects;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public class PropertyLocationReservationService {

    private final PropertyAtomicWriter atomicWriter;

    private final LocationChangeRequestRepository requestRepository;

    public PropertyLocationReservationService(
            PropertyAtomicWriter atomicWriter,
            LocationChangeRequestRepository requestRepository) {

        this.atomicWriter = atomicWriter;
        this.requestRepository = requestRepository;
    }

    Property reserve(
            Property snapshot,
            LocationChangeRequest request) {

        Objects.requireNonNull(snapshot, "Property is required");
        Objects.requireNonNull(request, "Location request is required");

        if (request.getId() == null
                || request.getId().isBlank()
                || !Objects.equals(
                        snapshot.getId(), request.getPropertyId())
                || !Objects.equals(
                        snapshot.getLandlordId(),
                        request.getLandlordId())
                || request.getStatus()
                        != LocationChangeRequestStatus.PENDING) {

            throw new IllegalArgumentException(
                    "Invalid location reservation"
            );
        }

        if (snapshot.isArchived()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Archived properties cannot change location"
            );
        }

        if (snapshot.isSessionLive()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Switch the property OFF before requesting a location change"
            );
        }

        if (snapshot.getPendingLocationReservation() != null) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "A location review is already reserved"
            );
        }

        return atomicWriter.update(
                snapshot,
                new Update().set(
                        "pendingLocationReservation",
                        request
                )
        );
    }

    LocationChangeRequest publish(Property reservedProperty) {

        LocationChangeRequest request =
                reservedProperty.getPendingLocationReservation();

        if (request == null) {
            throw new IllegalStateException(
                    "No pending location reservation"
            );
        }

        if (!Objects.equals(
                    reservedProperty.getId(),
                    request.getPropertyId())
                || !Objects.equals(
                    reservedProperty.getLandlordId(),
                    request.getLandlordId())) {

            throw new IllegalStateException(
                    "Location reservation ownership mismatch"
            );
        }

        try {

            // Insert rather than replace an existing request.
            return requestRepository.insert(request);

        } catch (DuplicateKeyException duplicate) {

            LocationChangeRequest existing =
                    requestRepository.findById(request.getId())
                            .orElse(null);

            if (existing == null
                    || !sameRequest(existing, request)) {

                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Location request conflicts with an existing review",
                        duplicate
                );
            }

            // The same request was already inserted.
            return existing;
        }
    }

    boolean sameRequest(
            LocationChangeRequest first,
            LocationChangeRequest second) {

        return Objects.equals(first.getId(), second.getId())
                && Objects.equals(
                        first.getPropertyId(), second.getPropertyId())
                && Objects.equals(
                        first.getLandlordId(), second.getLandlordId())
                && Objects.equals(
                        first.getAddress(), second.getAddress())
                && Objects.equals(
                        first.getCity(), second.getCity())
                && Objects.equals(
                        first.getState(), second.getState())
                && Objects.equals(
                        first.getPostalCode(), second.getPostalCode())
                && Objects.equals(
                        first.getLatitude(), second.getLatitude())
                && Objects.equals(
                        first.getLongitude(), second.getLongitude())
                && Objects.equals(
                        first.getReason(), second.getReason());
    }
}
