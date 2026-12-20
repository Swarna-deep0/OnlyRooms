package com.onlyrooms.auth.service;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.onlyrooms.auth.delivery.OtpDeliveryService;
import com.onlyrooms.auth.dto.LoginRequest;
import com.onlyrooms.auth.entity.OtpPurpose;
import com.onlyrooms.auth.repository.OtpRepository;
import com.onlyrooms.landlord.repository.LandlordProfileRepository;
import com.onlyrooms.tenant.repository.TenantProfileRepository;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import org.junit.jupiter.api.*;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real repository query behavior in an isolated local database (name < 63 bytes). */
class CustomerAuthMongoIT {
    private static final String PREFIX = "or_cust_auth_it_";
    private static MongoClient client;
    private MongoTemplate mongo;
    private String database;
    private UserRepository users;
    private OtpRepository challenges;
    private BCryptPasswordEncoder encoder;
    private JwtService jwt;
    private AuthService auth;
    private OtpService otp;
    private OtpDeliveryService delivery;
    private AtomicReference<String> lastCode;
    private static final String PASSWORD = "Password123";

    @BeforeAll static void connect() {
        client = MongoClients.create("mongodb://localhost:27017/?serverSelectionTimeoutMS=3000");
    }
    @AfterAll static void close() { if (client != null) client.close(); }
    @BeforeEach void setup() {
        database = PREFIX + UUID.randomUUID().toString().replace("-", "");
        mongo = new MongoTemplate(client, database);
        MongoRepositoryFactory factory = new MongoRepositoryFactory(mongo);
        users = factory.getRepository(UserRepository.class);
        challenges = factory.getRepository(OtpRepository.class);
        encoder = new BCryptPasswordEncoder();
        jwt = mock(JwtService.class);
        when(jwt.generateToken(any(User.class))).thenReturn("test-token");
        when(jwt.getExpirationSeconds()).thenReturn(3600L);
        auth = new AuthService(users, encoder, jwt);
        lastCode = new AtomicReference<>();
        delivery = mock(OtpDeliveryService.class);
        doAnswer(invocation -> { lastCode.set(invocation.getArgument(1)); return null; })
                .when(delivery).sendOtp(anyString(), anyString(), any(OtpPurpose.class));
        otp = new OtpService(challenges, users, encoder, delivery,
                mock(TenantProfileRepository.class), mock(LandlordProfileRepository.class));
    }
    @AfterEach void cleanup() {
        if (mongo != null && database != null && database.matches(PREFIX + "[a-f0-9]{32}")) mongo.getDb().drop();
    }

    private User user(UserRole role, boolean verified) {
        User user = new User("Demo " + role, role.name().toLowerCase(java.util.Locale.ROOT) + "@example.test",
                "987654321" + role.ordinal(), encoder.encode(PASSWORD), role);
        user.setEmailVerified(verified);
        user.setPhoneVerified(verified);
        return users.insert(user);
    }
    private LoginRequest login(String email, String password) {
        LoginRequest request = new LoginRequest();
        request.setEmail(email);
        request.setPassword(password);
        return request;
    }
    private void assertLoginRejected(String email, String password) {
        var error = assertThrows(ResponseStatusException.class, () -> auth.loginCustomer(login(email, password)));
        assertEquals(401, error.getStatusCode().value());
        assertEquals(AuthService.CUSTOMER_LOGIN_ERROR, error.getReason());
    }

    @Test void correctHostAndAdminPasswordsUnknownEmailAndWrongCustomerPasswordAreIndistinguishable() {
        User host = user(UserRole.LANDLORD, true);
        User admin = user(UserRole.ADMIN, true);
        User tenant = user(UserRole.TENANT, true);
        assertTrue(users.findByEmailAndRole(host.getEmail(), UserRole.TENANT).isEmpty());
        assertTrue(users.findByPhoneAndRole(host.getPhone(), UserRole.TENANT).isEmpty());
        assertLoginRejected(host.getEmail(), PASSWORD);
        assertLoginRejected(admin.getEmail(), PASSWORD);
        assertLoginRejected("unknown@example.test", PASSWORD);
        assertLoginRejected(tenant.getEmail(), "wrong-password");
        verify(jwt, never()).generateToken(any(User.class));
        assertEquals(3, users.count());
        assertEquals(0, challenges.count());
        var result = auth.loginCustomer(login(tenant.getEmail().toUpperCase(java.util.Locale.ROOT), PASSWORD));
        assertEquals(UserRole.TENANT, result.getRole());
        assertEquals(tenant.getId(), result.getUserId());
        // The explicitly retained legacy host/admin contract still works.
        assertEquals(UserRole.LANDLORD, auth.login(login(host.getEmail(), PASSWORD)).getRole());
        assertEquals(UserRole.ADMIN, auth.login(login(admin.getEmail(), PASSWORD)).getRole());
    }

    @Test void customerVerificationRemainsMandatoryAndBothOtpFlowsStillWork() {
        User tenant = user(UserRole.TENANT, false);
        assertLoginRejected(tenant.getEmail(), "incorrect");
        var error = assertThrows(ResponseStatusException.class, () -> auth.loginCustomer(login(tenant.getEmail(), PASSWORD)));
        assertEquals(403, error.getStatusCode().value());
        assertEquals(AuthService.CUSTOMER_VERIFY_CONTACTS, error.getReason());
        verify(jwt, never()).generateToken(any(User.class));
        otp.requestCustomerOtp(tenant.getEmail(), OtpPurpose.EMAIL_VERIFICATION);
        otp.verifyCustomerOtp(tenant.getEmail(), lastCode.get(), OtpPurpose.EMAIL_VERIFICATION);
        otp.requestCustomerOtp(tenant.getPhone(), OtpPurpose.PHONE_VERIFICATION);
        otp.verifyCustomerOtp(tenant.getPhone(), lastCode.get(), OtpPurpose.PHONE_VERIFICATION);
        assertTrue(users.findById(tenant.getId()).orElseThrow().isPhoneVerified());
        assertEquals(UserRole.TENANT, auth.loginCustomer(login(tenant.getEmail(), PASSWORD)).getRole());
    }

    @Test void customerOtpAndRecoveryNeverCreateChallengesOrChangeNonCustomerAccounts() {
        User host = user(UserRole.LANDLORD, false);
        User admin = user(UserRole.ADMIN, true);
        String missing = otp.requestCustomerOtp("unknown@example.test", OtpPurpose.EMAIL_VERIFICATION);
        for (User other : new User[]{host, admin}) {
            assertEquals(missing, otp.requestCustomerOtp(other.getEmail(), OtpPurpose.EMAIL_VERIFICATION));
            assertEquals(missing, otp.requestCustomerOtp(other.getPhone(), OtpPurpose.PHONE_VERIFICATION));
            assertEquals(400, assertThrows(ResponseStatusException.class, () -> otp.verifyCustomerOtp(
                    other.getEmail(), "123456", OtpPurpose.EMAIL_VERIFICATION)).getStatusCode().value());
            assertEquals(otp.requestCustomerPasswordResetOtp("unknown@example.test"), otp.requestCustomerPasswordResetOtp(other.getEmail()));
            assertEquals(400, assertThrows(ResponseStatusException.class, () -> otp.resetCustomerPassword(
                    other.getEmail(), "123456", "NewPassword123", "NewPassword123")).getStatusCode().value());
            User unchanged = users.findById(other.getId()).orElseThrow();
            assertEquals(other.getPassword(), unchanged.getPassword());
            assertEquals(other.isEmailVerified(), unchanged.isEmailVerified());
        }
        assertEquals(0, challenges.count());
        verifyNoInteractions(delivery);
    }

    @Test void customerRecoveryUsesExistingOtpAndChangesOnlyCustomerPassword() {
        User tenant = user(UserRole.TENANT, true);
        User host = user(UserRole.LANDLORD, true);
        otp.requestCustomerPasswordResetOtp(tenant.getEmail());
        otp.resetCustomerPassword(tenant.getEmail(), lastCode.get(), "NewPassword123", "NewPassword123");
        assertLoginRejected(tenant.getEmail(), PASSWORD);
        assertEquals(UserRole.TENANT, auth.loginCustomer(login(tenant.getEmail(), "NewPassword123")).getRole());
        assertEquals(host.getPassword(), users.findById(host.getId()).orElseThrow().getPassword());
    }
}
