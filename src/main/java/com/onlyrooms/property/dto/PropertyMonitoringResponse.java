package com.onlyrooms.property.dto;

import com.onlyrooms.property.entity.Property;

public record PropertyMonitoringResponse(

        PropertyResponse property,
        boolean live,
        boolean activityPending,
        boolean locationReviewPending

) {

    public static PropertyMonitoringResponse from(
            Property property) {

        return new PropertyMonitoringResponse(

                new PropertyResponse(property),

                property.isSessionLive(),

                property.getPendingSessionEvent() != null
                        || property.getPendingSessionEndEvent() != null,

                property.getPendingLocationReservation() != null
                        || property.getPendingLocationDecision() != null
        );
    }
}
