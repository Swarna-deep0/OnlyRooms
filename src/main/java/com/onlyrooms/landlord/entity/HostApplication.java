package com.onlyrooms.landlord.entity;

import java.time.LocalDateTime;

/** An administrator-reviewed demo application, not identity verification. */
public record HostApplication(
        String applicationId,
        long revision,
        HostApplicationStatus status,
        String fullName,
        String landlordType,
        String address,
        String city,
        String state,
        String postalCode,
        LocalDateTime submittedAt,
        LocalDateTime reviewedAt,
        String reviewedBy,
        String rejectionReason,
        boolean auditPending) {

    public String id() { return applicationId; }

    public HostApplication decision(
            HostApplicationStatus nextStatus, String administratorId,
            String reason, LocalDateTime now) {
        return new HostApplication(applicationId, revision + 1, nextStatus, fullName,
                landlordType, address, city, state, postalCode, submittedAt,
                now, administratorId, reason, true);
    }

    public HostApplication auditRecorded() {
        return new HostApplication(applicationId, revision, status, fullName,
                landlordType, address, city, state, postalCode, submittedAt,
                reviewedAt, reviewedBy, rejectionReason, false);
    }
}
