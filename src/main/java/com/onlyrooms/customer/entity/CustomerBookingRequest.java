package com.onlyrooms.customer.entity;

import com.onlyrooms.customer.dto.CustomerRequestDtos.BookingStatus;
import com.onlyrooms.customer.dto.CustomerRequestDtos.StayType;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;
import org.springframework.data.mongodb.core.mapping.FieldType;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** A request to the host, not a payment or an inventory reservation. */
@Document(collection = "customer_booking_requests")
public record CustomerBookingRequest(
        @Id String id, String requestId, String requesterId, String requesterName,
        String landlordId, String propertyId, String propertyName, StayType stayType,
        Instant startsAt, Instant endsAt, int guests, String note,
        BookingStatus status,
        @Field(targetType = FieldType.DECIMAL128) BigDecimal nightlyPriceSnapshot, String currency,
        Instant createdAt, Instant updatedAt, long revision, List<Activity> activity) {

    public record Activity(String actorId, BookingStatus status, Instant occurredAt) { }
}
