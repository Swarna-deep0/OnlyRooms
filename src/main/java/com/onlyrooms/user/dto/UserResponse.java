package com.onlyrooms.user.dto;

import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.auth.host.HostAuthMode;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDateTime;

public class UserResponse {

    private String id;
    private String fullName;
    private String email;
    private String phone;
    private UserRole role;
    private boolean emailVerified;
    private boolean phoneVerified;
    private LocalDateTime createdAt;
    private HostAuthMode hostAuthMode;
    private Boolean hostIdentityReady;

    public UserResponse(String id, String fullName, String email,
                        String phone, UserRole role,
                        boolean emailVerified,
                        boolean phoneVerified,
                        LocalDateTime createdAt) {

        this.id = id;
        this.fullName = fullName;
        this.email = email;
        this.phone = phone;
        this.role = role;
        this.emailVerified = emailVerified;
        this.phoneVerified = phoneVerified;
        this.createdAt = createdAt;
    }

    public UserResponse withHostIdentity(HostAuthMode method, boolean ready) {
        this.hostAuthMode = method;
        this.hostIdentityReady = method == null ? null : ready;
        return this;
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public HostAuthMode getHostAuthMode() { return hostAuthMode; }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public Boolean getHostIdentityReady() { return hostIdentityReady; }

    public String getId() {
        return id;
    }

    public String getFullName() {
        return fullName;
    }

    public String getEmail() {
        return email;
    }

    public String getPhone() {
        return phone;
    }

    public UserRole getRole() {
        return role;
    }

    public boolean isEmailVerified() {
        return emailVerified;
    }

    public boolean isPhoneVerified() {
        return phoneVerified;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }
}