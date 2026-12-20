package com.onlyrooms.auth.customer;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.model.IndexOptions;
import com.onlyrooms.auth.service.JwtService;
import com.onlyrooms.customer.service.CustomerAccessService;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.bson.Document;
import org.junit.jupiter.api.*;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CustomerPhoneAuthMongoIT {
    private static final String PREFIX = "or_phone_it_";
    private static final String NUMBER = "9876543210", LOCAL = "127.0.0.1", CODE = "0123";
    private static MongoClient client;
    private MongoTemplate mongo;
    private String database;
    private UserRepository users;
    private CustomerPhoneDemo demo;
    private CustomerPhoneAuthService auth;
    private SecretKeySpec key;
    private JwtService jwt;
    @BeforeAll static void connect() { client = MongoClients.create("mongodb://localhost:27017/?serverSelectionTimeoutMS=3000"); }
    @AfterAll static void close() { if (client != null) client.close(); }
    @BeforeEach void setup() throws Exception {
        database = PREFIX + UUID.randomUUID().toString().replace("-", "");
        mongo = new MongoTemplate(client, database);
        for (String field : new String[]{"email", "phone"}) mongo.getCollection("users").createIndex(new Document(field, 1),
                new IndexOptions().unique(true).partialFilterExpression(new Document(field, new Document("$type", "string"))));
        users = new MongoRepositoryFactory(mongo).getRepository(UserRepository.class);
        demo = new CustomerPhoneDemo(mongo, new MockEnvironment().withProperty("server.address", LOCAL), true);
        demo.customerPhoneIndexes().run(null);
        key = new SecretKeySpec(new byte[32], "HmacSHA256");
        jwt = mock(JwtService.class);
        when(jwt.getExpirationSeconds()).thenReturn(3600L);
        when(jwt.generateCustomerDemoToken(any(User.class), anyString())).thenAnswer(inv -> inv.getArgument(1));
        auth = new CustomerPhoneAuthService(demo, mongo, users, jwt, key);
    }
    @AfterEach void cleanup() { if (mongo != null && database != null && database.matches(PREFIX + "[a-f0-9]{32}")) mongo.getDb().drop(); }
    private com.mongodb.client.MongoCollection<Document> challenges() { return mongo.getCollection("customer_login_challenges"); }
    private String issueKnown(String phone) throws Exception {
        var c = auth.request(phone, LOCAL);
        Document stored = challenges().find(eq("_id", phone)).first();
        assertNotNull(stored); assertTrue(stored.getString("otpHash").matches("[0-9a-f]{64}")); assertFalse(stored.containsKey("otp"));
        assertEquals("CONSOLE", c.delivery());
        // Use a deterministic code in the isolated fixture only; production issuance is random.
        Mac mac = Mac.getInstance("HmacSHA256"); mac.init(key);
        byte[] subkey = mac.doFinal("onlyrooms/customer-demo-otp/key/v1".getBytes(StandardCharsets.UTF_8));
        mac.init(new SecretKeySpec(subkey, "HmacSHA256"));
        String h = HexFormat.of().formatHex(mac.doFinal(("onlyrooms/customer-demo-otp/v1:" + phone + ":" + c.challengeId() + ":" + CODE).getBytes(StandardCharsets.UTF_8)));
        challenges().updateOne(eq("_id", phone), set("otpHash", h)); return c.challengeId();
    }
    private void expect(int status, org.junit.jupiter.api.function.Executable call) {
        assertEquals(status, assertThrows(ResponseStatusException.class, call).getStatusCode().value());
    }
    private void cooldownPassed(String phone) { challenges().updateOne(eq("_id", phone), set("sentAt", new Date(System.currentTimeMillis()-61000))); }
    private Jwt session(String id, String userId) { return Jwt.withTokenValue("fixture").header("alg", "HS256").subject(userId)
            .claim("role", "TENANT").claim("customerDemoSession", id).issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(3600)).build(); }
    @Test void newCustomerThenReturnLoginSingleUseAndRevocation() throws Exception {
        String first = issueKnown(NUMBER);
        assertEquals(0, users.count());
        var login = auth.verify(NUMBER, first, CODE, true, LOCAL);
        User user = users.findById(login.getUserId()).orElseThrow();
        assertEquals(UserRole.TENANT, user.getRole()); assertNull(user.getEmail()); assertNull(user.getPassword());
        assertFalse(user.isEmailVerified()); assertFalse(user.isPhoneVerified()); assertTrue(user.isCustomerDemoPhone());
        assertTrue(user.isCustomerWhatsAppOptIn());
        assertFalse(challenges().find(eq("_id", NUMBER)).first().containsKey("otpHash"));
        expect(401, () -> auth.verify(NUMBER, first, CODE, false, LOCAL));
        Jwt token = session(login.getAccessToken(), user.getId()); assertTrue(demo.valid(token));
        CustomerAccessService access = new CustomerAccessService(users);
        ReflectionTestUtils.setField(access, "customerPhoneDemo", demo);
        assertEquals(user.getId(), access.require(user.getId(), UserRole.TENANT, true).getId());
        demo.close(token); assertFalse(demo.valid(token));
        cooldownPassed(NUMBER); String next = issueKnown(NUMBER);
        assertEquals(user.getId(), auth.verify(NUMBER, next, CODE, false, LOCAL).getUserId()); assertEquals(1, users.count());
    }
    @Test void hostAdminAndUnverifiedLegacyTenantCannotBeClaimed() throws Exception {
        int i = 0;
        for (UserRole role : new UserRole[]{UserRole.LANDLORD, UserRole.ADMIN, UserRole.TENANT}) {
            String phone = "987654321" + i++;
            User original = users.insert(new User("Legacy", null, phone, "fixture", role));
            String id = issueKnown(phone);
            expect(401, () -> auth.verify(phone, id, CODE, false, LOCAL));
            User after = users.findById(original.getId()).orElseThrow();
            assertEquals(role, after.getRole()); assertFalse(after.isCustomerDemoPhone());
        }
        verify(jwt, never()).generateCustomerDemoToken(any(), anyString()); assertEquals(3, users.count());
    }
    @Test void resendDoesNotResetAttemptsAndOldCodeCannotBeUsed() throws Exception {
        String first = issueKnown(NUMBER);
        expect(429, () -> auth.request(NUMBER, LOCAL));
        expect(401, () -> auth.verify(NUMBER, first, "9999", false, LOCAL));
        cooldownPassed(NUMBER); String second = issueKnown(NUMBER);
        expect(401, () -> auth.verify(NUMBER, first, CODE, false, LOCAL));
        assertEquals(1, challenges().find(eq("_id", NUMBER)).first().getInteger("attempts"));
        for (int i = 0; i < 4; i++) expect(401, () -> auth.verify(NUMBER, second, "9999", false, LOCAL));
        expect(401, () -> auth.verify(NUMBER, second, CODE, false, LOCAL));
        cooldownPassed(NUMBER); expect(429, () -> auth.request(NUMBER, LOCAL));
        assertFalse(challenges().find(eq("_id", NUMBER)).first().containsKey("otpHash")); assertEquals(0, users.count());
    }
    @Test void expiryAndNonLoopbackFailClosed() throws Exception {
        expect(503, () -> auth.request(NUMBER, "192.0.2.1"));
        expect(400, () -> auth.request("1234567890", LOCAL));
        String id = issueKnown(NUMBER);
        challenges().updateOne(eq("_id", NUMBER), set("expiresAt", new Date(System.currentTimeMillis()-1000)));
        expect(401, () -> auth.verify(NUMBER, id, CODE, false, LOCAL)); assertEquals(0, users.count());
        var disabled = new CustomerPhoneDemo(mongo, new MockEnvironment(), false); assertFalse(disabled.enabled());
        var unsafe = new CustomerPhoneDemo(mongo, new MockEnvironment(), true);
        assertThrows(IllegalStateException.class, () -> unsafe.customerPhoneIndexes().run(null));
    }
    @Test void existingVerifiedTenantRetainsIdAndProfileEmailIsOnlyPreference() throws Exception {
        User legacy = new User("Legacy customer", "legacy@example.test", NUMBER, "fixture", UserRole.TENANT);
        legacy.setEmailVerified(true); legacy.setPhoneVerified(true); legacy = users.insert(legacy);
        String id = issueKnown(NUMBER);
        var login = auth.verify(NUMBER, id, CODE, false, LOCAL); assertEquals(legacy.getId(), login.getUserId());
        var controller = new CustomerProfileController(new CustomerAccessService(users), demo, mongo);
        Jwt token = session(login.getAccessToken(), legacy.getId());
        var updated = controller.update(token, new CustomerProfileController.UpdateProfile("Updated customer", "contact@example.test", true)).getBody();
        assertEquals("contact@example.test", updated.contactEmail());
        User actual = users.findById(legacy.getId()).orElseThrow();
        assertEquals("legacy@example.test", actual.getEmail()); assertTrue(actual.isEmailVerified()); assertEquals("fixture", actual.getPassword());
        assertEquals("Updated customer", actual.getFullName()); assertEquals(1, users.count());
        controller.logout(token); assertFalse(demo.valid(token));
    }
}
