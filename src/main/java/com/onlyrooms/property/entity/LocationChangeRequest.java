package com.onlyrooms.property.entity;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;

@Document(collection = "location_change_requests")
public class LocationChangeRequest {

    @Id
    private String id;

    @Indexed
    private String propertyId;

    @Indexed
    private String landlordId;

    private String address;
    private String city;
    private String state;
    private String postalCode;

    private Double latitude;
    private Double longitude;

    private String reason;

    private LocationChangeRequestStatus status =
            LocationChangeRequestStatus.PENDING;

    private LocalDateTime submittedAt;
    private LocalDateTime reviewedAt;

    private String reviewedBy;
    private String rejectionReason;

    public LocationChangeRequest() {
    }

    public LocationChangeRequest(
            String propertyId,
            String landlordId,
            String address,
            String city,
            String state,
            String postalCode,
            Double latitude,
            Double longitude,
            String reason) {

        this.propertyId = propertyId;
        this.landlordId = landlordId;
        this.address = address;
        this.city = city;
        this.state = state;
        this.postalCode = postalCode;
        this.latitude = latitude;
        this.longitude = longitude;
        this.reason = reason;
        this.status = LocationChangeRequestStatus.PENDING;
        this.submittedAt = LocalDateTime.now();
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getPropertyId() {
        return propertyId;
    }

    public String getLandlordId() {
        return landlordId;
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

    public String getReason() {
        return reason;
    }

    public LocationChangeRequestStatus getStatus() {
        return status;
    }

    public void setStatus(LocationChangeRequestStatus status) {
        this.status = status;
    }

    public LocalDateTime getSubmittedAt() {
        return submittedAt;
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
}