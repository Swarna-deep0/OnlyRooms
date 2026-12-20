package com.onlyrooms.property.dto;

import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertyType;
import com.onlyrooms.property.entity.PropertyAvailabilityStatus;

import java.math.BigDecimal;
import java.util.List;

public class NearbyPropertyResponse {

    private String id;
    private String propertyName;
    private PropertyType propertyType;
    private String description;
    private String address;
    private String city;
    private String state;
    private Double latitude;
    private Double longitude;
    private PropertyAvailabilityStatus availabilityStatus;

    // Hotel listing information
    private BigDecimal nightlyPrice;
    private List<String> roomPhotos;
    private boolean hourlyStayAvailable;
    private boolean dailyStayAvailable;
    private String roomDescription;
    private List<String> amenities;

    public NearbyPropertyResponse(Property property) {
        this.id = property.getId();
        this.propertyName = property.getPropertyName();
        this.propertyType = property.getPropertyType();
        this.description = property.getDescription();
        this.address = property.getAddress();
        this.city = property.getCity();
        this.state = property.getState();
        this.latitude = property.getLatitude();
        this.longitude = property.getLongitude();
        this.availabilityStatus = property.getAvailabilityStatus();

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
    }

    public String getId() {
        return id;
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

    public Double getLatitude() {
        return latitude;
    }

    public Double getLongitude() {
        return longitude;
    }

    public PropertyAvailabilityStatus getAvailabilityStatus() {
        return availabilityStatus;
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
}