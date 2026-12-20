package com.onlyrooms.user.entity;

import com.onlyrooms.auth.host.HostAuthMode;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;

@Document(collection = "users")
public class User {

    @Id
    private String id;

    private String fullName;

    @Indexed(unique = true, name = "uq_users_email_present", partialFilter = "{'email': {'$type': 'string'}}")
    private String email;

    @Indexed(unique = true, name = "uq_users_phone_present", partialFilter = "{'phone': {'$type': 'string'}}")
    private String phone;

    private HostAuthMode hostAuthMode;

    @Indexed(unique = true, name = "uq_users_google_subject_present", partialFilter = "{'googleSubject': {'$type': 'string'}}")
    private String googleSubject;

    private String password;
    private boolean customerDemoPhone;
    private String customerContactEmail;
    private boolean customerWhatsAppOptIn;

    public boolean isCustomerDemoPhone() { return customerDemoPhone; }
    public void setCustomerDemoPhone(boolean value) { customerDemoPhone = value; }
    public String getCustomerContactEmail() { return customerContactEmail; }
    public void setCustomerContactEmail(String value) { customerContactEmail = value; }
    public boolean isCustomerWhatsAppOptIn() { return customerWhatsAppOptIn; }
    public void setCustomerWhatsAppOptIn(boolean value) { customerWhatsAppOptIn = value; }

    private UserRole role;

    private boolean emailVerified;

    private boolean phoneVerified;

    private LocalDateTime createdAt;

    public User() {
    }

    public User(String fullName, String email, String phone,
                String password, UserRole role) {

        this.fullName = fullName;
        this.email = email;
        this.phone = phone;
        this.password = password;
        this.role = role;
        this.emailVerified = false;
        this.phoneVerified = false;
        this.createdAt = LocalDateTime.now();
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getFullName() {
        return fullName;
    }

    public void setFullName(String fullName) {
        this.fullName = fullName;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getPhone() {
        return phone;
    }

    public void setPhone(String phone) {
        this.phone = phone;
    }

    public HostAuthMode getHostAuthMode() { return hostAuthMode; }
    public void setHostAuthMode(HostAuthMode value) { hostAuthMode = value; }
    public String getGoogleSubject() { return googleSubject; }
    public void setGoogleSubject(String value) { googleSubject = value; }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public UserRole getRole() {
        return role;
    }

    public void setRole(UserRole role) {
        this.role = role;
    }

    public boolean isEmailVerified() {
        return emailVerified;
    }

    public void setEmailVerified(boolean emailVerified) {
        this.emailVerified = emailVerified;
    }

    public boolean isPhoneVerified() {
        return phoneVerified;
    }

    public void setPhoneVerified(boolean phoneVerified) {
        this.phoneVerified = phoneVerified;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}