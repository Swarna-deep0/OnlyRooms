package com.onlyrooms.admin.controller;

import com.onlyrooms.admin.dto.AdminLiveOwnerPage;
import com.onlyrooms.admin.dto.AdminOwnerPropertiesResponse;
import com.onlyrooms.admin.service.AdminLiveMonitoringService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/live-monitoring")
@ConditionalOnProperty(prefix = "onlyrooms.session", name = "api-enabled", havingValue = "true")
public class AdminLiveMonitoringController {

    private final AdminLiveMonitoringService monitoring;

    public AdminLiveMonitoringController(AdminLiveMonitoringService monitoring) {
        this.monitoring = monitoring;
    }

    @GetMapping("/owners")
    public ResponseEntity<AdminLiveOwnerPage> owners(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(monitoring.getOwners(jwt.getSubject(), page, size));
    }

    @GetMapping("/owners/{ownerId}/properties")
    public ResponseEntity<AdminOwnerPropertiesResponse> properties(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("ownerId") String ownerId,
            @RequestParam(name = "scope", defaultValue = "live") String scope,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(monitoring.getOwnerProperties(jwt.getSubject(), ownerId, scope, page, size));
    }
}
