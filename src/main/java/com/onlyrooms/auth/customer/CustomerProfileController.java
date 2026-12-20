package com.onlyrooms.auth.customer;

import com.onlyrooms.customer.service.CustomerAccessService;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/tenant/customer")
public class CustomerProfileController {
    private final CustomerAccessService access;
    private final CustomerPhoneDemo demo;
    private final MongoTemplate mongo;
    public CustomerProfileController(CustomerAccessService access, CustomerPhoneDemo demo, MongoTemplate mongo) {
        this.access = access; this.demo = demo; this.mongo = mongo;
    }
    public record Profile(String fullName, String phone, String contactEmail, boolean whatsappOptIn) {}
    public record UpdateProfile(String fullName, String contactEmail, boolean whatsappOptIn) {}
    private User owner(Jwt jwt) { return access.require(jwt.getSubject(), UserRole.TENANT, false); }
    private Profile profile(User u) {
        return new Profile(u.getFullName(), u.getPhone(), u.getCustomerContactEmail() != null ? u.getCustomerContactEmail() : u.getEmail(), u.isCustomerWhatsAppOptIn());
    }
    @GetMapping("/profile")
    public ResponseEntity<Profile> get(@AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(profile(owner(jwt)));
    }
    @PatchMapping("/profile")
    public ResponseEntity<Profile> update(@AuthenticationPrincipal Jwt jwt, @RequestBody UpdateProfile input) {
        User u = owner(jwt);
        String name = input.fullName() == null ? "" : input.fullName().trim();
        String email = input.contactEmail() == null ? "" : input.contactEmail().trim();
        if (name.length() < 2 || name.length() > 100 || name.chars().anyMatch(Character::isISOControl)
                || email.length() > 254 || (!email.isEmpty() && !email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Check your name and contact email.");
        // Contact email is a preference, never a verified identity or recovery address.
        var result = mongo.updateFirst(Query.query(Criteria.where("_id").is(u.getId()).and("role").is(UserRole.TENANT)),
                new Update().set("fullName", name).set("customerContactEmail", email)
                        .set("customerWhatsAppOptIn", input.whatsappOptIn()), User.class);
        if (result.getMatchedCount() != 1) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sign in again.");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Profile(name, u.getPhone(), email, input.whatsappOptIn()));
    }
    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@AuthenticationPrincipal Jwt jwt) {
        owner(jwt); demo.close(jwt); return ResponseEntity.noContent().build();
    }
}
