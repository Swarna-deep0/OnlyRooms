package com.onlyrooms.property.service;

import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.query.Update;
import com.onlyrooms.admin.dto.LocationChangeReviewRequest;
import com.onlyrooms.admin.service.AdminAuditLogService;
import com.onlyrooms.property.dto.LocationChangeRequestCreateRequest;
import com.onlyrooms.property.entity.LocationChangeRequest;
import com.onlyrooms.property.entity.LocationChangeRequestStatus;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertyVerificationStatus;
import com.onlyrooms.property.repository.LocationChangeRequestRepository;
import com.onlyrooms.property.repository.PropertyRepository;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.geo.GeoJsonPoint;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PropertyLocationChangeService {

    private static final double SAME_LOCATION_METRES = 5.0;
    private static final double EARTH_RADIUS_METRES = 6371008.8;

    private static boolean validLocationPoint(
            Double latitude, Double longitude) {

        return latitude != null
                && longitude != null
                && Double.isFinite(latitude)
                && Double.isFinite(longitude)
                && latitude >= -90
                && latitude <= 90
                && longitude >= -180
                && longitude <= 180;
    }

    static boolean isSameRegisteredLocation(
            Double currentLat,
            Double currentLon,
            Double proposedLat,
            Double proposedLon) {

        if (!validLocationPoint(currentLat, currentLon)
                || !validLocationPoint(proposedLat, proposedLon)) {
            return false;
        }

        double lat1 = Math.toRadians(currentLat);
        double lat2 = Math.toRadians(proposedLat);

        double deltaLat =
                Math.toRadians(proposedLat - currentLat);

        double deltaLon =
                Math.toRadians(proposedLon - currentLon);

        double sinLat = Math.sin(deltaLat / 2);
        double sinLon = Math.sin(deltaLon / 2);

        double a = sinLat * sinLat
                + Math.cos(lat1) * Math.cos(lat2)
                * sinLon * sinLon;

        a = Math.max(0.0, Math.min(1.0, a));

        double distance = 2.0 * EARTH_RADIUS_METRES
                * Math.asin(Math.sqrt(a));

        return distance <= SAME_LOCATION_METRES;
    }


    private final LocationChangeRequestRepository requestRepository;
    private final PropertyRepository propertyRepository;
    private final AdminAuditLogService auditLogService;
    private final PropertyAtomicWriter atomicWriter;

    private final PropertyLocationReservationService reservationService;

    private final PropertyLocationReviewService reviewService;

    @Value("${onlyrooms.session.api-enabled:false}")
    private boolean sessionApiEnabled;

    @Value("${onlyrooms.session.enforcement-enabled:false}")
    private boolean sessionEnforcementEnabled;

    private boolean sessionEnforced() {
        return sessionApiEnabled || sessionEnforcementEnabled;
    }

    public PropertyLocationChangeService(
            LocationChangeRequestRepository requestRepository,
            PropertyRepository propertyRepository,
            AdminAuditLogService auditLogService,
            PropertyAtomicWriter atomicWriter,
            PropertyLocationReviewService reviewService) {

        this.requestRepository = requestRepository;
        this.propertyRepository = propertyRepository;
        this.auditLogService = auditLogService;
        this.atomicWriter = atomicWriter;
        this.reviewService = reviewService;

        this.reservationService =
                new PropertyLocationReservationService(
                        atomicWriter,
                        requestRepository
                );
    }

    public LocationChangeRequest submitRequest(
            String landlordId,
            String propertyId,
            LocationChangeRequestCreateRequest request) {

        Property property = findOwnedProperty(propertyId, landlordId);

        if (!validLocationPoint(
                request.getLatitude(),
                request.getLongitude())) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid proposed coordinates"
            );
        }

        if (isSameRegisteredLocation(
                property.getLatitude(),
                property.getLongitude(),
                request.getLatitude(),
                request.getLongitude())) {

            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Proposed location is unchanged"
            );
        }


        if (property.isArchived()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Archived properties cannot submit location change requests."
            );
        }

        if (sessionEnforced() && property.isSessionLive()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Switch the property OFF before requesting a location change"
            );
        }

        if (sessionEnforced()
                && property.getPendingLocationReservation() != null) {

            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "A location review is already reserved"
            );
        }

        boolean locationIsLocked =
                property.isLocationLocked()
                        || property.isLocationVerified()
                        || property.getVerificationStatus()
                        == PropertyVerificationStatus.VERIFIED;

        if (!locationIsLocked) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "The property location must be admin-approved before it can be changed."
            );
        }

        if (requestRepository.existsByPropertyIdAndStatus(
                propertyId,
                LocationChangeRequestStatus.PENDING)) {

            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "A location change request is already pending for this property."
            );
        }

        LocationChangeRequest locationRequest =
                new LocationChangeRequest(
                        propertyId,
                        landlordId,
                        request.getAddress().trim(),
                        request.getCity().trim(),
                        request.getState().trim(),
                        request.getPostalCode().trim(),
                        request.getLatitude(),
                        request.getLongitude(),
                        request.getReason().trim()
                );

        if (sessionEnforced()) {

            locationRequest.setId(
                    UUID.randomUUID().toString()
            );

            Property reserved = reservationService.reserve(
                    property,
                    locationRequest
            );

            // Preserve the reservation if publication fails.
            // Recovery must reuse the original request identifier.
            return reservationService.publish(reserved);
        }

        // Submission must never modify the currently approved property location.
        try {
            return requestRepository.save(locationRequest);
        } catch (DuplicateKeyException exception) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "A location change request is already pending for this property."
            );
        }
    }

    public List<LocationChangeRequest> getOwnerRequests(
            String landlordId,
            String propertyId) {

        // Confirm ownership before returning any request history.
        findOwnedProperty(propertyId, landlordId);

        return requestRepository
                .findByPropertyIdAndLandlordIdOrderBySubmittedAtDesc(
                        propertyId,
                        landlordId
                );
    }

    public List<LocationChangeRequest> getPendingRequests() {
        return requestRepository.findByStatusOrderBySubmittedAtAsc(
                LocationChangeRequestStatus.PENDING
        );
    }

    public LocationChangeRequest approveRequest(
            String requestId,
            String adminId) {

        if (sessionEnforced()) {
            return reviewService.review(
                    requestId,
                    adminId,
                    true,
                    null
            );
        }

        LocationChangeRequest locationRequest =
                findPendingRequest(requestId);

        Property property = propertyRepository
                .findByIdAndLandlordId(
                        locationRequest.getPropertyId(),
                        locationRequest.getLandlordId()
                )
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "The property associated with this request was not found."
                ));

        if (property.isArchived()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "An archived property cannot receive a location change."
            );
        }

        String action = "LOCATION_CHANGE_APPROVAL";
        String reason = locationRequest.getReason();
        String details = "Approved proposed location: "
                + locationRequest.getAddress() + ", "
                + locationRequest.getCity() + ", "
                + locationRequest.getState() + " "
                + locationRequest.getPostalCode();

        String operationId = auditLogService.begin(
                adminId,
                action,
                property.getId(),
                property.getPropertyName(),
                property.getLandlordId(),
                locationRequest.getId(),
                reason,
                details
        );

        // Apply the proposed location only after admin approval.
        property.setAddress(locationRequest.getAddress());
        property.setCity(locationRequest.getCity());
        property.setState(locationRequest.getState());
        property.setPostalCode(locationRequest.getPostalCode());
        property.setLatitude(locationRequest.getLatitude());
        property.setLongitude(locationRequest.getLongitude());

        property.setLocation(new GeoJsonPoint(
                locationRequest.getLongitude(),
                locationRequest.getLatitude()
        ));

        // The new location must pass property review before public discovery.
        property.setVerificationStatus(PropertyVerificationStatus.PENDING);
        property.setLocationVerified(false);

        // Keep the location locked while the replacement location is reviewed.
        property.setLocationLocked(true);

        property.setReviewedAt(null);
        property.setReviewedBy(null);
        property.setRejectionReason(null);
        property.setUpdatedAt(LocalDateTime.now());

        LocationChangeRequest savedRequest;

        try {
            atomicWriter.update(
                    property,
                    new Update()
                            .set("address", property.getAddress())
                            .set("city", property.getCity())
                            .set("state", property.getState())
                            .set("postalCode", property.getPostalCode())
                            .set("latitude", property.getLatitude())
                            .set("longitude", property.getLongitude())
                            .set("location", property.getLocation())
                            .set("verificationStatus", property.getVerificationStatus())
                            .set("locationVerified", property.isLocationVerified())
                            .set("locationLocked", property.isLocationLocked())
                            .set("reviewedAt", property.getReviewedAt())
                            .set("reviewedBy", property.getReviewedBy())
                            .set("rejectionReason", property.getRejectionReason())
                            .set("updatedAt", property.getUpdatedAt())
            );

            locationRequest.setStatus(LocationChangeRequestStatus.APPROVED);
            locationRequest.setReviewedAt(LocalDateTime.now());
            locationRequest.setReviewedBy(adminId);

            savedRequest = requestRepository.save(locationRequest);
        } catch (RuntimeException exception) {
            recordFailureSafely(
                    operationId,
                    adminId,
                    action,
                    locationRequest,
                    property.getPropertyName(),
                    reason,
                    details,
                    exception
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
                locationRequest.getId(),
                reason,
                details
        );

        return savedRequest;
    }

    public LocationChangeRequest rejectRequest(
            String requestId,
            String adminId,
            LocationChangeReviewRequest reviewRequest) {

        if (sessionEnforced()) {
            return reviewService.review(
                    requestId,
                    adminId,
                    false,
                    reviewRequest == null
                            ? null
                            : reviewRequest.getRejectionReason()
            );
        }

        LocationChangeRequest locationRequest =
                findPendingRequest(requestId);

        String rejectionReason = reviewRequest.getRejectionReason().trim();
        String action = "LOCATION_CHANGE_REJECTION";
        String details = "Rejected location change request. Owner's reason: "
                + locationRequest.getReason();

        String operationId = auditLogService.begin(
                adminId,
                action,
                locationRequest.getPropertyId(),
                null,
                locationRequest.getLandlordId(),
                locationRequest.getId(),
                rejectionReason,
                details
        );

        locationRequest.setStatus(LocationChangeRequestStatus.REJECTED);
        locationRequest.setReviewedAt(LocalDateTime.now());
        locationRequest.setReviewedBy(adminId);
        locationRequest.setRejectionReason(rejectionReason);

        // Rejection deliberately leaves the existing property location untouched.
        LocationChangeRequest savedRequest;

        try {
            savedRequest = requestRepository.save(locationRequest);
        } catch (RuntimeException exception) {
            recordFailureSafely(
                    operationId,
                    adminId,
                    action,
                    locationRequest,
                    null,
                    rejectionReason,
                    details,
                    exception
            );
            throw exception;
        }

        auditLogService.complete(
                operationId,
                adminId,
                action,
                locationRequest.getPropertyId(),
                null,
                locationRequest.getLandlordId(),
                locationRequest.getId(),
                rejectionReason,
                details
        );

        return savedRequest;
    }

    private Property findOwnedProperty(
            String propertyId,
            String landlordId) {

        return propertyRepository
                .findByIdAndLandlordId(propertyId, landlordId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Property not found."
                ));
    }

    private LocationChangeRequest findPendingRequest(String requestId) {

        LocationChangeRequest request = requestRepository.findById(requestId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Location change request not found."
                ));

        if (request.getStatus() != LocationChangeRequestStatus.PENDING) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "This location change request has already been reviewed."
            );
        }

        return request;
    }

    private void recordFailureSafely(
            String operationId,
            String adminId,
            String action,
            LocationChangeRequest locationRequest,
            String propertyName,
            String reason,
            String details,
            RuntimeException originalException) {

        try {
            auditLogService.fail(
                    operationId,
                    adminId,
                    action,
                    locationRequest.getPropertyId(),
                    propertyName,
                    locationRequest.getLandlordId(),
                    locationRequest.getId(),
                    reason,
                    details
            );
        } catch (RuntimeException auditException) {
            originalException.addSuppressed(auditException);
        }
    }
}