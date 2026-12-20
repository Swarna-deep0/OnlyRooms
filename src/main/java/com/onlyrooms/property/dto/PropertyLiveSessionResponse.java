package com.onlyrooms.property.dto;

import com.onlyrooms.property.entity.Property;

import java.time.Instant;

public record PropertyLiveSessionResponse(
        String propertyId,
        boolean live,
        boolean activityPending,
        Instant startedAt,
        Instant endedAt,
        Instant updatedAt,
        PropertyResponse property,
        boolean locationVerified,
        boolean locationLocked
) {

    public PropertyLiveSessionResponse(
            String propertyId,
            boolean live,
            boolean activityPending,
            Instant startedAt,
            Instant endedAt,
            Instant updatedAt) {

        this(
                propertyId,
                live,
                activityPending,
                startedAt,
                endedAt,
                updatedAt,
                null,
                false,
                false
        );
    }


    public static PropertyLiveSessionResponse from(
            Property property) {

        return new PropertyLiveSessionResponse(
                property.getId(),
                property.isSessionLive(),
                property.getPendingSessionEvent() != null
                        || property.getPendingSessionEndEvent() != null,
                property.getLiveSessionStartedAt(),
                property.getLiveSessionEndedAt(),
                property.getLiveSessionUpdatedAt(),
                new PropertyResponse(property),
                property.isLocationVerified(),
                property.isLocationLocked()
        );
    }
}
