package com.onlyrooms.property.service;

import com.onlyrooms.landlord.entity.LandlordProfile;
import com.onlyrooms.landlord.entity.LandlordVerificationStatus;
import com.onlyrooms.landlord.repository.LandlordProfileRepository;
import com.onlyrooms.property.dto.PropertyLiveSessionResponse;
import com.onlyrooms.property.entity.LocationChangeRequestStatus;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertySessionEvent;
import com.onlyrooms.property.entity.PropertyStatus;
import com.onlyrooms.property.entity.PropertyVerificationStatus;
import com.onlyrooms.property.repository.LocationChangeRequestRepository;
import com.onlyrooms.property.repository.PropertyRepository;
import com.onlyrooms.auth.host.HostIdentityPolicy;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import java.time.Instant;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PropertyLiveSessionService {

    private static final int MAX_WRITE_ATTEMPTS = 4;
    private static final int MAX_PENDING_EVENTS = 2;

    private final PropertyRepository propertyRepository;
    private final UserRepository userRepository;
    private final LandlordProfileRepository profileRepository;
    private final LocationChangeRequestRepository locationRepository;
    private final PropertySessionActivityService activityService;

    public PropertyLiveSessionService(
            PropertyRepository propertyRepository,
            UserRepository userRepository,
            LandlordProfileRepository profileRepository,
            LocationChangeRequestRepository locationRepository,
            PropertySessionActivityService activityService) {
        this.propertyRepository = propertyRepository;
        this.userRepository = userRepository;
        this.profileRepository = profileRepository;
        this.locationRepository = locationRepository;
        this.activityService = activityService;
    }

    public PropertyLiveSessionResponse getSession(String landlordId, String propertyId) {
        requireLandlord(landlordId);
        return PropertyLiveSessionResponse.from(findOwnedProperty(landlordId, propertyId));
    }

    public PropertyLiveSessionResponse changeSession(
            String landlordId, String propertyId, Boolean requestedState) {
        User landlord = requireLandlord(landlordId);
        if (requestedState == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Live session state is required");
        }

        Property property = findOwnedProperty(landlordId, propertyId);
        SessionIdentity initialSession = SessionIdentity.from(property);
        int deliveredEvents = 0;

        for (int attempt = 0; attempt < MAX_WRITE_ATTEMPTS; attempt++) {
            if (attempt != 0) {
                // A retry must not continue using a revoked role or a stale
                // landlord profile after another writer changes the property.
                landlord = requireLandlord(landlordId);
            }
            validateTransition(landlord, property, requestedState);

            if (property.isSessionLive() == requestedState) {
                return PropertyLiveSessionResponse.from(property);
            }

            // Cleanup changes writeRevision, but not session identity. Do not
            // turn an intervening, independently changed session back on/off.
            if (!initialSession.equals(SessionIdentity.from(property))) {
                throw conflict("The live session changed in another request. Refresh and try again");
            }

            if (property.getPendingSessionEvent() == null
                    && property.getPendingSessionEndEvent() != null) {
                throw unavailable("Session activity needs recovery. Please retry after recovery", null);
            }

            boolean drainBeforeWrite = property.getPendingSessionEvent() != null
                    && !canUseEmergencyOfflineSlot(property, requestedState, landlordId);

            try {
                if (drainBeforeWrite) {
                    if (deliveredEvents >= MAX_PENDING_EVENTS) {
                        throw unavailable("Session activity could not be confirmed. Refresh and try again", null);
                    }
                    // flushPending inserts an immutable event idempotently
                    // before clearing/promoting its durable outbox slot.
                    property = activityService.flushPending(property);
                    deliveredEvents++;
                } else {
                    // A normal OFF can still use the durable emergency slot
                    // immediately, even while permanent audit storage is down.
                    Property updated = activityService.stageTransition(
                            property, requestedState, landlordId);
                    return PropertyLiveSessionResponse.from(updated);
                }
            } catch (ResponseStatusException failure) {
                if (failure.getStatusCode().value() != HttpStatus.CONFLICT.value()) {
                    throw failure;
                }
                // The scheduler may have delivered the same event, or another
                // request may have changed the property. Reload and revalidate.
                property = findOwnedProperty(landlordId, propertyId);
            } catch (RuntimeException failure) {
                throw unavailable(
                        "The session update could not be confirmed. Refresh before retrying",
                        failure);
            }
        }

        // A final conflicting write may already have reached the requested
        // state. Revalidate that snapshot before returning an idempotent result.
        landlord = requireLandlord(landlordId);
        property = findOwnedProperty(landlordId, propertyId);
        validateTransition(landlord, property, requestedState);
        if (property.isSessionLive() == requestedState) {
            return PropertyLiveSessionResponse.from(property);
        }
        throw conflict("Property activity changed concurrently. Refresh and try again");
    }

    private boolean canUseEmergencyOfflineSlot(
            Property property, boolean requestedState, String landlordId) {
        PropertySessionEvent pending = property.getPendingSessionEvent();
        return !requestedState
                && property.isSessionLive()
                && pending != null
                && property.getPendingSessionEndEvent() == null
                && pending.newState()
                && Objects.equals(pending.sessionId(), property.getLiveSessionId())
                && Objects.equals(pending.propertyId(), property.getId())
                && Objects.equals(pending.landlordId(), landlordId);
    }

    private User requireLandlord(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED, "Authentication is required");
        }
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED, "Authentication is no longer valid"));
        if (user.getRole() != UserRole.LANDLORD) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN, "Only landlords can control live sessions");
        }
        return user;
    }

    private Property findOwnedProperty(String landlordId, String propertyId) {
        return propertyRepository.findByIdAndLandlordId(propertyId, landlordId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Property not found"));
    }

    private void validateTransition(User landlord, Property property, boolean requestedState) {
        if (property.isArchived()) {
            throw conflict("Archived properties cannot change session state");
        }
        if (requestedState) {
            validateActivation(landlord, property);
        }
    }

    private void validateActivation(User landlord, Property property) {
        if (!HostIdentityPolicy.ready(landlord) || HostIdentityPolicy.needsName(landlord)) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN, "Complete host authentication before going live");
        }
        LandlordProfile profile = profileRepository.findByUserId(landlord.getId())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.FORBIDDEN, "Landlord profile is required"));
        if (profile.getVerificationStatus() != LandlordVerificationStatus.VERIFIED
                || profile.isProfileLocked()) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "An unlocked and verified landlord profile is required");
        }
        if (property.isAdminSuspended()) {
            throw conflict("Property is administratively suspended");
        }
        if (property.getVerificationStatus() != PropertyVerificationStatus.VERIFIED) {
            throw conflict("Property verification must be completed before going live");
        }
        if (property.getStatus() != PropertyStatus.ACTIVE) {
            throw conflict("Property must be active before going live");
        }
        if (property.getPendingLocationReservation() != null
                || property.getPendingLocationDecision() != null) {
            throw conflict("Resolve the reserved location review before going live");
        }
        if (locationRepository.existsByPropertyIdAndStatus(
                property.getId(), LocationChangeRequestStatus.PENDING)) {
            throw conflict("Resolve the pending location change before going live");
        }
        validatePersistedLocation(property);
    }

    private void validatePersistedLocation(Property property) {
        if (!property.isLocationVerified() || !property.isLocationLocked()) {
            throw conflict("This verified property is missing location approval metadata. "
                    + "An administrator must confirm its stored location before it can go live");
        }
        Double latitude = property.getLatitude();
        Double longitude = property.getLongitude();
        boolean valid = latitude != null && longitude != null
                && Double.isFinite(latitude) && Double.isFinite(longitude)
                && latitude >= -90 && latitude <= 90
                && longitude >= -180 && longitude <= 180
                && property.getLocation() != null
                && property.getLocation().getX() == longitude
                && property.getLocation().getY() == latitude;
        if (!valid) {
            throw conflict("Stored latitude/longitude and map coordinates are inconsistent. "
                    + "Use the location change review workflow");
        }
    }

    private ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    private ResponseStatusException unavailable(String message, RuntimeException cause) {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, message, cause);
    }

    private record SessionIdentity(
            Boolean storedState,
            String sessionId,
            Instant startedAt,
            Instant endedAt,
            Instant updatedAt) {
        static SessionIdentity from(Property property) {
            return new SessionIdentity(
                    property.getLiveSession(), property.getLiveSessionId(),
                    property.getLiveSessionStartedAt(), property.getLiveSessionEndedAt(),
                    property.getLiveSessionUpdatedAt());
        }
    }
}
