package com.onlyrooms.customer.controller;

import com.onlyrooms.customer.dto.CustomerRequestDtos.AccountResponse;
import com.onlyrooms.customer.dto.CustomerRequestDtos.BookingCreateRequest;
import com.onlyrooms.customer.dto.CustomerRequestDtos.BookingResponse;
import com.onlyrooms.customer.dto.CustomerRequestDtos.CancelRequest;
import com.onlyrooms.customer.dto.CustomerRequestDtos.Page;
import com.onlyrooms.customer.dto.CustomerRequestDtos.SupportCreateRequest;
import com.onlyrooms.customer.dto.CustomerRequestDtos.SupportResponse;
import com.onlyrooms.customer.service.CustomerAccessService;
import com.onlyrooms.customer.service.CustomerBookingService;
import com.onlyrooms.customer.service.CustomerSupportService;
import com.onlyrooms.user.entity.UserRole;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/tenant/customer")
public class TenantCustomerController {
    private final CustomerAccessService access;
    private final CustomerBookingService bookings;
    private final CustomerSupportService support;

    public TenantCustomerController(CustomerAccessService access, CustomerBookingService bookings,
            CustomerSupportService support) {
        this.access = access;
        this.bookings = bookings;
        this.support = support;
    }

    @GetMapping("/account")
    public ResponseEntity<AccountResponse> account(@AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(AccountResponse.from(access.require(subject(jwt), UserRole.TENANT, false)));
    }

    @PostMapping("/booking-requests")
    public ResponseEntity<BookingResponse> createBooking(@AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody BookingCreateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(bookings.create(subject(jwt), request));
    }

    @GetMapping("/booking-requests")
    public ResponseEntity<Page<BookingResponse>> bookings(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(bookings.forCustomer(subject(jwt), page, size));
    }

    @PatchMapping("/booking-requests/{id}/cancel")
    public ResponseEntity<BookingResponse> cancel(@AuthenticationPrincipal Jwt jwt,
            @PathVariable("id") String id, @Valid @RequestBody CancelRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(bookings.cancel(subject(jwt), id, request.expectedRevision()));
    }

    @PostMapping("/support-requests")
    public ResponseEntity<SupportResponse> createSupport(@AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody SupportCreateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(support.create(subject(jwt), request));
    }

    @GetMapping("/support-requests")
    public ResponseEntity<Page<SupportResponse>> support(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(support.forCustomer(subject(jwt), page, size));
    }

    private String subject(Jwt jwt) { return jwt == null ? null : jwt.getSubject(); }
}
