package com.onlyrooms.landlord.controller;

import com.onlyrooms.landlord.dto.HostApplicationCapabilities;
import com.onlyrooms.landlord.dto.HostApplicationResponse;
import com.onlyrooms.landlord.service.HostApplicationService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/landlord/host-application")
public class HostApplicationController {
    private final HostApplicationService applications;

    public HostApplicationController(HostApplicationService applications) {
        this.applications = applications;
    }

    @GetMapping("/capabilities")
    public ResponseEntity<HostApplicationCapabilities> capabilities() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(applications.capabilities());
    }

    @GetMapping
    public ResponseEntity<HostApplicationResponse> current(@AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(applications.getForLandlord(jwt.getSubject()));
    }

    @PostMapping
    public ResponseEntity<HostApplicationResponse> submit(@AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(applications.submit(jwt.getSubject()));
    }
}
