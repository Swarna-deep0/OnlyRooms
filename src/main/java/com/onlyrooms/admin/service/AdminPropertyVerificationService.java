package com.onlyrooms.admin.service;

import org.springframework.data.mongodb.core.query.Update;
import com.onlyrooms.property.service.PropertyAtomicWriter;
import com.onlyrooms.admin.dto.PropertyReviewRequest;
import com.onlyrooms.admin.dto.PropertySuspensionRequest;
import com.onlyrooms.property.dto.PropertyResponse;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertyVerificationStatus;
import com.onlyrooms.property.repository.PropertyRepository;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AdminPropertyVerificationService {

    private final PropertyRepository propertyRepository;
    private final AdminAuditLogService auditLogService;
    private final PropertyAtomicWriter atomicWriter;

    public AdminPropertyVerificationService(
            PropertyRepository propertyRepository,
            AdminAuditLogService auditLogService,
            PropertyAtomicWriter atomicWriter) {
        this.propertyRepository = propertyRepository;
        this.auditLogService = auditLogService;
        this.atomicWriter = atomicWriter;
    }

    public List<PropertyResponse> getPendingProperties() {
        return propertyRepository
                .findByVerificationStatusOrderByCreatedAtAsc(PropertyVerificationStatus.PENDING)
                .stream()
                .map(PropertyResponse::new)
                .toList();
    }

    public PropertyResponse approveProperty(String propertyId, String adminId) {
        Property property = findProperty(propertyId);
        validatePending(property);

        String action = "PROPERTY_APPROVAL";
        String details = "Admin approved property verification.";

        String operationId = auditLogService.begin(
                adminId,
                action,
                property.getId(),
                property.getPropertyName(),
                property.getLandlordId(),
                null,
                null,
                details
        );

        LocalDateTime now = LocalDateTime.now();
        property.setVerificationStatus(PropertyVerificationStatus.VERIFIED);
        property.setLocationVerified(true);
        property.setLocationLocked(true);
        property.setReviewedAt(now);
        property.setReviewedBy(adminId);
        property.setRejectionReason(null);
        property.setUpdatedAt(now);

        Property savedProperty = saveWithAudit(
                property,
                new Update()
                    .set("verificationStatus", property.getVerificationStatus())
                    .set("locationVerified", property.isLocationVerified())
                    .set("locationLocked", property.isLocationLocked())
                    .set("reviewedAt", property.getReviewedAt())
                    .set("reviewedBy", property.getReviewedBy())
                    .set("rejectionReason", property.getRejectionReason())
                    .set("updatedAt", property.getUpdatedAt()),
                operationId, adminId, action, null, null, details
        );

        return new PropertyResponse(savedProperty);
    }

    public PropertyResponse rejectProperty(
            String propertyId,
            String adminId,
            PropertyReviewRequest request) {

        Property property = findProperty(propertyId);
        validatePending(property);

        String reason = validateAndTrimReason(
                request == null ? null : request.getRejectionReason(),
                "Rejection reason"
        );

        String action = "PROPERTY_REJECTION";
        String details = "Admin rejected property verification.";

        String operationId = auditLogService.begin(
                adminId,
                action,
                property.getId(),
                property.getPropertyName(),
                property.getLandlordId(),
                null,
                reason,
                details
        );

        LocalDateTime now = LocalDateTime.now();
        property.setVerificationStatus(PropertyVerificationStatus.REJECTED);
        property.setReviewedAt(now);
        property.setReviewedBy(adminId);
        property.setRejectionReason(reason);
        property.setUpdatedAt(now);

        Property savedProperty = saveWithAudit(
                property,
                new Update()
                    .set("verificationStatus", property.getVerificationStatus())
                    .set("reviewedAt", property.getReviewedAt())
                    .set("reviewedBy", property.getReviewedBy())
                    .set("rejectionReason", property.getRejectionReason())
                    .set("updatedAt", property.getUpdatedAt()),
                operationId, adminId, action, null, reason, details
        );

        return new PropertyResponse(savedProperty);
    }

    public PropertyResponse suspendProperty(
            String propertyId,
            String adminId,
            PropertySuspensionRequest request) {

        Property property = findProperty(propertyId);

        if (property.isArchived()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Archived properties cannot be suspended"
            );
        }

        if (property.isAdminSuspended()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Property is already suspended"
            );
        }

        String reason = validateAndTrimReason(
                request == null ? null : request.getReason(),
                "Suspension reason"
        );

        String action = "PROPERTY_SUSPENSION";
        String details = "Admin suspended this individual property.";

        String operationId = auditLogService.begin(
                adminId,
                action,
                property.getId(),
                property.getPropertyName(),
                property.getLandlordId(),
                null,
                reason,
                details
        );

        LocalDateTime now = LocalDateTime.now();
        property.setAdminSuspended(true);
        property.setAdminSuspendedAt(now);
        property.setAdminSuspendedBy(adminId);
        property.setAdminSuspensionReason(reason);
        property.setUpdatedAt(now);

        Property savedProperty = saveWithAudit(
                property,
                new Update()
                    .set("adminSuspended", property.isAdminSuspended())
                    .set("adminSuspendedAt", property.getAdminSuspendedAt())
                    .set("adminSuspendedBy", property.getAdminSuspendedBy())
                    .set("adminSuspensionReason", property.getAdminSuspensionReason())
                    .set("updatedAt", property.getUpdatedAt()),
                operationId, adminId, action, null, reason, details
        );

        return new PropertyResponse(savedProperty);
    }

    public PropertyResponse restoreProperty(
            String propertyId,
            String adminId) {

        Property property = findProperty(propertyId);

        if (!property.isAdminSuspended()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Property is not currently suspended"
            );
        }

        String action = "PROPERTY_RESTORATION";
        String details =
                "Admin restored the property from admin suspension. "
                        + "Existing verification, status, availability and archive "
                        + "settings were not changed.";

        String operationId = auditLogService.begin(
                adminId,
                action,
                property.getId(),
                property.getPropertyName(),
                property.getLandlordId(),
                null,
                null,
                details
        );

        property.setAdminSuspended(false);
        property.setAdminSuspendedAt(null);
        property.setAdminSuspendedBy(null);
        property.setAdminSuspensionReason(null);
        property.setUpdatedAt(LocalDateTime.now());

        Property savedProperty = saveWithAudit(
                property,
                new Update()
                    .set("adminSuspended", property.isAdminSuspended())
                    .set("adminSuspendedAt", property.getAdminSuspendedAt())
                    .set("adminSuspendedBy", property.getAdminSuspendedBy())
                    .set("adminSuspensionReason", property.getAdminSuspensionReason())
                    .set("updatedAt", property.getUpdatedAt()),
                operationId, adminId, action, null, null, details
        );

        return new PropertyResponse(savedProperty);
    }

    private Property saveWithAudit(
            Property property,
            Update changes,
            String operationId,
            String adminId,
            String action,
            String requestId,
            String reason,
            String details) {

        Property savedProperty;
        try {
            savedProperty = atomicWriter.update(property, changes);
        } catch (RuntimeException exception) {
            recordFailureSafely(
                    operationId, adminId, action, property,
                    requestId, reason, details, exception
            );
            throw exception;
        }

        auditLogService.complete(
                operationId,
                adminId,
                action,
                property.getId(),
                property.getPropertyName(),
                property.getLandlordId(),
                requestId,
                reason,
                details
        );

        return savedProperty;
    }

    private String validateAndTrimReason(String rawReason, String fieldLabel) {
        if (rawReason == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    fieldLabel + " is required"
            );
        }

        String trimmed = rawReason.trim();
        if (trimmed.length() < 5 || trimmed.length() > 500) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    fieldLabel + " must contain 5 to 500 characters"
            );
        }

        return trimmed;
    }

    private void recordFailureSafely(
            String operationId,
            String adminId,
            String action,
            Property property,
            String requestId,
            String reason,
            String details,
            RuntimeException originalException) {

        try {
            auditLogService.fail(
                    operationId,
                    adminId,
                    action,
                    property.getId(),
                    property.getPropertyName(),
                    property.getLandlordId(),
                    requestId,
                    reason,
                    details
            );
        } catch (RuntimeException auditException) {
            originalException.addSuppressed(auditException);
        }
    }

    private Property findProperty(String propertyId) {
        return propertyRepository.findById(propertyId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Property not found"
                ));
    }

    public List<PropertyResponse> getHostedProperties() {
        return propertyRepository
                .findAdminHostedProperties()
                .stream()
                .map(PropertyResponse::new)
                .toList();
    }

    private void validatePending(Property property) {

        if (property.getPendingLocationReservation() != null
                || property.getPendingLocationDecision() != null) {

            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Complete the location review before reviewing the property"
            );
        }

        if (property.isArchived()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Archived properties cannot be reviewed"
            );
        }

        if (property.getVerificationStatus() != PropertyVerificationStatus.PENDING) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Only pending properties can be reviewed"
            );
        }
    }
}