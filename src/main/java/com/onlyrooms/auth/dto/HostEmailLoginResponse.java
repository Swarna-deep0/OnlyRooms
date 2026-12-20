package com.onlyrooms.auth.dto;

/** Either a normal landlord login or the next contact-verification step, never both. */
public record HostEmailLoginResponse(LoginResponse login, Verification verification) {
    public record Verification(String email, String phone,
            boolean emailVerified, boolean phoneVerified) {}
}
