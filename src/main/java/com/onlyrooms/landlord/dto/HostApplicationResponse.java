package com.onlyrooms.landlord.dto;

import com.onlyrooms.landlord.entity.HostApplication;
import com.onlyrooms.landlord.entity.HostApplicationStatus;
import com.onlyrooms.landlord.entity.LandlordProfile;
import com.onlyrooms.landlord.entity.LandlordVerificationStatus;
import java.time.LocalDateTime;

public record HostApplicationResponse(
        String id, long revision, String landlordId, String fullName,
        String landlordType, String address, String city, String state,
        String postalCode, HostApplicationStatus status,
        LocalDateTime submittedAt, LocalDateTime reviewedAt,
        String rejectionReason, LandlordVerificationStatus profileVerificationStatus,
        boolean auditPending, String mode) {

    public static HostApplicationResponse from(LandlordProfile profile) {
        HostApplication application = profile.getHostApplication();
        return new HostApplicationResponse(application.id(), application.revision(),
                profile.getUserId(), application.fullName(), application.landlordType(),
                application.address(), application.city(), application.state(),
                application.postalCode(), application.status(), application.submittedAt(),
                application.reviewedAt(), application.rejectionReason(),
                profile.getVerificationStatus(), application.auditPending(),
                "DEMO_MANUAL_REVIEW");
    }
}
