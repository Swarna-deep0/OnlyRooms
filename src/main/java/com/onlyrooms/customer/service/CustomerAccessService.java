package com.onlyrooms.customer.service;

import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class CustomerAccessService {
    private final UserRepository users;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.onlyrooms.auth.customer.CustomerPhoneDemo customerPhoneDemo;

    public CustomerAccessService(UserRepository users) { this.users = users; }

    public User require(String actorId, UserRole role, boolean verified) {
        if (actorId == null || actorId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sign in to continue.");
        }
        User user = users.findById(actorId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sign in to continue."));
        if (user.getRole() != role) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This account cannot perform this action.");
        }
        if (verified && (!user.isEmailVerified() || !user.isPhoneVerified())
                && !(customerPhoneDemo != null && customerPhoneDemo.enabled() && role == UserRole.TENANT && user.isCustomerDemoPhone())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Verify your email and phone before continuing.");
        }
        return user;
    }
}
