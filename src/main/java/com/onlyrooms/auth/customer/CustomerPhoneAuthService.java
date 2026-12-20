package com.onlyrooms.auth.customer;

import com.mongodb.MongoWriteException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.ReturnDocument;
import com.onlyrooms.auth.dto.LoginResponse;
import com.onlyrooms.auth.service.JwtService;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Date;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;

@Service
public class CustomerPhoneAuthService {
    private static final Logger LOG = LoggerFactory.getLogger(CustomerPhoneAuthService.class);
    static final int TTL = 300, COOLDOWN = 60, WINDOW = 3600, MAX_SENDS = 3, MAX_ATTEMPTS = 5;
    private final CustomerPhoneDemo demo;
    private final MongoTemplate mongo;
    private final UserRepository users;
    private final JwtService jwt;
    private final SecretKey key;
    private final SecureRandom random = new SecureRandom();
    private final Limit issueLimit = new Limit(30), verifyLimit = new Limit(60);
    public CustomerPhoneAuthService(CustomerPhoneDemo demo, MongoTemplate mongo, UserRepository users,
            JwtService jwt, SecretKey jwtSecretKey) {
        this.demo = demo; this.mongo = mongo; this.users = users; this.jwt = jwt; this.key = jwtSecretKey;
    }
    public record Challenge(String challengeId, int expiresIn, int resendAfter, String delivery) {}
    private MongoCollection<Document> challenges() { return mongo.getCollection("customer_login_challenges"); }
    static boolean validPhone(String phone) { return phone != null && phone.matches("[6-9][0-9]{9}"); }
    private static void phone(String phone) {
        if (!validPhone(phone)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a valid 10-digit mobile number.");
    }
    public Challenge request(String phone, String address) {
        demo.requireLocal(address); phone(phone); issueLimit.take();
        Instant now = Instant.now(); Date at = Date.from(now);
        // No account lookup on issuance; every syntactically valid number follows the same flow.
        Document old = challenges().find(eq("_id", phone)).first();
        boolean fresh = old == null || !old.getDate("deleteAt").after(at);
        if (!fresh && (old.getInteger("sendCount") >= MAX_SENDS || old.getInteger("attempts") >= MAX_ATTEMPTS
                || old.getDate("sentAt").after(Date.from(now.minusSeconds(COOLDOWN))))) throw limited();
        String id = UUID.randomUUID().toString();
        String otp = String.format(Locale.ROOT, "%04d", random.nextInt(10000));
        Date windowEnd = fresh ? Date.from(now.plusSeconds(WINDOW)) : old.getDate("deleteAt");
        int expiresIn = (int) Math.min(TTL, Math.max(1L, (windowEnd.getTime() - at.getTime() + 999L) / 1000L));
        Document next = new Document("_id", phone).append("challengeId", id)
                .append("otpHash", digest(phone, id, otp)).append("sentAt", at)
                .append("expiresAt", new Date(Math.min(windowEnd.getTime(), now.plusSeconds(TTL).toEpochMilli()))).append("consumed", false)
                .append("deleteAt", windowEnd)
                .append("sendCount", fresh ? 1 : old.getInteger("sendCount") + 1)
                .append("attempts", fresh ? 0 : old.getInteger("attempts"));
        try {
            if (old == null) challenges().insertOne(next);
            else if (challenges().replaceOne(and(eq("_id", phone), eq("challengeId", old.getString("challengeId")),
                    eq("attempts", old.getInteger("attempts")), eq("consumed", old.getBoolean("consumed"))), next)
                    .getModifiedCount() != 1) throw limited();
        } catch (MongoWriteException e) {
            if (e.getError().getCode() != 11000) throw e;
            throw limited();
        }
        LOG.warn("DEMO CUSTOMER OTP | Request: {} | Mobile ending: {} | OTP: {}", id.substring(0, 8), phone.substring(6), otp);
        return new Challenge(id, expiresIn, COOLDOWN, "CONSOLE");
    }
    public LoginResponse verify(String phone, String id, String otp, boolean whatsappOptIn, String address) {
        demo.requireLocal(address); phone(phone); verifyLimit.take();
        if (id == null || !id.matches("[0-9a-f-]{36}") || otp == null || !otp.matches("[0-9]{4}")) throw invalid();
        var live = and(eq("_id", phone), eq("challengeId", id), eq("consumed", false), gt("expiresAt", new Date()));
        Document record = challenges().findOneAndUpdate(and(live, lt("attempts", MAX_ATTEMPTS)), inc("attempts", 1),
                new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER));
        if (record == null) throw invalid();
        String hash = record.getString("otpHash");
        if (hash == null || !MessageDigest.isEqual(hash.getBytes(StandardCharsets.US_ASCII), digest(phone, id, otp).getBytes(StandardCharsets.US_ASCII))) {
            if (record.getInteger("attempts") >= MAX_ATTEMPTS)
                challenges().updateOne(and(eq("_id", phone), eq("challengeId", id), eq("consumed", false),
                        gte("attempts", MAX_ATTEMPTS)), combine(set("consumed", true), unset("otpHash")));
            throw invalid();
        }
        if (challenges().updateOne(and(live, gt("expiresAt", new Date()), lte("attempts", MAX_ATTEMPTS)),
                combine(set("consumed", true), unset("otpHash"))).getModifiedCount() != 1) throw invalid();
        // Only tenant identities are read; global uniqueness prevents creation over another role.
        User user = users.findByPhoneAndRole(phone, UserRole.TENANT).orElse(null);
        if (user == null) {
            User candidate = new User("Customer", null, phone, null, UserRole.TENANT);
            candidate.setCustomerDemoPhone(true);
            try { user = users.insert(candidate); }
            catch (DuplicateKeyException conflict) { user = users.findByPhoneAndRole(phone, UserRole.TENANT).orElseThrow(CustomerPhoneAuthService::invalid); }
        }
        // Existing unverified registrations cannot be claimed by this demo flow.
        if (user.getRole() != UserRole.TENANT || !phone.equals(user.getPhone()) || user.getHostAuthMode() != null
                || !(user.isPhoneVerified() || user.isCustomerDemoPhone())) throw invalid();
        if (!user.isCustomerDemoPhone()) {
            var changed = mongo.updateFirst(Query.query(Criteria.where("_id").is(user.getId()).and("role").is(UserRole.TENANT)
                    .and("phone").is(phone).and("phoneVerified").is(true)), new Update().set("customerDemoPhone", true), User.class);
            if (changed.getMatchedCount() != 1) throw invalid();
        }
        if (whatsappOptIn) mongo.updateFirst(Query.query(Criteria.where("_id").is(user.getId())
                .and("role").is(UserRole.TENANT).and("phone").is(phone)), new Update().set("customerWhatsAppOptIn", true), User.class);
        String session = demo.open(user.getId(), jwt.getExpirationSeconds());
        return new LoginResponse("Login successful", jwt.generateCustomerDemoToken(user, session), jwt.getExpirationSeconds(),
                user.getId(), user.getFullName(), UserRole.TENANT);
    }
    private String digest(String phone, String id, String otp) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256"); mac.init(key);
            byte[] subkey = mac.doFinal("onlyrooms/customer-demo-otp/key/v1".getBytes(StandardCharsets.UTF_8));
            mac.init(new javax.crypto.spec.SecretKeySpec(subkey, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(("onlyrooms/customer-demo-otp/v1:" + phone + ":" + id + ":" + otp).getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException e) { throw new IllegalStateException("OTP verifier unavailable", e); }
    }
    private static ResponseStatusException invalid() { return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid or expired code. Request a new code if needed."); }
    private static ResponseStatusException limited() { return new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many attempts. Wait before requesting another code."); }
    static final class Limit {
        private final int max; private long start = System.nanoTime(); private int count;
        Limit(int max) { this.max = max; }
        synchronized void take() {
            long now = System.nanoTime();
            if (now - start >= 60_000_000_000L) { start = now; count = 0; }
            if (count >= max) throw limited(); count++;
        }
    }
}
