package com.onlyrooms.customer.entity;

import com.onlyrooms.customer.dto.CustomerRequestDtos.SupportStatus;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.List;

@Document(collection = "customer_support_requests")
public record CustomerSupportRequest(
        @Id String id, String requestId, String requesterId, String requesterName,
        String subject, String message, SupportStatus status,
        Instant createdAt, Instant updatedAt, long revision, List<Activity> activity) {

    public record Activity(String actorId, SupportStatus status, Instant occurredAt, String reply) { }
}
