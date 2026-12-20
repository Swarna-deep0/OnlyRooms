package com.onlyrooms.admin.service;

import com.onlyrooms.admin.dto.PropertyLocationVerificationRequest;
import com.onlyrooms.admin.dto.PropertyLocationVerificationSnapshot;
import com.onlyrooms.property.entity.LocationChangeRequestStatus;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertyStatus;
import com.onlyrooms.property.entity.PropertyVerificationStatus;
import com.onlyrooms.property.repository.LocationChangeRequestRepository;
import com.onlyrooms.property.repository.PropertyRepository;
import com.onlyrooms.property.service.PropertyAtomicWriter;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import java.time.LocalDateTime;
import java.util.Objects;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Repairs legacy approval metadata only after an administrator explicitly
 * reviews the stored location. It cannot move a property or switch it live.
 */
@Service
public class AdminPropertyLocationVerificationService {

    private static final String ACTION = "PROPERTY_LOCATION_METADATA_CONFIRMATION";

    private final PropertyRepository properties;
    private final UserRepository users;
    private final LocationChangeRequestRepository locations;
    private final PropertyAtomicWriter writer;
    private final AdminAuditLogService audit;

    public AdminPropertyLocationVerificationService(
            PropertyRepository properties,
            UserRepository users,
            LocationChangeRequestRepository locations,
            PropertyAtomicWriter writer,
            AdminAuditLogService audit) {
        this.properties = properties;
        this.users = users;
        this.locations = locations;
        this.writer = writer;
        this.audit = audit;
    }

    public PropertyLocationVerificationSnapshot preview(
            String adminId, String propertyId) {
        requireAdmin(adminId);
        Property property = findProperty(propertyId);
        validateEligibleProperty(property);
        return PropertyLocationVerificationSnapshot.from(property);
    }

    public PropertyLocationVerificationSnapshot confirm(
            String adminId,
            String propertyId,
            PropertyLocationVerificationRequest request) {
        requireAdmin(adminId);
        String reason = validateRequest(request);
        Property property = findProperty(propertyId);
        validateEligibleProperty(property);
        validateExpectedLocation(property, request);

        if (property.isLocationVerified() && property.isLocationLocked()) {
            throw conflict("Location approval metadata is already complete");
        }

        String details = "Admin explicitly confirmed the existing stored location. "
                + "Coordinates, address, verification status and live state were preserved. "
                + "Latitude=" + property.getLatitude()
                + ", longitude=" + property.getLongitude()
                + ", expectedRevision=" + request.expectedRevision()
                + ", previousLocationVerified=" + property.isLocationVerified()
                + ", previousLocationLocked=" + property.isLocationLocked()
                + ", previousReviewedAt=" + property.getReviewedAt()
                + ", previousReviewedBy=" + property.getReviewedBy() + ".";

        // Persist the intention before touching the property. A failed audit
        // insert must not grant location approval without an audit trail.
        String operationId = audit.begin(
                adminId, ACTION, property.getId(), property.getPropertyName(),
                property.getLandlordId(), null, reason, details);

        LocalDateTime now = LocalDateTime.now();
        Update update = new Update()
                .set("locationVerified", true)
                .set("locationLocked", true)
                .set("reviewedAt", now)
                .set("reviewedBy", adminId)
                .set("updatedAt", now);

        Property saved;
        try {
            // Every normal property mutation uses this revision check. A
            // concurrent location reservation, session or moderation change
            // invalidates this approval instead of being overwritten by it.
            saved = writer.update(property, update);
        } catch (RuntimeException failure) {
            try {
                audit.fail(
                        operationId, adminId, ACTION,
                        property.getId(), property.getPropertyName(),
                        property.getLandlordId(), null, reason, details);
            } catch (RuntimeException auditFailure) {
                failure.addSuppressed(auditFailure);
            }
            throw failure;
        }

        // Completion is deliberately outside the write-failure catch:
        // never describe a committed property update as a failed write.
        audit.complete(
                operationId, adminId, ACTION,
                saved.getId(), saved.getPropertyName(),
                saved.getLandlordId(), null, reason, details);
        return PropertyLocationVerificationSnapshot.from(saved);
    }

    private void requireAdmin(String adminId) {
        if (adminId == null || adminId.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED, "Authentication is required");
        }
        User admin = users.findById(adminId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED,
                        "Authentication is no longer valid"));
        if (admin.getRole() != UserRole.ADMIN) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Only administrators can confirm location approval");
        }
    }

    private Property findProperty(String propertyId) {
        if (propertyId == null || propertyId.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Property ID is required");
        }
        return properties.findById(propertyId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Property not found"));
    }

    private String validateRequest(PropertyLocationVerificationRequest request) {
        if (request == null || !Boolean.TRUE.equals(request.confirmed())) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Explicit confirmation of the displayed location is required");
        }
        String reason = request.reason() == null ? "" : request.reason().trim();
        if (reason.length() < 5 || reason.length() > 500
                || request.expectedRevision() == null
                || request.expectedRevision() < 0
                || request.expectedLatitude() == null
                || request.expectedLongitude() == null
                || !Double.isFinite(request.expectedLatitude())
                || !Double.isFinite(request.expectedLongitude())
                || request.expectedAddress() == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "A review reason and the complete location snapshot are required");
        }
        return reason;
    }

    private void validateEligibleProperty(Property property) {
        if (property.getVerificationStatus() != PropertyVerificationStatus.VERIFIED
                || property.getStatus() != PropertyStatus.ACTIVE
                || property.isArchived() || property.isAdminSuspended()) {
            throw conflict(
                    "Location metadata confirmation requires an active, verified, "
                            + "non-archived property without suspension");
        }
        // Require an explicit landlord OFF action for legacy null session values.
        if (!Boolean.FALSE.equals(property.getLiveSession())) {
            throw conflict("The landlord must switch this property OFF before location confirmation");
        }
        if (property.getPendingLocationReservation() != null
                || property.getPendingLocationDecision() != null
                || locations.existsByPropertyIdAndStatus(
                        property.getId(), LocationChangeRequestStatus.PENDING)) {
            throw conflict("Resolve the existing location change review before location confirmation");
        }

        Double latitude = property.getLatitude();
        Double longitude = property.getLongitude();
        if (latitude == null || longitude == null
                || !Double.isFinite(latitude) || !Double.isFinite(longitude)
                || latitude < -90 || latitude > 90
                || longitude < -180 || longitude > 180
                || property.getLocation() == null
                || property.getLocation().getY() != latitude
                || property.getLocation().getX() != longitude
                || property.getAddress() == null || property.getAddress().isBlank()) {
            throw conflict("Stored location data is inconsistent; use the location change review workflow");
        }
    }

    private void validateExpectedLocation(
            Property property, PropertyLocationVerificationRequest request) {
        long revision = property.getWriteRevision() == null
                ? 0L : property.getWriteRevision();
        if (request.expectedRevision() != revision
                || property.getLatitude().doubleValue() != request.expectedLatitude()
                || property.getLongitude().doubleValue() != request.expectedLongitude()
                || !Objects.equals(property.getAddress(), request.expectedAddress())
                || !Objects.equals(property.getCity(), request.expectedCity())
                || !Objects.equals(property.getState(), request.expectedState())
                || !Objects.equals(property.getPostalCode(), request.expectedPostalCode())) {
            throw conflict("Property details changed. Refresh and inspect the location again");
        }
    }

    private ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }
}
