package com.onlyrooms.property.controller;

import com.onlyrooms.property.service.PropertyDiscoveryStreamService;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@ConditionalOnProperty(
        prefix = "onlyrooms.session",
        name = "api-enabled",
        havingValue = "true",
        matchIfMissing = false
)
public class PropertyDiscoveryStreamController {

    private final PropertyDiscoveryStreamService streams;

    public PropertyDiscoveryStreamController(
            PropertyDiscoveryStreamService streams) {

        this.streams = streams;
    }

    @GetMapping(
            value = "/api/public/discovery-events",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE
    )
    public ResponseEntity<SseEmitter> subscribe() {

        var emitter = streams.subscribe();

        if (emitter.isEmpty()) {

            return ResponseEntity
                    .status(HttpStatus.SERVICE_UNAVAILABLE)
                    .header("Retry-After", "5")
                    .cacheControl(CacheControl.noStore())
                    .build();
        }

        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .cacheControl(CacheControl.noStore())
                .header("X-Accel-Buffering", "no")
                .body(emitter.get());
    }
}
