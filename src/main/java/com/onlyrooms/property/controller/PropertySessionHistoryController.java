package com.onlyrooms.property.controller;

import com.onlyrooms.property.dto.PropertyMonitoringPage;
import com.onlyrooms.property.entity.PropertySessionEvent;
import com.onlyrooms.property.service.PropertySessionHistoryService;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/properties/{propertyId}/session-history")
@ConditionalOnProperty(
        prefix = "onlyrooms.session",
        name = "api-enabled",
        havingValue = "true",
        matchIfMissing = false
)
public class PropertySessionHistoryController {

    private final PropertySessionHistoryService history;

    public PropertySessionHistoryController(
            PropertySessionHistoryService history) {

        this.history = history;
    }

    @GetMapping
    public ResponseEntity<
            PropertyMonitoringPage<PropertySessionEvent>>
            getHistory(
                    @AuthenticationPrincipal Jwt jwt,
                    @PathVariable("propertyId") String propertyId,
                    @RequestParam(name = "page", defaultValue = "0")
                    int page,
                    @RequestParam(name = "size", defaultValue = "20")
                    int size) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(history.getOwnerHistory(
                        jwt.getSubject(),
                        propertyId,
                        page,
                        size
                ));
    }
}
