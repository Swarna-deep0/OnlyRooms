package com.onlyrooms.auth.host;

import com.mongodb.MongoWriteException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.ReplaceOptions;
import com.mongodb.client.model.ReturnDocument;
import com.onlyrooms.auth.dto.LoginResponse;
import com.onlyrooms.auth.service.JwtService;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;

/** Single-instance demo authentication. Never treats console OTP as real SMS verification. */
@Service
public class HostQuickAuthService {
    private static final Logger log = LoggerFactory.getLogger(HostQuickAuthService.class);
    private final HostAuthFeature feature;
    private final UserRepository users;
    private final MongoTemplate mongo;
    private final PasswordEncoder encoder;
    private final JwtService jwt;
    private final GoogleHostTokenVerifier google;
    private final SecureRandom random = new SecureRandom();
    private final RateLimit issuance = new RateLimit(30);
    private final RateLimit verification = new RateLimit(120);

    public HostQuickAuthService(HostAuthFeature feature, UserRepository users, MongoTemplate mongo,
            PasswordEncoder encoder, JwtService jwt, GoogleHostTokenVerifier google) {
        this.feature = feature; this.users = users; this.mongo = mongo;
        this.encoder = encoder; this.jwt = jwt; this.google = google;
    }

    private MongoCollection<Document> challenges() { return mongo.getCollection("host_login_challenges"); }
    public record Capabilities(boolean enabled, boolean googleEnabled, String googleClientId) {}
    public record PhoneChallenge(String challengeId, int expiresIn, int resendAfter) {}
    public record GoogleChallenge(String nonce, int expiresIn) {}
    public Capabilities capabilities() { return new Capabilities(feature.enabled(), feature.googleEnabled(), feature.clientId()); }

    public PhoneChallenge requestPhone(String phone) {
        feature.requireEnabled();
        validatePhone(phone);
        issuance.take();
        Instant now = Instant.now();
        String id = UUID.randomUUID().toString();
        String otp = String.format(java.util.Locale.ROOT, "%06d", random.nextInt(1_000_000));
        String key = "phone:" + phone;
        Document document = new Document("_id", key).append("challengeId", id)
                .append("otpHash", encoder.encode(otp)).append("attempts", 0)
                .append("consumed", false).append("sentAt", Date.from(now))
                .append("expiresAt", Date.from(now.plusSeconds(300)));
        try {
            challenges().replaceOne(and(eq("_id", key), lte("sentAt", Date.from(now.minusSeconds(60)))),
                    document, new ReplaceOptions().upsert(true));
        } catch (MongoWriteException conflict) {
            if (conflict.getError().getCode() != 11000) throw conflict;
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Wait 60 seconds before requesting another code.");
        }
        // Deliberate demo output; never return the code through an HTTP response.
        log.warn("DEMO HOST OTP | Request: {} | Mobile ending: {} | OTP: {}", id.substring(0, 8), phone.substring(6), otp);
        return new PhoneChallenge(id, 300, 60);
    }

    public LoginResponse verifyPhone(String phone, String challengeId, String otp) {
        feature.requireEnabled(); validatePhone(phone); validateId(challengeId);
        if (otp == null || !otp.matches("[0-9]{6}")) throw invalidCode();
        verification.take();
        var current = and(eq("_id", "phone:" + phone), eq("challengeId", challengeId), eq("consumed", false),
                gt("expiresAt", new Date()));
        Document challenge = challenges().findOneAndUpdate(and(current, lt("attempts", 5)), inc("attempts", 1),
                new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER));
        if (challenge == null || !encoder.matches(otp, challenge.getString("otpHash"))) throw invalidCode();
        // At most one successful consume, including simultaneous correct submissions.
        if (challenges().updateOne(and(current, gt("expiresAt", new Date())),
                combine(set("consumed", true), unset("otpHash"))).getModifiedCount() != 1) throw invalidCode();
        User user = users.findByPhone(phone).orElse(null);
        if (user == null) {
            User candidate = new User("", null, phone, null, UserRole.LANDLORD);
            candidate.setHostAuthMode(HostAuthMode.DEMO_PHONE);
            // Console OTP is NOT proof of ownership of a real phone number.
            try { user = users.insert(candidate); }
            catch (DuplicateKeyException conflict) { user = users.findByPhone(phone).orElseThrow(HostQuickAuthService::accountConflict); }
        }
        if (user.getRole() != UserRole.LANDLORD || user.getHostAuthMode() != HostAuthMode.DEMO_PHONE
                || !phone.equals(user.getPhone())) throw accountConflict();
        return session(user);
    }

    public GoogleChallenge startGoogle() {
        feature.requireGoogle(); issuance.take();
        String nonce = UUID.randomUUID().toString() + UUID.randomUUID();
        challenges().insertOne(new Document("_id", "google:" + nonce).append("consumed", false)
                .append("expiresAt", Date.from(Instant.now().plusSeconds(600))));
        return new GoogleChallenge(nonce, 600);
    }

    public LoginResponse verifyGoogle(String credential, String nonce) {
        feature.requireGoogle();
        if (credential == null || credential.length() > 16384 || nonce == null || !nonce.matches("[0-9a-f-]{72}"))
            throw invalidCode();
        verification.take();
        var current = and(eq("_id", "google:" + nonce), eq("consumed", false), gt("expiresAt", new Date()));
        if (challenges().find(current).projection(new Document("_id", 1)).first() == null) throw invalidCode();
        GoogleHostTokenVerifier.Identity identity = google.verify(credential, nonce);
        if (challenges().updateOne(and(current, gt("expiresAt", new Date())), set("consumed", true)).getModifiedCount() != 1)
            throw invalidCode();
        User user = users.findByGoogleSubject(identity.subject()).orElse(null);
        if (user == null) {
            // No silent merge or role upgrade on email equality.
            if (users.existsByEmail(identity.email())) throw accountConflict();
            User candidate = new User("", identity.email(), null, null, UserRole.LANDLORD);
            candidate.setEmailVerified(true);
            candidate.setHostAuthMode(HostAuthMode.GOOGLE);
            candidate.setGoogleSubject(identity.subject());
            try { user = users.insert(candidate); }
            catch (DuplicateKeyException conflict) {
                user = users.findByGoogleSubject(identity.subject()).orElseThrow(HostQuickAuthService::accountConflict);
            }
        }
        if (user.getRole() != UserRole.LANDLORD || user.getHostAuthMode() != HostAuthMode.GOOGLE
                || !identity.subject().equals(user.getGoogleSubject())) throw accountConflict();
        return session(user);
    }

    public Map<String, String> completeName(String userId, String supplied) {
        feature.requireEnabled();
        String name = supplied == null ? "" : supplied.trim();
        if (name.length() < 3 || name.length() > 100 || name.chars().anyMatch(Character::isISOControl))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a name between 3 and 100 characters.");
        User user = users.findById(userId).orElseThrow(HostQuickAuthService::accountConflict);
        if (user.getRole() != UserRole.LANDLORD || user.getHostAuthMode() == null || !HostIdentityPolicy.ready(user))
            throw accountConflict();
        // Name is set once before review, avoiding an account/profile review race.
        var updated = mongo.updateFirst(Query.query(Criteria.where("_id").is(userId)
                .and("role").is(UserRole.LANDLORD).and("hostAuthMode").is(user.getHostAuthMode())
                .and("fullName").in(java.util.Arrays.asList("", null))), new Update().set("fullName", name), User.class);
        if (updated.getMatchedCount() == 0) {
            User actual = users.findById(userId).orElseThrow(HostQuickAuthService::accountConflict);
            if (!name.equals(actual.getFullName())) throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Name is already saved. Contact support to correct it.");
        }
        return Map.of("fullName", name);
    }

    private LoginResponse session(User user) {
        if (!HostIdentityPolicy.ready(user)) throw accountConflict();
        return new LoginResponse("Login successful", jwt.generateToken(user), jwt.getExpirationSeconds(),
                user.getId(), user.getFullName(), UserRole.LANDLORD);
    }
    private static void validatePhone(String phone) {
        if (phone == null || !phone.matches("[0-9]{10}")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a 10-digit mobile number.");
    }
    private static void validateId(String id) {
        if (id == null || !id.matches("[0-9a-f-]{36}")) throw invalidCode();
    }
    private static ResponseStatusException accountConflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "This contact belongs to an existing account. Use its original sign-in method.");
    }
    private static ResponseStatusException invalidCode() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid, expired or already used verification. Request a new code if needed.");
    }
    static final class RateLimit {
        private final int max;
        private long started = System.nanoTime();
        private int count;
        RateLimit(int max) { this.max = max; }
        synchronized void take() {
            long now = System.nanoTime();
            if (now - started >= 60_000_000_000L) { started = now; count = 0; }
            if (count >= max) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many requests. Try again in a minute.");
            count++;
        }
    }
}
