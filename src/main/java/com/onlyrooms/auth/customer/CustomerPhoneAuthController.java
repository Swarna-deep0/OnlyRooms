package com.onlyrooms.auth.customer;

import com.onlyrooms.auth.dto.LoginResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth/customer/phone")
public class CustomerPhoneAuthController {
    private final CustomerPhoneAuthService service;
    public CustomerPhoneAuthController(CustomerPhoneAuthService service) { this.service = service; }
    public record Request(String phone) {}
    public record Verification(String phone, String challengeId, String otp, boolean whatsappOptIn) {}
    @PostMapping("/request")
    public ResponseEntity<CustomerPhoneAuthService.Challenge> request(@RequestBody Request body, HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.request(body.phone(), request.getRemoteAddr()));
    }
    @PostMapping("/verify")
    public ResponseEntity<LoginResponse> verify(@RequestBody Verification body, HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.verify(body.phone(), body.challengeId(), body.otp(), body.whatsappOptIn(), request.getRemoteAddr()));
    }
}
