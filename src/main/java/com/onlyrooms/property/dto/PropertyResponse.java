package com.onlyrooms.property.dto;

import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertyAvailabilityStatus;
import com.onlyrooms.property.entity.PropertyStatus;
import com.onlyrooms.property.entity.PropertyType;
import com.onlyrooms.property.entity.PropertyVerificationStatus;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.Instant;
import java.util.List;

public class PropertyResponse {

    private final String locationApprovalStatus;

    public String getLocationApprovalStatus() {
        return locationApprovalStatus;
    }

    private static String resolveLocationApproval(Property property) {

        if (property.getPendingLocationReservation() != null
                || property.getPendingLocationDecision() != null) {
            return "PENDING_REVIEW";
        }

        if (!property.isLocationVerified()
                || !property.isLocationLocked()) {
            return "PENDING_VERIFICATION";
        }

        Double lat = property.getLatitude();
        Double lon = property.getLongitude();

        if (lat == null || lon == null
                || !Double.isFinite(lat)
                || !Double.isFinite(lon)
                || lat < -90 || lat > 90
                || lon < -180 || lon > 180
                || property.getLocation() == null
                || property.getLocation().getX() != lon
                || property.getLocation().getY() != lat) {
            return "INCONSISTENT";
        }

        return "VERIFIED";
    }


    private String id;
    private String landlordId;
    private String propertyName;
    private PropertyType propertyType;
    private String description;
    private String address;
    private String city;
    private String state;
    private String postalCode;
    private Double latitude;
    private Double longitude;

    private BigDecimal nightlyPrice;
    private List<String> roomPhotos;
    private boolean hourlyStayAvailable;
    private boolean dailyStayAvailable;
    private String roomDescription;
    private List<String> amenities;

    private PropertyVerificationStatus verificationStatus;
    private PropertyStatus status;
    private PropertyAvailabilityStatus availabilityStatus;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    // Admin property verification metadata
    private LocalDateTime reviewedAt;
    private String reviewedBy;
    private String rejectionReason;
    private boolean archived;
    private LocalDateTime archivedAt;

    // Independent admin suspension metadata
    private boolean adminSuspended;
    private LocalDateTime adminSuspendedAt;
    private String adminSuspendedBy;
    private String adminSuspensionReason;

    // Effective landlord session state.
    private boolean liveSession;

    private Instant liveSessionStartedAt;
    private Instant liveSessionEndedAt;
    private Instant liveSessionUpdatedAt;

    public PropertyResponse(Property property) {

        this.locationApprovalStatus =
                resolveLocationApproval(property);

        this.id = property.getId();
        this.landlordId = property.getLandlordId();
        this.propertyName = property.getPropertyName();
        this.propertyType = property.getPropertyType();
        this.description = property.getDescription();
        this.address = property.getAddress();
        this.city = property.getCity();
        this.state = property.getState();
        this.postalCode = property.getPostalCode();
        this.latitude = property.getLatitude();
        this.longitude = property.getLongitude();

        this.nightlyPrice = property.getNightlyPrice();
        this.roomPhotos = property.getRoomPhotos() == null
                ? List.of()
                : List.copyOf(property.getRoomPhotos());
        this.hourlyStayAvailable = property.isHourlyStayAvailable();
        this.dailyStayAvailable = property.isDailyStayAvailable();
        this.roomDescription = property.getRoomDescription();
        this.amenities = property.getAmenities() == null
                ? List.of()
                : List.copyOf(property.getAmenities());

        this.verificationStatus = property.getVerificationStatus();
        this.status = property.getStatus();
        this.availabilityStatus = property.getAvailabilityStatus();

        this.createdAt = property.getCreatedAt();
        this.updatedAt = property.getUpdatedAt();

        this.reviewedAt = property.getReviewedAt();
        this.reviewedBy = property.getReviewedBy();
        this.rejectionReason = property.getRejectionReason();

        this.archived = property.isArchived();
        this.archivedAt = property.getArchivedAt();

        this.adminSuspended = property.isAdminSuspended();
        this.adminSuspendedAt = property.getAdminSuspendedAt();
        this.adminSuspendedBy = property.getAdminSuspendedBy();
        this.adminSuspensionReason =
                property.getAdminSuspensionReason();

        this.liveSession = property.isSessionLive();
        this.liveSessionStartedAt =
                property.getLiveSessionStartedAt();
        this.liveSessionEndedAt =
                property.getLiveSessionEndedAt();
        this.liveSessionUpdatedAt =
                property.getLiveSessionUpdatedAt();
    }

    public String getId() {
        return id;
    }

    public String getLandlordId() {
        return landlordId;
    }

    public String getPropertyName() {
        return propertyName;
    }

    public PropertyType getPropertyType() {
        return propertyType;
    }

    public String getDescription() {
        return description;
    }

    public String getAddress() {
        return address;
    }

    public String getCity() {
        return city;
    }

    public String getState() {
        return state;
    }

    public String getPostalCode() {
        return postalCode;
    }

    public Double getLatitude() {
        return latitude;
    }

    public Double getLongitude() {
        return longitude;
    }

    public BigDecimal getNightlyPrice() {
        return nightlyPrice;
    }

    public List<String> getRoomPhotos() {
        return roomPhotos;
    }

    public boolean isHourlyStayAvailable() {
        return hourlyStayAvailable;
    }

    public boolean isDailyStayAvailable() {
        return dailyStayAvailable;
    }

    public String getRoomDescription() {
        return roomDescription;
    }

    public List<String> getAmenities() {
        return amenities;
    }

    public PropertyVerificationStatus getVerificationStatus() {
        return verificationStatus;
    }

    public PropertyStatus getStatus() {
        return status;
    }

    public PropertyAvailabilityStatus getAvailabilityStatus() {
        return availabilityStatus;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public LocalDateTime getReviewedAt() {
        return reviewedAt;
    }

    public String getReviewedBy() {
        return reviewedBy;
    }

    public String getRejectionReason() {
        return rejectionReason;
    }

    public boolean isArchived() {
        return archived;
    }

    public LocalDateTime getArchivedAt() {
        return archivedAt;
    }

    public boolean isAdminSuspended() {
        return adminSuspended;
    }

    public LocalDateTime getAdminSuspendedAt() {
        return adminSuspendedAt;
    }

    public String getAdminSuspendedBy() {
        return adminSuspendedBy;
    }

    public String getAdminSuspensionReason() {
        return adminSuspensionReason;
    }

    public boolean isLiveSession() {
        return liveSession;
    }

    public Instant getLiveSessionStartedAt() {
        return liveSessionStartedAt;
    }

    public Instant getLiveSessionEndedAt() {
        return liveSessionEndedAt;
    }

    public Instant getLiveSessionUpdatedAt() {
        return liveSessionUpdatedAt;
    }

}
