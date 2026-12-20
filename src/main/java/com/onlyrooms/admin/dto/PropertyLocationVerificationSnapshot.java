package com.onlyrooms.admin.dto;

import com.onlyrooms.property.dto.PropertyResponse;
import com.onlyrooms.property.entity.Property;

/** The exact location the administrator must inspect before confirming. */
public record PropertyLocationVerificationSnapshot(
        String propertyId,
        String landlordId,
        String propertyName,
        String address,
        String city,
        String state,
        String postalCode,
        Double latitude,
        Double longitude,
        long expectedRevision,
        boolean locationVerified,
        boolean locationLocked,
        boolean requiresConfirmation,
        PropertyResponse property) {

    public static PropertyLocationVerificationSnapshot from(Property property) {
        return new PropertyLocationVerificationSnapshot(
                property.getId(),
                property.getLandlordId(),
                property.getPropertyName(),
                property.getAddress(),
                property.getCity(),
                property.getState(),
                property.getPostalCode(),
                property.getLatitude(),
                property.getLongitude(),
                property.getWriteRevision() == null
                        ? 0L : property.getWriteRevision(),
                property.isLocationVerified(),
                property.isLocationLocked(),
                !property.isLocationVerified() || !property.isLocationLocked(),
                new PropertyResponse(property)
        );
    }
}
