package com.onlyrooms.admin.controller;

import com.onlyrooms.landlord.dto.HostApplicationCapabilities;
import com.onlyrooms.landlord.dto.HostApplicationDecisionRequest;
import com.onlyrooms.landlord.dto.HostApplicationPage;
import com.onlyrooms.landlord.dto.HostApplicationResponse;
import com.onlyrooms.landlord.entity.HostApplicationStatus;
import com.onlyrooms.landlord.service.HostApplicationService;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/host-applications")
public class AdminHostApplicationController {
    private final HostApplicationService applications;

    public AdminHostApplicationController(HostApplicationService applications) {
        this.applications = applications;
    }

    @GetMapping("/capabilities")
    public ResponseEntity<HostApplicationCapabilities> capabilities() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(applications.capabilities());
    }

    @GetMapping
    public ResponseEntity<HostApplicationPage> list(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(name = "status", defaultValue = "PENDING") HostApplicationStatus status,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(applications.listForAdmin(jwt.getSubject(), status, page, size));
    }

    @PatchMapping("/{applicationId}/approve")
    public ResponseEntity<HostApplicationResponse> approve(
            @AuthenticationPrincipal Jwt jwt, @PathVariable("applicationId") String applicationId,
            @Valid @RequestBody HostApplicationDecisionRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(applications.review(jwt.getSubject(), applicationId, request, true));
    }

    @PatchMapping("/{applicationId}/reject")
    public ResponseEntity<HostApplicationResponse> reject(
            @AuthenticationPrincipal Jwt jwt, @PathVariable("applicationId") String applicationId,
            @Valid @RequestBody HostApplicationDecisionRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(applications.review(jwt.getSubject(), applicationId, request, false));
    }
}
