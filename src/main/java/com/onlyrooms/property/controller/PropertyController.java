
package com.onlyrooms.property.controller;

import org.springframework.http.CacheControl;
import com.onlyrooms.property.dto.PropertyCreateRequest;
import com.onlyrooms.property.dto.PropertyResponse;
import com.onlyrooms.property.dto.PropertyUpdateRequest;
import com.onlyrooms.property.entity.PropertyAvailabilityStatus;
import com.onlyrooms.property.service.PropertyService;
import com.onlyrooms.property.dto.NearbyPropertyResponse;
import jakarta.validation.Valid;
import com.onlyrooms.property.dto.LocationChangeRequestCreateRequest;
import com.onlyrooms.property.dto.LocationChangeRequestResponse;
import com.onlyrooms.property.entity.LocationChangeRequest;
import com.onlyrooms.property.service.PropertyLocationChangeService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/properties")
public class PropertyController {

    private final PropertyService propertyService;
    private final PropertyLocationChangeService locationChangeService;

    public PropertyController(
            PropertyService propertyService,
            PropertyLocationChangeService locationChangeService) {

        this.propertyService = propertyService;
        this.locationChangeService = locationChangeService;
    }

    // 1. CREATE PROPERTY
    @PostMapping
    public ResponseEntity<PropertyResponse> createProperty(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody PropertyCreateRequest request) {

        PropertyResponse response =
                propertyService.createProperty(jwt.getSubject(), request);

        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    // 2. GET ALL MY PROPERTIES
    @GetMapping("/my-properties")
    public ResponseEntity<List<PropertyResponse>> getMyProperties(
            @AuthenticationPrincipal Jwt jwt) {

        return ResponseEntity.ok(
                propertyService.getMyProperties(jwt.getSubject())
        );
    }

    // 3. GET ONE PROPERTY
    @GetMapping("/{propertyId}")
    public ResponseEntity<PropertyResponse> getPropertyById(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String propertyId) {

        return ResponseEntity.ok(
                propertyService.getPropertyById(
                        jwt.getSubject(), propertyId
                )
        );
    }

    // 4. UPDATE PROPERTY
    @PutMapping("/{propertyId}")
    public ResponseEntity<PropertyResponse> updateProperty(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String propertyId,
            @Valid @RequestBody PropertyUpdateRequest request) {

        return ResponseEntity.ok(
                propertyService.updateProperty(
                        jwt.getSubject(), propertyId, request
                )
        );
    }

    // 5. DEACTIVATE PROPERTY
    @PatchMapping("/{propertyId}/deactivate")
    public ResponseEntity<PropertyResponse> deactivateProperty(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String propertyId) {

        return ResponseEntity.ok(
                propertyService.deactivateProperty(
                        jwt.getSubject(), propertyId
                )
        );
    }

    // 6. ACTIVATE PROPERTY
    @PatchMapping("/{propertyId}/activate")
    public ResponseEntity<PropertyResponse> activateProperty(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String propertyId) {

        return ResponseEntity.ok(
                propertyService.activateProperty(
                        jwt.getSubject(), propertyId
                )
        );
    }

    // 7. MARK AVAILABLE
    @PatchMapping("/{propertyId}/availability/available")
    public ResponseEntity<PropertyResponse> markAvailable(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String propertyId) {

        return updateAvailability(
                jwt, propertyId, PropertyAvailabilityStatus.AVAILABLE
        );
    }

    // 8. MARK PENDING ENGAGED
    @PatchMapping("/{propertyId}/availability/pending-engaged")
    public ResponseEntity<PropertyResponse> markPendingEngaged(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String propertyId) {

        return updateAvailability(
                jwt, propertyId, PropertyAvailabilityStatus.PENDING_ENGAGED
        );
    }

    // 9. MARK OCCUPIED
    @PatchMapping("/{propertyId}/availability/occupied")
    public ResponseEntity<PropertyResponse> markOccupied(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String propertyId) {

        return updateAvailability(
                jwt, propertyId, PropertyAvailabilityStatus.OCCUPIED
        );
    }

    // COMMON AVAILABILITY HANDLER
    private ResponseEntity<PropertyResponse> updateAvailability(
            Jwt jwt,
            String propertyId,
            PropertyAvailabilityStatus availabilityStatus) {

        return ResponseEntity.ok(
                propertyService.updateAvailability(
                        jwt.getSubject(),
                        propertyId,
                        availabilityStatus
                )
        );
    }

    // 10. ARCHIVE PROPERTY
    @PatchMapping("/{propertyId}/archive")
    public ResponseEntity<PropertyResponse> archiveProperty(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String propertyId) {

        return ResponseEntity.ok(
                propertyService.archiveProperty(
                        jwt.getSubject(),
                        propertyId
                )
        );
    }

    // PUBLIC HOTEL DETAILS
    @GetMapping("/public/{propertyId}")
    public ResponseEntity<NearbyPropertyResponse> getPublicPropertyById(
            @PathVariable String propertyId) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(
                        propertyService.getPublicPropertyById(
                                propertyId
                        )
                );
    }

    @GetMapping("/nearby")
    public ResponseEntity<List<NearbyPropertyResponse>> findNearbyProperties(
            @RequestParam double latitude,
            @RequestParam double longitude,
            @RequestParam(defaultValue = "5") double radiusKm,
            @RequestParam(defaultValue = "false") boolean hourlyStay,
            @RequestParam(defaultValue = "false") boolean apartmentsOnly
    ) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(
                        propertyService.findNearbyProperties(
                                latitude,
                                longitude,
                                radiusKm,
                                hourlyStay,
                                apartmentsOnly
                        )
                );
    }

    // SUBMIT LOCATION CHANGE REQUEST
    @PostMapping("/{propertyId}/location-change-requests")
    public ResponseEntity<LocationChangeRequestResponse> submitLocationChangeRequest(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String propertyId,
            @Valid @RequestBody LocationChangeRequestCreateRequest request) {

        LocationChangeRequest savedRequest =
                locationChangeService.submitRequest(
                        jwt.getSubject(),
                        propertyId,
                        request
                );

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new LocationChangeRequestResponse(savedRequest));
    }

    // GET OWNER LOCATION CHANGE REQUEST HISTORY
    @GetMapping("/{propertyId}/location-change-requests")
    public ResponseEntity<List<LocationChangeRequestResponse>> getLocationChangeRequests(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String propertyId) {

        List<LocationChangeRequestResponse> responses =
                locationChangeService.getOwnerRequests(
                                jwt.getSubject(),
                                propertyId
                        ).stream()
                        .map(LocationChangeRequestResponse::new)
                        .toList();

        return ResponseEntity.ok(responses);
    }
}
