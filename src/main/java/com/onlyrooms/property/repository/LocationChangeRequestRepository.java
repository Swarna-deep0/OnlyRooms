package com.onlyrooms.property.repository;

import com.onlyrooms.property.entity.LocationChangeRequest;
import com.onlyrooms.property.entity.LocationChangeRequestStatus;

import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;

public interface LocationChangeRequestRepository
        extends MongoRepository<LocationChangeRequest, String> {

    boolean existsByPropertyIdAndStatus(
            String propertyId,
            LocationChangeRequestStatus status
    );

    List<LocationChangeRequest> findByPropertyIdAndLandlordIdOrderBySubmittedAtDesc(
            String propertyId,
            String landlordId
    );

    List<LocationChangeRequest> findByStatusOrderBySubmittedAtAsc(
            LocationChangeRequestStatus status
    );
}