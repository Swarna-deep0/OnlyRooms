package com.onlyrooms.property.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.geo.GeoJsonPoint;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

@Document(collection = "properties")
public class Property {

    @Id
    private String id;

    @Indexed
    private String landlordId;

    private String propertyName;

    private GeoJsonPoint location;

    private PropertyType propertyType;

    private String description;

    private String address;

    private String city;

    private String state;

    private String postalCode;

    private Double latitude;

    private Double longitude;

    private PropertyVerificationStatus verificationStatus =
            PropertyVerificationStatus.PENDING;

    private PropertyStatus status =
            PropertyStatus.ACTIVE;

    private PropertyAvailabilityStatus availabilityStatus =
            PropertyAvailabilityStatus.AVAILABLE;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    // Room and hotel information
    private String roomDescription;
    private List<String> amenities = new ArrayList<>();

    // Hotel listing information
    private BigDecimal nightlyPrice;
    private List<String> roomPhotos = new ArrayList<>();

    // Accepted stay types
    private boolean hourlyStayAvailable = false;
    private boolean dailyStayAvailable = true;

    // Property discovery eligibility
    private boolean coupleFriendly = false;

    // Premium classification is controlled by admin approval
    private PremiumStatus premiumStatus = PremiumStatus.NOT_REQUESTED;

    // Premium verification metadata
    private LocalDateTime premiumRequestedAt;
    private LocalDateTime premiumReviewedAt;
    private String premiumReviewedBy;
    private String premiumRejectionReason;

    // Property archive metadata
    private boolean archived = false;
    private LocalDateTime archivedAt;

    // Independent admin suspension metadata
    private boolean adminSuspended = false;
    private LocalDateTime adminSuspendedAt;
    private String adminSuspendedBy;
    private String adminSuspensionReason;

    // Admin property verification metadata
    private LocalDateTime reviewedAt;

    private String reviewedBy;

    private String rejectionReason;

    // Admin-approved property location state
    private boolean locationVerified = false;
    private boolean locationLocked = false;

    // Independent landlord-controlled operational session.
    // Null preserves legacy property visibility behaviour.
    private Boolean liveSession;

    // Durable location review reservation.
    // Prevents Live activation until review is resolved.
    private LocationChangeRequest pendingLocationReservation;

    private PropertyLocationDecision pendingLocationDecision;

    private String liveSessionId;

    // Durable event awaiting permanent activity-log insertion.
    private PropertySessionEvent pendingSessionEvent;

    // Allows an OFF transition while a preceding ON
    // activity event is still awaiting delivery.
    private PropertySessionEvent pendingSessionEndEvent;

    // Explicit revision for conditional atomic property writes.
    // Null represents an existing, unversioned property record.
    private Long writeRevision;

    private Instant liveSessionStartedAt;
    private Instant liveSessionEndedAt;
    private Instant liveSessionUpdatedAt;
    private String liveSessionUpdatedBy;

    public Property() {
    }

    public Property(
            String landlordId,
            String propertyName,
            PropertyType propertyType) {

        this.landlordId = landlordId;
        this.propertyName = propertyName;
        this.propertyType = propertyType;

        this.verificationStatus =
                PropertyVerificationStatus.PENDING;

        this.status = PropertyStatus.ACTIVE;

        this.availabilityStatus =
                PropertyAvailabilityStatus.AVAILABLE;

        this.createdAt = LocalDateTime.now();
        this.updatedAt = LocalDateTime.now();
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getLandlordId() {
        return landlordId;
    }

    public void setLandlordId(String landlordId) {
        this.landlordId = landlordId;
    }

    public String getPropertyName() {
        return propertyName;
    }

    public void setPropertyName(String propertyName) {
        this.propertyName = propertyName;
    }

    public PropertyType getPropertyType() {
        return propertyType;
    }

    public void setPropertyType(PropertyType propertyType) {
        this.propertyType = propertyType;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getAddress() {
        return address;
    }

    public void setAddress(String address) {
        this.address = address;
    }

    public String getCity() {
        return city;
    }

    public void setCity(String city) {
        this.city = city;
    }

    public String getState() {
        return state;
    }

    public void setState(String state) {
        this.state = state;
    }

    public String getPostalCode() {
        return postalCode;
    }

    public void setPostalCode(String postalCode) {
        this.postalCode = postalCode;
    }

    public Double getLatitude() {
        return latitude;
    }

    public void setLatitude(Double latitude) {
        this.latitude = latitude;
    }

    public Double getLongitude() {
        return longitude;
    }

    public void setLongitude(Double longitude) {
        this.longitude = longitude;
    }

    public PropertyVerificationStatus getVerificationStatus() {
        return verificationStatus;
    }

    public void setVerificationStatus(
            PropertyVerificationStatus verificationStatus) {

        this.verificationStatus = verificationStatus;
    }

    public PropertyStatus getStatus() {
        return status;
    }

    public void setStatus(PropertyStatus status) {
        this.status = status;
    }

    public PropertyAvailabilityStatus getAvailabilityStatus() {
        return availabilityStatus;
    }

    public void setAvailabilityStatus(
            PropertyAvailabilityStatus availabilityStatus) {

        this.availabilityStatus = availabilityStatus;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }

    public LocalDateTime getReviewedAt() {
        return reviewedAt;
    }

    public void setReviewedAt(LocalDateTime reviewedAt) {
        this.reviewedAt = reviewedAt;
    }

    public String getReviewedBy() {
        return reviewedBy;
    }

    public void setReviewedBy(String reviewedBy) {
        this.reviewedBy = reviewedBy;
    }

    public String getRejectionReason() {
        return rejectionReason;
    }

    public void setRejectionReason(String rejectionReason) {
        this.rejectionReason = rejectionReason;
    }

    public boolean isArchived() {
        return archived;
    }

    public void setArchived(boolean archived) {
        this.archived = archived;
    }

    public LocalDateTime getArchivedAt() {
        return archivedAt;
    }

    public void setArchivedAt(LocalDateTime archivedAt) {
        this.archivedAt = archivedAt;
    }

    public GeoJsonPoint getLocation() {
        return location;
    }

    public void setLocation(GeoJsonPoint location) {
        this.location = location;
    }

    public BigDecimal getNightlyPrice() {
        return nightlyPrice;
    }

    public void setNightlyPrice(BigDecimal nightlyPrice) {
        this.nightlyPrice = nightlyPrice;
    }

    public boolean isHourlyStayAvailable() {
        return hourlyStayAvailable;
    }

    public void setHourlyStayAvailable(boolean hourlyStayAvailable) {
        this.hourlyStayAvailable = hourlyStayAvailable;
    }

    public boolean isDailyStayAvailable() {
        return dailyStayAvailable;
    }

    public void setDailyStayAvailable(boolean dailyStayAvailable) {
        this.dailyStayAvailable = dailyStayAvailable;
    }

    public boolean isCoupleFriendly() {
        return coupleFriendly;
    }

    public void setCoupleFriendly(boolean coupleFriendly) {
        this.coupleFriendly = coupleFriendly;
    }

    public PremiumStatus getPremiumStatus() {
        return premiumStatus;
    }

    public void setPremiumStatus(PremiumStatus premiumStatus) {
        this.premiumStatus = premiumStatus == null
                ? PremiumStatus.NOT_REQUESTED
                : premiumStatus;
    }

    public LocalDateTime getPremiumRequestedAt() {
        return premiumRequestedAt;
    }

    public void setPremiumRequestedAt(LocalDateTime premiumRequestedAt) {
        this.premiumRequestedAt = premiumRequestedAt;
    }

    public LocalDateTime getPremiumReviewedAt() {
        return premiumReviewedAt;
    }

    public void setPremiumReviewedAt(LocalDateTime premiumReviewedAt) {
        this.premiumReviewedAt = premiumReviewedAt;
    }

    public String getPremiumReviewedBy() {
        return premiumReviewedBy;
    }

    public void setPremiumReviewedBy(String premiumReviewedBy) {
        this.premiumReviewedBy = premiumReviewedBy;
    }

    public String getPremiumRejectionReason() {
        return premiumRejectionReason;
    }

    public void setPremiumRejectionReason(String premiumRejectionReason) {
        this.premiumRejectionReason = premiumRejectionReason;
    }

    public List<String> getRoomPhotos() {
        return roomPhotos;
    }

    public void setRoomPhotos(List<String> roomPhotos) {
        this.roomPhotos = roomPhotos == null
                ? new ArrayList<>()
                : roomPhotos;
    }

    public String getRoomDescription() {
        return roomDescription;
    }

    public void setRoomDescription(String roomDescription) {
        this.roomDescription = roomDescription;
    }

    public List<String> getAmenities() {
        return amenities;
    }

    public void setAmenities(List<String> amenities) {
        this.amenities = amenities == null
                ? new ArrayList<>()
                : amenities;
    }

    public boolean isLocationVerified() {
        return locationVerified;
    }

    public void setLocationVerified(boolean locationVerified) {
        this.locationVerified = locationVerified;
    }

    public boolean isLocationLocked() {
        return locationLocked;
    }

    public void setLocationLocked(boolean locationLocked) {
        this.locationLocked = locationLocked;
    }

    public boolean isAdminSuspended() {
        return adminSuspended;
    }

    public void setAdminSuspended(boolean adminSuspended) {
        this.adminSuspended = adminSuspended;
    }

    public LocalDateTime getAdminSuspendedAt() {
        return adminSuspendedAt;
    }

    public void setAdminSuspendedAt(LocalDateTime adminSuspendedAt) {
        this.adminSuspendedAt = adminSuspendedAt;
    }

    public String getAdminSuspendedBy() {
        return adminSuspendedBy;
    }

    public void setAdminSuspendedBy(String adminSuspendedBy) {
        this.adminSuspendedBy = adminSuspendedBy;
    }

    public String getAdminSuspensionReason() {
        return adminSuspensionReason;
    }

    public void setAdminSuspensionReason(String adminSuspensionReason) {
        this.adminSuspensionReason = adminSuspensionReason;
    }

    public Boolean getLiveSession() {
        return liveSession;
    }

    public void setLiveSession(Boolean liveSession) {
        this.liveSession = liveSession;
    }

    public boolean isSessionLive() {
        return !Boolean.FALSE.equals(liveSession);
    }

    public Instant getLiveSessionStartedAt() {
        return liveSessionStartedAt;
    }

    public void setLiveSessionStartedAt(
            Instant liveSessionStartedAt) {
        this.liveSessionStartedAt = liveSessionStartedAt;
    }

    public Instant getLiveSessionEndedAt() {
        return liveSessionEndedAt;
    }

    public void setLiveSessionEndedAt(
            Instant liveSessionEndedAt) {
        this.liveSessionEndedAt = liveSessionEndedAt;
    }

    public Instant getLiveSessionUpdatedAt() {
        return liveSessionUpdatedAt;
    }

    public void setLiveSessionUpdatedAt(
            Instant liveSessionUpdatedAt) {
        this.liveSessionUpdatedAt = liveSessionUpdatedAt;
    }

    public String getLiveSessionUpdatedBy() {
        return liveSessionUpdatedBy;
    }

    public void setLiveSessionUpdatedBy(
            String liveSessionUpdatedBy) {
        this.liveSessionUpdatedBy = liveSessionUpdatedBy;
    }

    public Long getWriteRevision() {
        return writeRevision;
    }

    public void setWriteRevision(Long writeRevision) {
        this.writeRevision = writeRevision;
    }

    public String getLiveSessionId() {
        return liveSessionId;
    }

    public void setLiveSessionId(String liveSessionId) {
        this.liveSessionId = liveSessionId;
    }

    public PropertySessionEvent getPendingSessionEvent() {
        return pendingSessionEvent;
    }

    public void setPendingSessionEvent(
            PropertySessionEvent pendingSessionEvent) {

        this.pendingSessionEvent = pendingSessionEvent;
    }

    public PropertySessionEvent getPendingSessionEndEvent() {
        return pendingSessionEndEvent;
    }

    public void setPendingSessionEndEvent(
            PropertySessionEvent pendingSessionEndEvent) {

        this.pendingSessionEndEvent = pendingSessionEndEvent;
    }

    public LocationChangeRequest getPendingLocationReservation() {
        return pendingLocationReservation;
    }

    public void setPendingLocationReservation(
            LocationChangeRequest pendingLocationReservation) {

        this.pendingLocationReservation =
                pendingLocationReservation;
    }

    public PropertyLocationDecision getPendingLocationDecision() {
        return pendingLocationDecision;
    }

    public void setPendingLocationDecision(
            PropertyLocationDecision pendingLocationDecision) {

        this.pendingLocationDecision =
                pendingLocationDecision;
    }
}
