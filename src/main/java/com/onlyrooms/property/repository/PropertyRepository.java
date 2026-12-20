package com.onlyrooms.property.repository;

import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertyVerificationStatus;

import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.mongodb.repository.Query;

import java.util.List;
import java.util.Optional;

public interface PropertyRepository extends MongoRepository<Property, String> {

    // Retrieve all properties owned by a landlord.
    List<Property> findByLandlordIdOrderByCreatedAtDesc(String landlordId);

    // Find a specific property belonging to a particular landlord.
    Optional<Property> findByIdAndLandlordId(String id, String landlordId);

    // Retrieve properties awaiting admin review or having another verification status.
    List<Property> findByVerificationStatusOrderByCreatedAtAsc(
            PropertyVerificationStatus verificationStatus
    );

    List<Property> findByVerificationStatusOrderByCreatedAtDesc(
            PropertyVerificationStatus verificationStatus
    );

    // Admin catalogue: verified non-archived properties
    // and all suspended properties requiring admin management.
    @Query(
            value = """
                    {
                        '$or': [
                            {
                                'verificationStatus': 'VERIFIED',
                                'archived': { '$ne': true }
                            },
                            {
                                'adminSuspended': true
                            }
                        ]
                    }
                    """,
            sort = "{ 'createdAt': -1 }"
    )
    List<Property> findAdminHostedProperties();
}
