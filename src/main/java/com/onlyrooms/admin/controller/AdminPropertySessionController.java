package com.onlyrooms.admin.controller;

import com.onlyrooms.property.dto.PropertyMonitoringPage;
import com.onlyrooms.property.dto.PropertyMonitoringResponse;
import com.onlyrooms.property.entity.PropertySessionEvent;
import com.onlyrooms.property.service.PropertySessionHistoryService;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/properties")
@ConditionalOnProperty(
        prefix = "onlyrooms.session",
        name = "api-enabled",
        havingValue = "true",
        matchIfMissing = false
)
public class AdminPropertySessionController {

    private final PropertySessionHistoryService history;

    public AdminPropertySessionController(
            PropertySessionHistoryService history) {

        this.history = history;
    }

    @GetMapping("/all")
    public ResponseEntity<
            PropertyMonitoringPage<PropertyMonitoringResponse>>
            getAllProperties(
                    @AuthenticationPrincipal Jwt jwt,
                    @RequestParam(name = "page", defaultValue = "0")
                    int page,
                    @RequestParam(name = "size", defaultValue = "20")
                    int size) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(history.getAdminProperties(
                        jwt.getSubject(),
                        page,
                        size
                ));
    }

    @GetMapping("/{propertyId}/session-history")
    public ResponseEntity<
            PropertyMonitoringPage<PropertySessionEvent>>
            getPropertyHistory(
                    @AuthenticationPrincipal Jwt jwt,
                    @PathVariable("propertyId") String propertyId,
                    @RequestParam(name = "page", defaultValue = "0")
                    int page,
                    @RequestParam(name = "size", defaultValue = "20")
                    int size) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(history.getAdminPropertyHistory(
                        jwt.getSubject(),
                        propertyId,
                        page,
                        size
                ));
    }

    @GetMapping("/session-activity")
    public ResponseEntity<
            PropertyMonitoringPage<PropertySessionEvent>>
            getSessionActivity(
                    @AuthenticationPrincipal Jwt jwt,
                    @RequestParam(name = "page", defaultValue = "0")
                    int page,
                    @RequestParam(name = "size", defaultValue = "20")
                    int size) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(history.getAdminActivity(
                        jwt.getSubject(),
                        page,
                        size
                ));
    }
}
