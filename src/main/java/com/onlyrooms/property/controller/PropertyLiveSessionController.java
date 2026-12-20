package com.onlyrooms.property.controller;

import com.onlyrooms.property.dto.PropertyLiveSessionRequest;
import com.onlyrooms.property.dto.PropertyLiveSessionResponse;
import com.onlyrooms.property.service.PropertyLiveSessionService;

import jakarta.validation.Valid;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/properties/{propertyId}/live-session")
@ConditionalOnProperty(
        prefix = "onlyrooms.session",
        name = "api-enabled",
        havingValue = "true",
        matchIfMissing = false
)
public class PropertyLiveSessionController {

    private final PropertyLiveSessionService sessionService;

    public PropertyLiveSessionController(
            PropertyLiveSessionService sessionService) {

        this.sessionService = sessionService;
    }

    @GetMapping
    public ResponseEntity<PropertyLiveSessionResponse> getSession(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("propertyId") String propertyId) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(sessionService.getSession(
                        jwt.getSubject(),
                        propertyId
                ));
    }

    @PatchMapping
    public ResponseEntity<PropertyLiveSessionResponse> changeSession(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("propertyId") String propertyId,
            @Valid @RequestBody PropertyLiveSessionRequest request) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(sessionService.changeSession(
                        jwt.getSubject(),
                        propertyId,
                        request.live()
                ));
    }
}
