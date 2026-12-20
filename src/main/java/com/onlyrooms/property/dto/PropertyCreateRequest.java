package com.onlyrooms.property.dto;

import com.onlyrooms.property.entity.PropertyType;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;

public class PropertyCreateRequest {

    // Hotel listing information

    @DecimalMin(value = "0.01", message = "Nightly price must be greater than zero")
    @DecimalMax(value = "1000000.00", message = "Nightly price cannot exceed 1000000")
    @Digits(integer = 7, fraction = 2, message = "Nightly price can have at most 2 decimal places")
    private BigDecimal nightlyPrice;

    @Size(max = 10, message = "Maximum 10 room photos are allowed")
    private List<
            @NotBlank(message = "Photo URL cannot be blank")
            @Size(max = 1000, message = "Photo URL cannot exceed 1000 characters")
            @Pattern(regexp = "^https?://.+", message = "Photo URL must start with http:// or https://")
                    String
            > roomPhotos;

    @NotBlank(message = "Property name is required")
    @Size(max = 100, message = "Property name cannot exceed 100 characters")
    private String propertyName;

    @NotNull(message = "Property type is required")
    private PropertyType propertyType;

    @Size(max = 2000, message = "Description cannot exceed 2000 characters")
    private String description;

    @NotBlank(message = "Address is required")
    @Size(max = 300, message = "Address cannot exceed 300 characters")
    private String address;

    @NotBlank(message = "City is required")
    @Size(max = 100, message = "City cannot exceed 100 characters")
    private String city;

    @NotBlank(message = "State is required")
    @Size(max = 100, message = "State cannot exceed 100 characters")
    private String state;

    @NotBlank(message = "Postal code is required")
    @Size(max = 12, message = "Postal code cannot exceed 12 characters")
    private String postalCode;

    @NotNull(message = "Latitude is required")
    @DecimalMin(value = "-90.0", message = "Latitude must be at least -90")
    @DecimalMax(value = "90.0", message = "Latitude must not exceed 90")
    private Double latitude;

    @NotNull(message = "Longitude is required")
    @DecimalMin(value = "-180.0", message = "Longitude must be at least -180")
    @DecimalMax(value = "180.0", message = "Longitude must not exceed 180")
    private Double longitude;

    @Size(max = 1500, message = "Room description cannot exceed 1500 characters")
    private String roomDescription;

    @Size(max = 20, message = "Maximum 20 amenities are allowed")
    private List<
            @NotBlank(message = "Amenity cannot be blank")
            @Size(max = 50, message = "Amenity cannot exceed 50 characters")
                    String
            > amenities;
    // Accepted stay types
    private Boolean hourlyStayAvailable = false;
    private Boolean dailyStayAvailable = true;

    // Property discovery preferences
    private Boolean coupleFriendly = false;

    // Landlord can request Premium verification
    private Boolean requestPremium = false;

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

    public BigDecimal getNightlyPrice() {
        return nightlyPrice;
    }

    public void setNightlyPrice(BigDecimal nightlyPrice) {
        this.nightlyPrice = nightlyPrice;
    }

    public List<String> getRoomPhotos() {
        return roomPhotos;
    }

    public void setRoomPhotos(List<String> roomPhotos) {
        this.roomPhotos = roomPhotos;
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
        this.amenities = amenities;
    }

    public Boolean getHourlyStayAvailable() {
        return hourlyStayAvailable;
    }

    public void setHourlyStayAvailable(Boolean hourlyStayAvailable) {
        this.hourlyStayAvailable = hourlyStayAvailable;
    }

    public Boolean getDailyStayAvailable() {
        return dailyStayAvailable;
    }

    public void setDailyStayAvailable(Boolean dailyStayAvailable) {
        this.dailyStayAvailable = dailyStayAvailable;
    }

    public Boolean getCoupleFriendly() {
        return coupleFriendly;
    }

    public void setCoupleFriendly(Boolean coupleFriendly) {
        this.coupleFriendly = coupleFriendly;
    }

    public Boolean getRequestPremium() {
        return requestPremium;
    }

    public void setRequestPremium(Boolean requestPremium) {
        this.requestPremium = requestPremium;
    }
}