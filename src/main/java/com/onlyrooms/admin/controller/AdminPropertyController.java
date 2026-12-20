package com.onlyrooms.admin.controller;

import com.onlyrooms.admin.dto.LocationChangeReviewRequest;
import com.onlyrooms.admin.dto.PropertyReviewRequest;
import com.onlyrooms.admin.dto.PropertySuspensionRequest;
import com.onlyrooms.admin.service.AdminPropertyVerificationService;
import com.onlyrooms.property.dto.LocationChangeRequestResponse;
import com.onlyrooms.property.dto.PropertyResponse;
import com.onlyrooms.property.entity.LocationChangeRequest;
import com.onlyrooms.property.service.PropertyLocationChangeService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/properties")
public class AdminPropertyController {

    private final AdminPropertyVerificationService verificationService;
    private final PropertyLocationChangeService locationChangeService;

    public AdminPropertyController(
            AdminPropertyVerificationService verificationService,
            PropertyLocationChangeService locationChangeService) {

        this.verificationService = verificationService;
        this.locationChangeService = locationChangeService;
    }

    // GET PENDING PROPERTIES
    // GET /api/admin/properties/pending

    @GetMapping("/pending")
    public ResponseEntity<List<PropertyResponse>> getPendingProperties() {

        return ResponseEntity.ok(
                verificationService.getPendingProperties()
        );
    }

    // GET VERIFIED, NON-ARCHIVED HOSTED PROPERTIES
    // GET /api/admin/properties/hosted

    @GetMapping("/hosted")
    public ResponseEntity<List<PropertyResponse>> getHostedProperties() {
        return ResponseEntity.ok(
                verificationService.getHostedProperties()
        );
    }

    // SUSPEND A SPECIFIC PROPERTY
    // PATCH /api/admin/properties/{propertyId}/suspend

    @PatchMapping("/{propertyId}/suspend")
    public ResponseEntity<PropertyResponse> suspendProperty(
            @PathVariable String propertyId,
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody PropertySuspensionRequest request) {

        PropertyResponse response =
                verificationService.suspendProperty(
                        propertyId,
                        jwt.getSubject(),
                        request
                );

        return ResponseEntity.ok(response);
    }

    // RESTORE A SPECIFIC PROPERTY
    // PATCH /api/admin/properties/{propertyId}/restore

    @PatchMapping("/{propertyId}/restore")
    public ResponseEntity<PropertyResponse> restoreProperty(
            @PathVariable String propertyId,
            @AuthenticationPrincipal Jwt jwt) {

        PropertyResponse response =
                verificationService.restoreProperty(
                        propertyId,
                        jwt.getSubject()
                );

        return ResponseEntity.ok(response);
    }

    // APPROVE PROPERTY
    // PATCH /api/admin/properties/{propertyId}/approve

    @PatchMapping("/{propertyId}/approve")
    public ResponseEntity<PropertyResponse> approveProperty(
            @PathVariable String propertyId,
            @AuthenticationPrincipal Jwt jwt) {

        PropertyResponse response =
                verificationService.approveProperty(
                        propertyId,
                        jwt.getSubject()
                );

        return ResponseEntity.ok(response);
    }

    // REJECT PROPERTY
    // PATCH /api/admin/properties/{propertyId}/reject

    @PatchMapping("/{propertyId}/reject")
    public ResponseEntity<PropertyResponse> rejectProperty(
            @PathVariable String propertyId,
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody PropertyReviewRequest request) {

        PropertyResponse response =
                verificationService.rejectProperty(
                        propertyId,
                        jwt.getSubject(),
                        request
                );

        return ResponseEntity.ok(response);
    }

    // GET PENDING LOCATION CHANGE REQUESTS
    @GetMapping("/location-change-requests/pending")
    public ResponseEntity<List<LocationChangeRequestResponse>> getPendingLocationChangeRequests() {

        List<LocationChangeRequestResponse> responses =
                locationChangeService.getPendingRequests().stream()
                        .map(LocationChangeRequestResponse::new)
                        .toList();

        return ResponseEntity.ok(responses);
    }

    // APPROVE LOCATION CHANGE REQUEST
    @PatchMapping("/location-change-requests/{requestId}/approve")
    public ResponseEntity<LocationChangeRequestResponse> approveLocationChangeRequest(
            @PathVariable String requestId,
            @AuthenticationPrincipal Jwt jwt) {

        LocationChangeRequest approvedRequest =
                locationChangeService.approveRequest(
                        requestId,
                        jwt.getSubject()
                );

        return ResponseEntity.ok(
                new LocationChangeRequestResponse(approvedRequest)
        );
    }

    // REJECT LOCATION CHANGE REQUEST
    @PatchMapping("/location-change-requests/{requestId}/reject")
    public ResponseEntity<LocationChangeRequestResponse> rejectLocationChangeRequest(
            @PathVariable String requestId,
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody LocationChangeReviewRequest request) {

        LocationChangeRequest rejectedRequest =
                locationChangeService.rejectRequest(
                        requestId,
                        jwt.getSubject(),
                        request
                );

        return ResponseEntity.ok(
                new LocationChangeRequestResponse(rejectedRequest)
        );
    }
}