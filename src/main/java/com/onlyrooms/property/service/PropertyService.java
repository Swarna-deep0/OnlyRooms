package com.onlyrooms.property.service;

import org.springframework.beans.factory.annotation.Value;
import com.onlyrooms.landlord.entity.LandlordProfile;
import com.onlyrooms.landlord.entity.LandlordVerificationStatus;
import com.onlyrooms.landlord.repository.LandlordProfileRepository;
import com.onlyrooms.property.dto.NearbyPropertyResponse;
import com.onlyrooms.property.dto.PropertyCreateRequest;
import com.onlyrooms.property.dto.PropertyResponse;
import com.onlyrooms.property.dto.PropertyUpdateRequest;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertyAvailabilityStatus;
import com.onlyrooms.property.entity.PropertyStatus;
import com.onlyrooms.property.entity.PropertyType;
import com.onlyrooms.property.entity.PropertyVerificationStatus;
import com.onlyrooms.property.repository.PropertyRepository;
import com.onlyrooms.auth.host.HostIdentityPolicy;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.geo.GeoJsonPoint;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

@Service
public class PropertyService {

    private final PropertyRepository propertyRepository;
    private final LandlordProfileRepository landlordProfileRepository;
    private final UserRepository userRepository;
    private final MongoTemplate mongoTemplate;
    private final PropertyAtomicWriter atomicWriter;

    @Value("${onlyrooms.session.api-enabled:false}")
    private boolean sessionApiEnabled;

    @Value("${onlyrooms.session.enforcement-enabled:false}")
    private boolean sessionEnforcementEnabled;

    private boolean sessionEnforced() {
        return sessionApiEnabled || sessionEnforcementEnabled;
    }

    public PropertyService(
            PropertyRepository propertyRepository,
            LandlordProfileRepository landlordProfileRepository,
            UserRepository userRepository,
            MongoTemplate mongoTemplate) {
        this.propertyRepository = propertyRepository;
        this.landlordProfileRepository = landlordProfileRepository;
        this.userRepository = userRepository;
        this.mongoTemplate = mongoTemplate;
        this.atomicWriter = new PropertyAtomicWriter(mongoTemplate);
    }

    public PropertyResponse createProperty(String userId, PropertyCreateRequest request) {
        validateLandlordCanSubmitProperty(userId);

        Property property = new Property(
                userId,
                request.getPropertyName().trim(),
                request.getPropertyType()
        );
        populatePropertyDetails(property, request.getDescription(), request.getAddress(),
                request.getCity(), request.getState(), request.getPostalCode(),
                request.getLatitude(), request.getLongitude());

        property.setNightlyPrice(request.getNightlyPrice());

        property.setHourlyStayAvailable(
                Boolean.TRUE.equals(request.getHourlyStayAvailable())
        );

        property.setDailyStayAvailable(
                request.getDailyStayAvailable() == null
                        || request.getDailyStayAvailable()
        );

        if (request.getRoomPhotos() != null) {
            property.setRoomPhotos(request.getRoomPhotos());
        }

        property.setRoomDescription(
                request.getRoomDescription() == null
                        ? null
                        : request.getRoomDescription().trim()
        );

        if (request.getAmenities() != null) {
            property.setAmenities(request.getAmenities());
        }

        property.setVerificationStatus(PropertyVerificationStatus.PENDING);
        property.setStatus(PropertyStatus.ACTIVE);
        property.setAvailabilityStatus(
                PropertyAvailabilityStatus.AVAILABLE);

        // New properties must be manually activated
        // through the landlord's Live Session control.
        property.setLiveSession(false);
        property.setWriteRevision(0L);
        property.setUpdatedAt(LocalDateTime.now());

        return new PropertyResponse(propertyRepository.save(property));
    }

    public List<PropertyResponse> getMyProperties(String userId) {
        validateLandlordRole(userId, "access these properties");

        return propertyRepository.findByLandlordIdOrderByCreatedAtDesc(userId)
                .stream()
                .map(PropertyResponse::new)
                .toList();
    }

    public PropertyResponse getPropertyById(String userId, String propertyId) {
        validateLandlordRole(userId, "access these properties");
        return new PropertyResponse(findOwnedProperty(propertyId, userId));
    }

    public PropertyResponse updateProperty(
            String userId,
            String propertyId,
            PropertyUpdateRequest request) {

        validateLandlordForPropertyManagement(userId, "updating properties");

        Property property = findOwnedProperty(propertyId, userId);
        validateNotArchived(property);

        boolean locationWasVerified =
                property.isLocationVerified()
                        || property.getVerificationStatus()
                        == PropertyVerificationStatus.VERIFIED;

        boolean locationChanged =
                !Objects.equals(property.getAddress(), request.getAddress().trim())
                        || !Objects.equals(property.getCity(), request.getCity().trim())
                        || !Objects.equals(property.getState(), request.getState().trim())
                        || !Objects.equals(property.getPostalCode(), request.getPostalCode().trim())
                        || !Objects.equals(property.getLatitude(), request.getLatitude())
                        || !Objects.equals(property.getLongitude(), request.getLongitude());

        if (locationChanged
                && (property.getPendingLocationReservation() != null
                    || property.getPendingLocationDecision() != null
                    || (sessionEnforced() && property.isSessionLive()))) {

            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Location cannot be edited during a live session or location review"
            );
        }

        if ((locationWasVerified || property.isLocationLocked())
                && locationChanged) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "The approved property location is locked. Submit a location change request for admin review."
            );
        }

        populatePropertyDetails(property, request.getDescription(), request.getAddress(),
                request.getCity(), request.getState(), request.getPostalCode(),
                request.getLatitude(), request.getLongitude());

        if (request.getNightlyPrice() != null) {
            property.setNightlyPrice(request.getNightlyPrice());
        }

        if (request.getHourlyStayAvailable() != null) {
            property.setHourlyStayAvailable(
                    request.getHourlyStayAvailable()
            );
        }

        if (request.getDailyStayAvailable() != null) {
            property.setDailyStayAvailable(
                    request.getDailyStayAvailable()
            );
        }

        if (request.getRoomPhotos() != null) {
            property.setRoomPhotos(request.getRoomPhotos());
        }

        if (request.getRoomDescription() != null) {
            property.setRoomDescription(
                    request.getRoomDescription().trim()
            );
        }

        if (request.getAmenities() != null) {
            property.setAmenities(request.getAmenities());
        }

        property.setPropertyName(request.getPropertyName().trim());
        property.setPropertyType(request.getPropertyType());

        property.setVerificationStatus(PropertyVerificationStatus.PENDING);
        property.setReviewedAt(null);
        property.setReviewedBy(null);
        property.setRejectionReason(null);
        property.setUpdatedAt(LocalDateTime.now());

        if (locationWasVerified) {
            property.setLocationVerified(true);
            property.setLocationLocked(true);
        }

        return new PropertyResponse(atomicWriter.update(
                property,
                new Update()
                    .set("propertyName", property.getPropertyName())
                    .set("propertyType", property.getPropertyType())
                    .set("description", property.getDescription())
                    .set("address", property.getAddress())
                    .set("city", property.getCity())
                    .set("state", property.getState())
                    .set("postalCode", property.getPostalCode())
                    .set("latitude", property.getLatitude())
                    .set("longitude", property.getLongitude())
                    .set("location", property.getLocation())
                    .set("nightlyPrice", property.getNightlyPrice())
                    .set("hourlyStayAvailable", property.isHourlyStayAvailable())
                    .set("dailyStayAvailable", property.isDailyStayAvailable())
                    .set("roomPhotos", property.getRoomPhotos())
                    .set("roomDescription", property.getRoomDescription())
                    .set("amenities", property.getAmenities())
                    .set("verificationStatus", property.getVerificationStatus())
                    .set("locationVerified", property.isLocationVerified())
                    .set("locationLocked", property.isLocationLocked())
                    .set("reviewedAt", property.getReviewedAt())
                    .set("reviewedBy", property.getReviewedBy())
                    .set("rejectionReason", property.getRejectionReason())
                    .set("updatedAt", property.getUpdatedAt())
        ));
    }

    public PropertyResponse activateProperty(String userId, String propertyId) {
        validateLandlordForPropertyManagement(userId, "managing properties");

        Property property = findOwnedProperty(propertyId, userId);
        validateNotArchived(property);

        if (property.getVerificationStatus() != PropertyVerificationStatus.VERIFIED) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Only verified properties can be activated"
            );
        }

        property.setStatus(PropertyStatus.ACTIVE);
        property.setUpdatedAt(LocalDateTime.now());

        return new PropertyResponse(atomicWriter.update(
                property,
                new Update()
                    .set("status", property.getStatus())
                    .set("updatedAt", property.getUpdatedAt())
        ));
    }

    public PropertyResponse deactivateProperty(String userId, String propertyId) {
        validateLandlordForPropertyManagement(userId, "managing properties");

        Property property = findOwnedProperty(propertyId, userId);
        validateNotArchived(property);

        property.setStatus(PropertyStatus.INACTIVE);
        property.setUpdatedAt(LocalDateTime.now());

        return new PropertyResponse(atomicWriter.update(
                property,
                new Update()
                    .set("status", property.getStatus())
                    .set("updatedAt", property.getUpdatedAt())
        ));
    }

    public PropertyResponse updateAvailability(
            String userId,
            String propertyId,
            PropertyAvailabilityStatus availabilityStatus) {

        validateLandlordForPropertyManagement(userId, "managing properties");

        Property property = findOwnedProperty(propertyId, userId);
        validateNotArchived(property);

        property.setAvailabilityStatus(availabilityStatus);
        property.setUpdatedAt(LocalDateTime.now());

        return new PropertyResponse(atomicWriter.update(
                property,
                new Update()
                    .set("availabilityStatus", property.getAvailabilityStatus())
                    .set("updatedAt", property.getUpdatedAt())
        ));
    }

    public PropertyResponse archiveProperty(
            String userId, String propertyId) {

        validateLandlordForPropertyManagement(
                userId, "managing properties");

        Property property = findOwnedProperty(propertyId, userId);

        if (property.isArchived()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Property is already archived"
            );
        }

        LocalDateTime now = LocalDateTime.now();

        Property archivedProperty = atomicWriter.update(
                property,
                new Update()
                        .set("archived", true)
                        .set("archivedAt", now)
                        .set("updatedAt", now)
        );

        return new PropertyResponse(archivedProperty);
    }

    public NearbyPropertyResponse getPublicPropertyById(String propertyId) {

        Property property = propertyRepository.findById(propertyId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Hotel not found"
                ));

        if (property.getVerificationStatus() != PropertyVerificationStatus.VERIFIED
                || property.getStatus() != PropertyStatus.ACTIVE
                || property.getAvailabilityStatus() != PropertyAvailabilityStatus.AVAILABLE
                || property.isArchived()
                || property.isAdminSuspended()
                || !property.isSessionLive()
                || property.getPendingLocationReservation() != null
                || property.getPendingLocationDecision() != null) {

            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Hotel not found"
            );
        }

        return new NearbyPropertyResponse(property);
    }

    public List<NearbyPropertyResponse> findNearbyProperties(
            double latitude,
            double longitude,
            double radiusKm,
            boolean hourlyStay,
            boolean apartmentsOnly
    ) {

        if (!Double.isFinite(latitude)
                || latitude < -90 || latitude > 90) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Latitude must be between -90 and 90"
            );
        }

        if (!Double.isFinite(longitude)
                || longitude < -180 || longitude > 180) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Longitude must be between -180 and 180"
            );
        }

        if (!Double.isFinite(radiusKm)
                || radiusKm < 1 || radiusKm > 25) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Search radius must be between 1 and 25 km"
            );
        }

        Query query = new Query();

        query.addCriteria(
                Criteria.where("location")
                        .nearSphere(new GeoJsonPoint(longitude, latitude))
                        .maxDistance(radiusKm * 1000)
        );

        query.addCriteria(
                Criteria.where("verificationStatus")
                        .is(PropertyVerificationStatus.VERIFIED)
        );

        query.addCriteria(
                Criteria.where("status")
                        .is(PropertyStatus.ACTIVE)
        );

        query.addCriteria(
                Criteria.where("availabilityStatus")
                        .is(PropertyAvailabilityStatus.AVAILABLE)
        );

        query.addCriteria(
                Criteria.where("archived").ne(true)
        );

        query.addCriteria(
                Criteria.where("adminSuspended").ne(true)
        );

        // Legacy missing/null session values remain LIVE.
        // Explicitly OFF properties are excluded.
        query.addCriteria(
                Criteria.where("liveSession")
                        .in(true, null)
        );

        // Unresolved location reviews must not appear
        // in public discovery.
        query.addCriteria(
                Criteria.where("pendingLocationReservation")
                        .is(null)
        );

        query.addCriteria(
                Criteria.where("pendingLocationDecision")
                        .is(null)
        );

        // Filter by property category
        if (apartmentsOnly) {
            query.addCriteria(
                    Criteria.where("propertyType").is(PropertyType.APARTMENT)
            );
        } else {
            query.addCriteria(
                    Criteria.where("propertyType").is(PropertyType.HOTEL)
            );
        }

        // Filter properties by accepted stay type
        if (hourlyStay) {
            query.addCriteria(
                    Criteria.where("hourlyStayAvailable").is(true)
            );
        } else {
            query.addCriteria(
                    new Criteria().orOperator(
                            Criteria.where("dailyStayAvailable").is(true),
                            Criteria.where("dailyStayAvailable").exists(false)
                    )
            );
        }

        // Read only the fields used by NearbyPropertyResponse. Eligibility
        // remains enforced by the complete MongoDB filter above; internal
        // ownership, moderation and pending-event data are not hydrated.
        query.fields().include(
                "_id", "propertyName", "propertyType", "description",
                "address", "city", "state", "latitude", "longitude",
                "availabilityStatus", "nightlyPrice", "roomPhotos",
                "hourlyStayAvailable", "dailyStayAvailable",
                "roomDescription", "amenities"
        );

        query.limit(100);

        return mongoTemplate.find(query, Property.class)
                .stream()
                .map(NearbyPropertyResponse::new)
                .toList();
    }

    private void validateLandlordRole(String userId, String actionDescription) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "User not found"
                ));

        if (user.getRole() != UserRole.LANDLORD) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Only landlords can " + actionDescription
            );
        }
    }

    private void validateLandlordCanSubmitProperty(String userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "User not found"
                ));

        if (user.getRole() != UserRole.LANDLORD) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Only landlords can create properties"
            );
        }

        if (!HostIdentityPolicy.ready(user) || HostIdentityPolicy.needsName(user)) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Complete host authentication and your name before submitting a property"
            );
        }

        LandlordProfile profile = landlordProfileRepository.findByUserId(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Landlord profile not found"
                ));

        if (profile.isProfileLocked()) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Landlord profile is locked. Unlock it using OTP first."
            );
        }
    }

    private void validateLandlordForPropertyManagement(String userId, String actionDescription) {
        validateLandlordRole(userId, actionDescription);

        LandlordProfile profile = landlordProfileRepository.findByUserId(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Landlord profile not found"
                ));

        if (profile.getVerificationStatus() != LandlordVerificationStatus.VERIFIED) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Landlord profile must be verified before " + actionDescription
            );
        }

        if (profile.isProfileLocked()) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Landlord profile is locked. Unlock it using OTP first."
            );
        }
    }

    private Property findOwnedProperty(String propertyId, String userId) {
        return propertyRepository.findByIdAndLandlordId(propertyId, userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Property not found"
                ));
    }

    private void validateNotArchived(Property property) {
        if (property.isArchived()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Archived properties cannot be modified"
            );
        }
    }

    private void populatePropertyDetails(
            Property property,
            String description,
            String address,
            String city,
            String state,
            String postalCode,
            Double latitude,
            Double longitude) {

        property.setDescription(description == null ? null : description.trim());
        property.setAddress(address.trim());
        property.setCity(city.trim());
        property.setState(state.trim());
        property.setPostalCode(postalCode.trim());
        property.setLatitude(latitude);
        property.setLongitude(longitude);
        property.setLocation(new GeoJsonPoint(longitude, latitude));
    }
}
