package com.onlyrooms.property.service;

import com.onlyrooms.admin.entity.AdminAuditLog;
import com.onlyrooms.admin.service.AdminAuditLogService;
import com.onlyrooms.property.entity.LocationChangeRequest;
import com.onlyrooms.property.entity.LocationChangeRequestStatus;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertyLocationDecision;
import com.onlyrooms.property.entity.PropertyVerificationStatus;
import com.onlyrooms.property.repository.LocationChangeRequestRepository;
import com.onlyrooms.property.repository.PropertyRepository;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.geo.GeoJsonPoint;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PropertyLocationReviewService {

    private static final Logger log =
            LoggerFactory.getLogger(
                    PropertyLocationReviewService.class
            );

    private final PropertyRepository properties;
    private final LocationChangeRequestRepository requests;
    private final PropertyAtomicWriter writer;
    private final AdminAuditLogService audit;
    private final MongoTemplate mongo;

    private final PropertyLocationReservationService reservations;

    public PropertyLocationReviewService(
            PropertyRepository properties,
            LocationChangeRequestRepository requests,
            PropertyAtomicWriter writer,
            AdminAuditLogService audit,
            MongoTemplate mongo) {

        this.properties = properties;
        this.requests = requests;
        this.writer = writer;
        this.audit = audit;
        this.mongo = mongo;

        this.reservations =
                new PropertyLocationReservationService(
                        writer, requests
                );
    }

    LocationChangeRequest review(
            String requestId,
            String adminId,
            boolean approve,
            String rejectionReason) {

        LocationChangeRequest request =
                findRequest(requestId);

        Property property = properties
                .findByIdAndLandlordId(
                        request.getPropertyId(),
                        request.getLandlordId()
                )
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Property not found"
                ));

        Property committed = claimDecision(
                property,
                request,
                adminId,
                approve,
                rejectionReason
        );

        return finalizeDecision(committed);
    }

    Property claimDecision(
            Property property,
            LocationChangeRequest request,
            String adminId,
            boolean approve,
            String rejectionReason) {

        if (adminId == null || adminId.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Administrator authentication required"
            );
        }

        if (!Objects.equals(
                    property.getId(), request.getPropertyId())
                || !Objects.equals(
                    property.getLandlordId(),
                    request.getLandlordId())) {

            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Property not found"
            );
        }

        if (property.isSessionLive()) {
            throw conflict(
                    "Property must be OFF before location review"
            );
        }

        if (approve && property.isArchived()) {
            throw conflict(
                    "Archived properties cannot receive location changes"
            );
        }

        if (property.getPendingLocationDecision() != null) {
            throw conflict(
                    "A location review decision is already committed"
            );
        }

        LocationChangeRequest existing =
                property.getPendingLocationReservation();

        if (existing != null
                && !reservations.sameRequest(existing, request)) {

            throw conflict(
                    "Another location request is reserved"
            );
        }

        // Read request again after obtaining the property snapshot.
        LocationChangeRequest current =
                findRequest(request.getId());

        if (current.getStatus()
                    != LocationChangeRequestStatus.PENDING
                || !reservations.sameRequest(current, request)) {

            throw conflict(
                    "Location request has already been reviewed or changed"
            );
        }

        String reason;

        if (approve) {

            reason = current.getReason();

            Double lat = current.getLatitude();
            Double lon = current.getLongitude();

            if (lat == null || lon == null
                    || !Double.isFinite(lat)
                    || !Double.isFinite(lon)
                    || lat < -90 || lat > 90
                    || lon < -180 || lon > 180) {

                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Invalid proposed coordinates"
                );
            }

        } else {

            reason = rejectionReason == null
                    ? ""
                    : rejectionReason.trim();

            if (reason.length() < 5 || reason.length() > 500) {

                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Rejection reason must contain 5 to 500 characters"
                );
            }
        }

        String action = approve
                ? "LOCATION_CHANGE_APPROVAL"
                : "LOCATION_CHANGE_REJECTION";

        String details = approve
                ? "Approved proposed location: "
                        + current.getAddress() + ", "
                        + current.getCity() + ", "
                        + current.getState() + " "
                        + current.getPostalCode()
                : "Rejected location change request. Owner's reason: "
                        + current.getReason();

        String operationId = audit.begin(
                adminId,
                action,
                property.getId(),
                property.getPropertyName(),
                property.getLandlordId(),
                current.getId(),
                reason,
                details
        );

        LocalDateTime now = LocalDateTime.now()
                .truncatedTo(ChronoUnit.MILLIS);

        PropertyLocationDecision decision =
                new PropertyLocationDecision(
                        current.getId(),
                        operationId,
                        adminId,
                        property.getPropertyName(),
                        approve
                                ? LocationChangeRequestStatus.APPROVED
                                : LocationChangeRequestStatus.REJECTED,
                        reason,
                        details,
                        now
                );

        Update changes = new Update()
                .set("pendingLocationReservation", current)
                .set("pendingLocationDecision", decision);

        if (approve) {

            changes.set("address", current.getAddress())
                    .set("city", current.getCity())
                    .set("state", current.getState())
                    .set("postalCode", current.getPostalCode())
                    .set("latitude", current.getLatitude())
                    .set("longitude", current.getLongitude())
                    .set(
                            "location",
                            new GeoJsonPoint(
                                    current.getLongitude(),
                                    current.getLatitude()
                            )
                    )
                    .set(
                            "verificationStatus",
                            PropertyVerificationStatus.PENDING
                    )
                    .set("locationVerified", false)
                    .set("locationLocked", true)
                    .set("reviewedAt", null)
                    .set("reviewedBy", null)
                    .set("rejectionReason", null)
                    .set("updatedAt", now);
        }

        try {

            return writer.update(property, changes);

        } catch (ResponseStatusException exception) {

            // A confirmed revision conflict means this
            // particular review operation did not win.
            if (exception.getStatusCode()
                    .equals(HttpStatus.CONFLICT)) {

                try {
                    audit.fail(
                            operationId,
                            adminId,
                            action,
                            property.getId(),
                            property.getPropertyName(),
                            property.getLandlordId(),
                            current.getId(),
                            reason,
                            details
                    );
                } catch (RuntimeException auditFailure) {
                    exception.addSuppressed(auditFailure);
                }
            }

            throw exception;
        }
    }

    LocationChangeRequest finalizeDecision(Property property) {

        PropertyLocationDecision decision =
                property.getPendingLocationDecision();

        LocationChangeRequest reserved =
                property.getPendingLocationReservation();

        if (decision == null
                || reserved == null
                || !Objects.equals(
                        decision.requestId(), reserved.getId())
                || !Objects.equals(
                        property.getId(), reserved.getPropertyId())
                || !Objects.equals(
                        property.getLandlordId(),
                        reserved.getLandlordId())
                || decision.outcome()
                        == LocationChangeRequestStatus.PENDING) {

            throw new IllegalStateException(
                    "Invalid committed location decision"
            );
        }

        LocationChangeRequest existing = requests
                .findById(reserved.getId())
                .orElseGet(() -> reservations.publish(property));

        if (!reservations.sameRequest(existing, reserved)) {
            throw new IllegalStateException(
                    "Location reservation does not match stored request"
            );
        }

        Query query = new Query(
                Criteria.where("_id").is(decision.requestId())
                        .and("propertyId").is(property.getId())
                        .and("landlordId").is(property.getLandlordId())
                        .and("status").is(
                                LocationChangeRequestStatus.PENDING
                        )
        );

        String rejectionReason =
                decision.outcome()
                        == LocationChangeRequestStatus.REJECTED
                        ? decision.reason()
                        : null;

        Update changes = new Update()
                .set("status", decision.outcome())
                .set("reviewedAt", decision.reviewedAt())
                .set("reviewedBy", decision.adminId())
                .set("rejectionReason", rejectionReason);

        LocationChangeRequest result = mongo.findAndModify(
                query,
                changes,
                FindAndModifyOptions.options().returnNew(true),
                LocationChangeRequest.class
        );

        if (result == null) {
            result = findRequest(decision.requestId());
        }

        if (!reservations.sameRequest(result, reserved)
                || result.getStatus() != decision.outcome()
                || !Objects.equals(
                        result.getReviewedBy(), decision.adminId())
                || !Objects.equals(
                        result.getReviewedAt(), decision.reviewedAt())
                || !Objects.equals(
                        result.getRejectionReason(), rejectionReason)) {

            throw new IllegalStateException(
                    "Conflicting finalized location review"
            );
        }

        // Permanent audit completion must be confirmed
        // before the location reservation is released.
        completeAuditOnce(property, decision);

        try {

            writer.update(
                    property,
                    new Update()
                            .unset("pendingLocationDecision")
                            .unset("pendingLocationReservation")
            );

        } catch (ResponseStatusException exception) {

            if (!exception.getStatusCode()
                    .equals(HttpStatus.CONFLICT)) {
                throw exception;
            }

            // A newer property revision exists.
            // Recovery can safely retry the same finalization.
            log.debug(
                    "Location reservation cleanup deferred for {}",
                    property.getId()
            );
        }

        return result;
    }

    private void completeAuditOnce(
            Property property,
            PropertyLocationDecision decision) {

        String recordId =
                decision.operationId() + ":location-completed";

        AdminAuditLog record = new AdminAuditLog(
                decision.operationId(),
                property.getId(),
                decision.propertyName(),
                property.getLandlordId(),
                decision.requestId(),
                decision.action(),
                "COMPLETED",
                decision.adminId(),
                decision.reason(),
                decision.details()
        );

        record.setId(recordId);

        try {

            mongo.insert(record);

        } catch (DuplicateKeyException duplicate) {

            AdminAuditLog existing = mongo.findById(
                    recordId,
                    AdminAuditLog.class
            );

            if (existing == null
                    || !Objects.equals(
                        existing.getOperationId(),
                        record.getOperationId())
                    || !Objects.equals(
                        existing.getPropertyId(),
                        record.getPropertyId())
                    || !Objects.equals(
                        existing.getPropertyName(),
                        record.getPropertyName())
                    || !Objects.equals(
                        existing.getLandlordId(),
                        record.getLandlordId())
                    || !Objects.equals(
                        existing.getRequestId(),
                        record.getRequestId())
                    || !Objects.equals(
                        existing.getAction(),
                        record.getAction())
                    || !Objects.equals(
                        existing.getAdminId(),
                        record.getAdminId())
                    || !Objects.equals(
                        existing.getReason(),
                        record.getReason())
                    || !Objects.equals(
                        existing.getDetails(),
                        record.getDetails())
                    || !"COMPLETED".equals(
                        existing.getOutcome())) {

                throw new IllegalStateException(
                        "Conflicting administrative audit completion",
                        duplicate
                );
            }
        }
    }

    @Scheduled(
            fixedDelayString =
                    "${onlyrooms.location.recovery.delay-ms:5000}",
            initialDelayString =
                    "${onlyrooms.location.recovery.initial-delay-ms:5000}"
    )
    public void recoverPendingReviews() {

        Query query = new Query(
                Criteria.where("pendingLocationReservation").ne(null)
        );

        try (Stream<Property> pending =
                     mongo.stream(query, Property.class)) {

            pending.forEach(property -> {

                try {

                    if (property.getPendingLocationDecision() != null) {

                        finalizeDecision(property);

                    } else {

                        LocationChangeRequest reserved =
                                property.getPendingLocationReservation();

                        LocationChangeRequest published = requests
                                .findById(reserved.getId())
                                .orElseGet(() ->
                                        reservations.publish(property)
                                );

                        if (!reservations.sameRequest(
                                published, reserved)) {

                            throw new IllegalStateException(
                                    "Location reservation mismatch"
                            );
                        }
                    }

                } catch (RuntimeException exception) {

                    log.warn(
                            "Location review recovery deferred for {}: {}",
                            property.getId(),
                            exception.getClass().getSimpleName()
                    );
                }
            });

        } catch (RuntimeException exception) {

            log.warn(
                    "Location recovery scan failed: {}",
                    exception.getClass().getSimpleName()
            );
        }
    }

    private LocationChangeRequest findRequest(String requestId) {

        return requests.findById(requestId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Location request not found"
                ));
    }

    private ResponseStatusException conflict(String message) {

        return new ResponseStatusException(
                HttpStatus.CONFLICT,
                message
        );
    }
}
