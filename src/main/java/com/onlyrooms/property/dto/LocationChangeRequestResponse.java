package com.onlyrooms.property.dto;

import com.onlyrooms.property.entity.LocationChangeRequest;
import com.onlyrooms.property.entity.LocationChangeRequestStatus;

import java.time.LocalDateTime;

public class LocationChangeRequestResponse {

    private String id;
    private String propertyId;
    private String landlordId;

    private String address;
    private String city;
    private String state;
    private String postalCode;

    private Double latitude;
    private Double longitude;

    private String reason;

    private LocationChangeRequestStatus status;

    private LocalDateTime submittedAt;
    private LocalDateTime reviewedAt;

    private String reviewedBy;
    private String rejectionReason;

    public LocationChangeRequestResponse(LocationChangeRequest request) {
        this.id = request.getId();
        this.propertyId = request.getPropertyId();
        this.landlordId = request.getLandlordId();
        this.address = request.getAddress();
        this.city = request.getCity();
        this.state = request.getState();
        this.postalCode = request.getPostalCode();
        this.latitude = request.getLatitude();
        this.longitude = request.getLongitude();
        this.reason = request.getReason();
        this.status = request.getStatus();
        this.submittedAt = request.getSubmittedAt();
        this.reviewedAt = request.getReviewedAt();
        this.reviewedBy = request.getReviewedBy();
        this.rejectionReason = request.getRejectionReason();
    }

    public String getId() { return id; }
    public String getPropertyId() { return propertyId; }
    public String getLandlordId() { return landlordId; }
    public String getAddress() { return address; }
    public String getCity() { return city; }
    public String getState() { return state; }
    public String getPostalCode() { return postalCode; }
    public Double getLatitude() { return latitude; }
    public Double getLongitude() { return longitude; }
    public String getReason() { return reason; }
    public LocationChangeRequestStatus getStatus() { return status; }
    public LocalDateTime getSubmittedAt() { return submittedAt; }
    public LocalDateTime getReviewedAt() { return reviewedAt; }
    public String getReviewedBy() { return reviewedBy; }
    public String getRejectionReason() { return rejectionReason; }
}