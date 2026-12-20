package com.onlyrooms.property.entity;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

@Document(collection = "property_session_activity_logs")
public record PropertySessionEvent(

        @Id String operationId,

        String propertyId,
        String landlordId,
        String sessionId,

        boolean previousState,
        boolean newState,

        Instant occurredAt,
        long transitionRevision

) {
}
