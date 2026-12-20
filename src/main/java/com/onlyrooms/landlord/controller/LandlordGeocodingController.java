package com.onlyrooms.landlord.controller;

import com.onlyrooms.landlord.service.LandlordGeocodingService;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/landlord/geocoding")
public class LandlordGeocodingController {

    private final LandlordGeocodingService service;

    public LandlordGeocodingController(
            LandlordGeocodingService service) {
        this.service = service;
    }

    @GetMapping("/search")
    public ResponseEntity<String> search(
            @RequestParam("q") String query) {

        return response(service.search(query));
    }

    @GetMapping("/reverse")
    public ResponseEntity<String> reverse(
            @RequestParam("lat") double latitude,
            @RequestParam("lon") double longitude) {

        return response(
                service.reverse(latitude, longitude)
        );
    }

    private ResponseEntity<String> response(String body) {

        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .body(body);
    }
}
