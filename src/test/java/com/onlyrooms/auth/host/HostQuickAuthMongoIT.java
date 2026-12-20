package com.onlyrooms.auth.host;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.model.IndexOptions;
import com.onlyrooms.auth.service.JwtService;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.bson.Document;
import org.junit.jupiter.api.*;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;

/** Isolated MongoDB, never uses georent. Google signature networking is mocked. */
class HostQuickAuthMongoIT {
    private static MongoClient client;
    private MongoTemplate mongo;
    private UserRepository users;
    private HostQuickAuthService service;
    private GoogleHostTokenVerifier google;
    private AtomicReference<String> lastCode;
    private String database;
    @BeforeAll static void connect() { client = MongoClients.create("mongodb://localhost:27017/?serverSelectionTimeoutMS=3000"); }
    @AfterAll static void disconnect() { if (client != null) client.close(); }
    @BeforeEach void setup() throws Exception {
        database = "onlyrooms_host_auth_test_" + UUID.randomUUID().toString().replace("-", "");
        mongo = new MongoTemplate(client, database);
        mongo.getDb().runCommand(new Document("ping", 1));
        for (String[] index : new String[][]{{"email", "uq_users_email_present"}, {"phone", "uq_users_phone_present"}, {"googleSubject", "uq_users_google_subject_present"}}) {
            mongo.getCollection("users").createIndex(new Document(index[0], 1),
                    new IndexOptions().name(index[1]).unique(true).partialFilterExpression(new Document(index[0], new Document("$type", "string"))));
        }
        users = new MongoRepositoryFactory(mongo).getRepository(UserRepository.class);
        HostAuthFeature feature = new HostAuthFeature(new MockEnvironment(), true, "onlyrooms-client.apps.googleusercontent.com");
        new HostAuthIndexConfiguration().hostAuthIndexes(mongo, feature).run(null);
        lastCode = new AtomicReference<>();
        BCryptPasswordEncoder real = new BCryptPasswordEncoder(4);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        when(encoder.encode(any())).thenAnswer(invocation -> { String code = invocation.getArgument(0).toString(); lastCode.set(code); return real.encode(code); });
        when(encoder.matches(any(), any())).thenAnswer(invocation -> real.matches(invocation.getArgument(0), invocation.getArgument(1)));
        JwtService jwt = mock(JwtService.class);
        when(jwt.generateToken(any(User.class))).thenReturn("test-session-token"); when(jwt.getExpirationSeconds()).thenReturn(3600L);
        google = mock(GoogleHostTokenVerifier.class);
        service = new HostQuickAuthService(feature, users, mongo, encoder, jwt, google);
    }
    @AfterEach void cleanup() { if (mongo != null && database != null && database.startsWith("onlyrooms_host_auth_test_")) mongo.getDb().drop(); }
    @Test void mobileOtpCreatesOnePasswordlessLandlordWithoutFakingVerifiedContacts() {
        String phone = "9999999991";
        var request = service.requestPhone(phone); String code = lastCode.get();
        assertTrue(users.findByPhone(phone).isEmpty());
        var login = service.verifyPhone(phone, request.challengeId(), code);
        User user = users.findById(login.getUserId()).orElseThrow();
        assertEquals(UserRole.LANDLORD, user.getRole()); assertEquals(HostAuthMode.DEMO_PHONE, user.getHostAuthMode());
        assertNull(user.getEmail()); assertNull(user.getPassword()); assertFalse(user.isPhoneVerified()); assertFalse(user.isEmailVerified());
        assertThrows(ResponseStatusException.class, () -> service.verifyPhone(phone, request.challengeId(), code));
        assertEquals(1, users.count());
        var second = service.requestPhone("9999999992"); service.verifyPhone("9999999992", second.challengeId(), lastCode.get());
        assertEquals(2, users.count());
        service.completeName(user.getId(), "Demo Landlord");
        assertEquals("Demo Landlord", users.findById(user.getId()).orElseThrow().getFullName());
    }
    @Test void existingTenantOrLegacyOwnerCannotBeTakenOverWithConsoleOtp() {
        for (UserRole role : new UserRole[]{UserRole.TENANT, UserRole.LANDLORD, UserRole.ADMIN}) {
            String phone = "999999999" + role.ordinal();
            User user = users.insert(new User("Existing", role.name()+"@example.test", phone, "hash", role));
            var request = service.requestPhone(phone);
            assertEquals(409, assertThrows(ResponseStatusException.class,
                    () -> service.verifyPhone(phone, request.challengeId(), lastCode.get())).getStatusCode().value());
            assertEquals(role, users.findById(user.getId()).orElseThrow().getRole());
        }
    }
    @Test void otpAttemptsCooldownAndExpiryAreEnforced() {
        String phone = "9999999993"; var request = service.requestPhone(phone); String code = lastCode.get();
        assertEquals(429, assertThrows(ResponseStatusException.class, () -> service.requestPhone(phone)).getStatusCode().value());
        String wrong = "000000".equals(code) ? "111111" : "000000";
        for (int i=0; i<5; i++) assertThrows(ResponseStatusException.class, () -> service.verifyPhone(phone, request.challengeId(), wrong));
        assertThrows(ResponseStatusException.class, () -> service.verifyPhone(phone, request.challengeId(), code));
        assertTrue(users.findByPhone(phone).isEmpty());
    }
    @Test void googleUsesSubjectAndRejectsReplaysOrExistingEmailLinking() {
        var challenge = service.startGoogle();
        when(google.verify("signed", challenge.nonce())).thenReturn(new GoogleHostTokenVerifier.Identity("stable-sub", "newhost@gmail.com", challenge.nonce()));
        var first = service.verifyGoogle("signed", challenge.nonce());
        assertEquals(HostAuthMode.GOOGLE, users.findById(first.getUserId()).orElseThrow().getHostAuthMode());
        assertThrows(ResponseStatusException.class, () -> service.verifyGoogle("signed", challenge.nonce()));
        var again = service.startGoogle();
        when(google.verify("signed2", again.nonce())).thenReturn(new GoogleHostTokenVerifier.Identity("stable-sub", "newhost@gmail.com", again.nonce()));
        assertEquals(first.getUserId(), service.verifyGoogle("signed2", again.nonce()).getUserId());
        var conflict = service.startGoogle();
        when(google.verify("other", conflict.nonce())).thenReturn(new GoogleHostTokenVerifier.Identity("other-sub", "newhost@gmail.com", conflict.nonce()));
        assertEquals(409, assertThrows(ResponseStatusException.class, () -> service.verifyGoogle("other", conflict.nonce())).getStatusCode().value());
        assertEquals(1, users.count());
    }
}
