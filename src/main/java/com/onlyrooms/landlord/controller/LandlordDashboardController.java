package com.onlyrooms.landlord.controller;

import com.onlyrooms.customer.dto.CustomerRequestDtos.BookingResponse;
import com.onlyrooms.landlord.dto.LandlordDashboardDtos.OwnedProperty;
import com.onlyrooms.landlord.dto.LandlordDashboardDtos.RequestPage;
import com.onlyrooms.landlord.dto.LandlordDashboardDtos.StatusUpdate;
import com.onlyrooms.landlord.dto.LandlordDashboardDtos.Summary;
import com.onlyrooms.landlord.service.LandlordDashboardService;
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

import java.util.List;

@RestController
@RequestMapping("/api/landlord")
public class LandlordDashboardController {
    private final LandlordDashboardService dashboard;

    public LandlordDashboardController(LandlordDashboardService dashboard) {
        this.dashboard = dashboard;
    }

    @GetMapping("/requests")
    public ResponseEntity<RequestPage> requests(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return noStore(dashboard.requests(subject(jwt), page, size));
    }

    @GetMapping("/requests/{requestId}")
    public ResponseEntity<BookingResponse> request(@AuthenticationPrincipal Jwt jwt,
            @PathVariable("requestId") String requestId) {
        return noStore(dashboard.request(subject(jwt), requestId));
    }

    @PatchMapping("/requests/{requestId}")
    public ResponseEntity<BookingResponse> update(@AuthenticationPrincipal Jwt jwt,
            @PathVariable("requestId") String requestId, @Valid @RequestBody StatusUpdate update) {
        return noStore(dashboard.updateRequest(subject(jwt), requestId, update));
    }

    @GetMapping("/properties")
    public ResponseEntity<List<OwnedProperty>> properties(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(name = "status", required = false) String status) {
        return noStore(dashboard.properties(subject(jwt), status));
    }

    @GetMapping("/dashboard/summary")
    public ResponseEntity<Summary> summary(@AuthenticationPrincipal Jwt jwt) {
        return noStore(dashboard.summary(subject(jwt)));
    }

    private String subject(Jwt jwt) { return jwt == null ? null : jwt.getSubject(); }

    private <T> ResponseEntity<T> noStore(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }
}
