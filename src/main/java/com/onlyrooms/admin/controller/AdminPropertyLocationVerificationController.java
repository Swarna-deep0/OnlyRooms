package com.onlyrooms.admin.controller;

import com.onlyrooms.admin.dto.PropertyLocationVerificationRequest;
import com.onlyrooms.admin.dto.PropertyLocationVerificationSnapshot;
import com.onlyrooms.admin.service.AdminPropertyLocationVerificationService;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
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
@RequestMapping("/api/admin/properties/{propertyId}/location-verification")
@ConditionalOnProperty(
        prefix = "onlyrooms.session", name = "api-enabled", havingValue = "true")
public class AdminPropertyLocationVerificationController {

    private final AdminPropertyLocationVerificationService service;

    public AdminPropertyLocationVerificationController(
            AdminPropertyLocationVerificationService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<PropertyLocationVerificationSnapshot> preview(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("propertyId") String propertyId) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.preview(subject(jwt), propertyId));
    }

    @PatchMapping
    public ResponseEntity<PropertyLocationVerificationSnapshot> confirm(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("propertyId") String propertyId,
            @Valid @RequestBody PropertyLocationVerificationRequest request) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.confirm(subject(jwt), propertyId, request));
    }

    private String subject(Jwt jwt) {
        return jwt == null ? null : jwt.getSubject();
    }
}
