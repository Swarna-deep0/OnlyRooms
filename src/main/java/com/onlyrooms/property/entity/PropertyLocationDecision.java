package com.onlyrooms.property.entity;

import java.time.LocalDateTime;

public record PropertyLocationDecision(

        String requestId,
        String operationId,
        String adminId,
        String propertyName,

        LocationChangeRequestStatus outcome,

        String reason,
        String details,

        LocalDateTime reviewedAt

) {

    public String action() {

        return outcome == LocationChangeRequestStatus.APPROVED
                ? "LOCATION_CHANGE_APPROVAL"
                : "LOCATION_CHANGE_REJECTION";
    }
}
