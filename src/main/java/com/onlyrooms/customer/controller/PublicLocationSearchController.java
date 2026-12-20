package com.onlyrooms.customer.controller;

import com.onlyrooms.landlord.service.LandlordGeocodingService;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Reuses the configured provider, bounded cache and shared upstream rate limit. */
@RestController
@RequestMapping("/api/public/locations")
public class PublicLocationSearchController {
    private final LandlordGeocodingService geocoding;

    public PublicLocationSearchController(LandlordGeocodingService geocoding) {
        this.geocoding = geocoding;
    }

    @GetMapping("/search")
    public ResponseEntity<String> search(@RequestParam("q") String query) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore()).body(geocoding.search(query));
    }
}
