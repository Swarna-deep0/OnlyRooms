package com.onlyrooms.property.controller;

import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PropertySessionCapabilitiesController {

    private final boolean sessionEnabled;
    private final boolean enforcementEnabled;

    public PropertySessionCapabilitiesController(
            @Value("${onlyrooms.session.api-enabled:false}")
            boolean sessionEnabled,
            @Value("${onlyrooms.session.enforcement-enabled:false}")
            boolean enforcementEnabled) {

        this.sessionEnabled = sessionEnabled;
        this.enforcementEnabled =
                sessionEnabled || enforcementEnabled;
    }

    @GetMapping("/api/properties/session-capabilities")
    public ResponseEntity<Map<String, Boolean>>
            getCapabilities() {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(Map.of(
                        "liveSessionEnabled",
                        sessionEnabled,
                        "enforcementEnabled",
                        enforcementEnabled
                ));
    }
}
