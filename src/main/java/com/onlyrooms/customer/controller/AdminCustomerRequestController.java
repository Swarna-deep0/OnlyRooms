package com.onlyrooms.customer.controller;

import com.onlyrooms.customer.dto.CustomerRequestDtos.BookingResponse;
import com.onlyrooms.customer.dto.CustomerRequestDtos.Page;
import com.onlyrooms.customer.dto.CustomerRequestDtos.SupportResponse;
import com.onlyrooms.customer.dto.CustomerRequestDtos.SupportUpdateRequest;
import com.onlyrooms.customer.service.CustomerBookingService;
import com.onlyrooms.customer.service.CustomerSupportService;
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

@RestController
@RequestMapping("/api/admin/customer-requests")
public class AdminCustomerRequestController {
    private final CustomerBookingService bookings;
    private final CustomerSupportService support;

    public AdminCustomerRequestController(CustomerBookingService bookings,
            CustomerSupportService support) {
        this.bookings = bookings;
        this.support = support;
    }

    @GetMapping("/booking-requests")
    public ResponseEntity<Page<BookingResponse>> bookings(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(bookings.forAdmin(subject(jwt), page, size));
    }

    @GetMapping("/support-requests")
    public ResponseEntity<Page<SupportResponse>> support(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(support.forAdmin(subject(jwt), page, size));
    }

    @PatchMapping("/support-requests/{id}")
    public ResponseEntity<SupportResponse> reply(@AuthenticationPrincipal Jwt jwt,
            @PathVariable("id") String id, @Valid @RequestBody SupportUpdateRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(support.update(subject(jwt), id, request));
    }

    private String subject(Jwt jwt) { return jwt == null ? null : jwt.getSubject(); }
}
