package com.onlyrooms.auth.host;

import com.onlyrooms.auth.dto.LoginResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
public class HostQuickAuthController {
    private final HostQuickAuthService service;
    public HostQuickAuthController(HostQuickAuthService service) { this.service = service; }
    public record Phone(@NotBlank @Pattern(regexp="[0-9]{10}") String phone) {}
    public record Code(@NotBlank @Pattern(regexp="[0-9]{10}") String phone,
            @NotBlank @Size(max=36) String challengeId, @NotBlank @Pattern(regexp="[0-9]{6}") String otp) {}
    public record Google(@NotBlank @Size(max=16384) String credential, @NotBlank @Size(max=72) String nonce) {}
    public record Name(@NotBlank @Size(min=3,max=100) String fullName) {}
    private static <T> ResponseEntity<T> noStore(T data) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(data); }
    @GetMapping("/api/auth/host/capabilities")
    public ResponseEntity<HostQuickAuthService.Capabilities> capabilities() { return noStore(service.capabilities()); }
    @PostMapping("/api/auth/host/phone/request")
    public ResponseEntity<HostQuickAuthService.PhoneChallenge> request(@Valid @RequestBody Phone body) { return noStore(service.requestPhone(body.phone())); }
    @PostMapping("/api/auth/host/phone/verify")
    public ResponseEntity<LoginResponse> verify(@Valid @RequestBody Code body) { return noStore(service.verifyPhone(body.phone(),body.challengeId(),body.otp())); }
    @PostMapping("/api/auth/host/google/challenge")
    public ResponseEntity<HostQuickAuthService.GoogleChallenge> googleChallenge() { return noStore(service.startGoogle()); }
    @PostMapping("/api/auth/host/google/verify")
    public ResponseEntity<LoginResponse> googleVerify(@Valid @RequestBody Google body) { return noStore(service.verifyGoogle(body.credential(),body.nonce())); }
    @PatchMapping("/api/landlord/account/name")
    public ResponseEntity<Map<String,String>> name(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Name body) {
        return noStore(service.completeName(jwt.getSubject(),body.fullName()));
    }
}
