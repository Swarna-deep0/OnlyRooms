package com.onlyrooms.auth.controller;

import com.onlyrooms.auth.dto.ForgotPasswordRequest;
import com.onlyrooms.auth.dto.LoginRequest;
import com.onlyrooms.auth.dto.LoginResponse;
import com.onlyrooms.auth.dto.OtpRequest;
import com.onlyrooms.auth.dto.OtpVerificationRequest;
import com.onlyrooms.auth.dto.ResetPasswordRequest;
import com.onlyrooms.auth.service.AuthService;
import com.onlyrooms.auth.service.OtpService;
import com.onlyrooms.common.exception.EmailAlreadyRegisteredException;
import com.onlyrooms.common.exception.PhoneAlreadyRegisteredException;
import com.onlyrooms.user.dto.UserRegistrationRequest;
import com.onlyrooms.user.dto.UserResponse;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.service.UserService;
import jakarta.validation.Valid;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/** Customer-only entry points; shared legacy host/admin contracts stay intact. */
@RestController
@RequestMapping("/api/auth/customer")
public class CustomerAuthController {
    private final AuthService auth;
    private final OtpService otp;
    private final UserService users;

    public CustomerAuthController(AuthService auth, OtpService otp, UserService users) {
        this.auth = auth;
        this.otp = otp;
        this.users = users;
    }

    @PostMapping("/login")
    public ResponseEntity<LoginResponse> login(@Valid @RequestBody LoginRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(auth.loginCustomer(request));
    }

    @PostMapping("/register")
    public ResponseEntity<UserResponse> register(@Valid @RequestBody UserRegistrationRequest request) {
        if (request.getRole() != UserRole.TENANT) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid account registration.");
        }
        try {
            return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                    .body(users.registerUser(request));
        } catch (EmailAlreadyRegisteredException | PhoneAlreadyRegisteredException | DuplicateKeyException ex) {
            // Global uniqueness remains necessary for the legacy identity model.
            // Never reveal which identifier collided or which role owns it.
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Unable to create an account with these details. Check them or sign in.");
        }
    }

    @PostMapping("/request-otp")
    public ResponseEntity<Map<String, String>> requestOtp(@Valid @RequestBody OtpRequest request) {
        return message(otp.requestCustomerOtp(request.getDestination(), request.getPurpose()));
    }

    @PostMapping("/verify-otp")
    public ResponseEntity<Map<String, String>> verifyOtp(@Valid @RequestBody OtpVerificationRequest request) {
        return message(otp.verifyCustomerOtp(request.getDestination(), request.getOtp(), request.getPurpose()));
    }

    @PostMapping("/forgot-password/request-otp")
    public ResponseEntity<Map<String, String>> requestPasswordReset(@Valid @RequestBody ForgotPasswordRequest request) {
        return message(otp.requestCustomerPasswordResetOtp(request.getEmail()));
    }

    @PostMapping("/forgot-password/reset")
    public ResponseEntity<Map<String, String>> resetPassword(@Valid @RequestBody ResetPasswordRequest request) {
        return message(otp.resetCustomerPassword(request.getEmail(), request.getOtp(),
                request.getNewPassword(), request.getConfirmPassword()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> invalidArgument(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                .body(Map.of("message", "Check the details and try again."));
    }

    private ResponseEntity<Map<String, String>> message(String message) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("message", message));
    }
}
