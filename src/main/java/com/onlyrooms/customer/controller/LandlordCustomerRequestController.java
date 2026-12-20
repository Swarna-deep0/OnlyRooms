package com.onlyrooms.customer.controller;

import com.onlyrooms.customer.dto.CustomerRequestDtos.BookingResponse;
import com.onlyrooms.customer.dto.CustomerRequestDtos.Page;
import com.onlyrooms.customer.service.CustomerBookingService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/landlord/customer-requests")
public class LandlordCustomerRequestController {
    private final CustomerBookingService bookings;

    public LandlordCustomerRequestController(CustomerBookingService bookings) {
        this.bookings = bookings;
    }

    @GetMapping("/booking-requests")
    public ResponseEntity<Page<BookingResponse>> bookings(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(bookings.forLandlord(jwt == null ? null : jwt.getSubject(), page, size));
    }
}
