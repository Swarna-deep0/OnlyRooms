package com.onlyrooms.landlord.service;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.onlyrooms.admin.entity.AdminAuditLog;
import com.onlyrooms.config.HostApplicationConfiguration;
import com.onlyrooms.landlord.dto.HostApplicationDecisionRequest;
import com.onlyrooms.landlord.dto.LandlordProfileRequest;
import com.onlyrooms.landlord.entity.HostApplicationStatus;
import com.onlyrooms.landlord.entity.LandlordProfile;
import com.onlyrooms.landlord.entity.LandlordVerificationStatus;
import com.onlyrooms.landlord.repository.LandlordProfileRepository;
import com.onlyrooms.property.dto.PropertyCreateRequest;
import com.onlyrooms.property.dto.PropertyUpdateRequest;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertyType;
import com.onlyrooms.property.entity.PropertyVerificationStatus;
import com.onlyrooms.property.repository.PropertyRepository;
import com.onlyrooms.property.service.PropertyService;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Run explicitly with -Dtest=HostOnboardingMongoIT; never points at the application database. */
class HostOnboardingMongoIT {
    private static final String DATABASE = "onlyrooms_host_atomic_test";
    private static MongoClient client;
    private static MongoTemplate mongo;
    private static LandlordProfileRepository profiles;
    private static UserRepository users;
    private static PropertyRepository properties;
    private static HostApplicationFeature feature;
    private LandlordProfileWriter writer;
    private LandlordService landlordService;
    private HostApplicationAuditExporter exporter;
    private HostApplicationService applications;
    private String ownerId;
    private String adminId;

    @BeforeAll
    static void connectToIsolatedDatabase() throws Exception {
        client = MongoClients.create("mongodb://localhost:27017/?serverSelectionTimeoutMS=3000");
        mongo = new MongoTemplate(client, DATABASE);
        mongo.getDb().runCommand(new Document("ping", 1));
        assertEquals(DATABASE, mongo.getDb().getName());
        MongoRepositoryFactory factory = new MongoRepositoryFactory(mongo);
        profiles = factory.getRepository(LandlordProfileRepository.class);
        users = factory.getRepository(UserRepository.class);
        properties = factory.getRepository(PropertyRepository.class);
        feature = new HostApplicationFeature(new MockEnvironment(), true);
        new HostApplicationConfiguration().hostApplicationIndexes(mongo, feature).run(null);
    }

    @BeforeEach
    void createOwnFixtures() {
        String fixture = "host-it-" + UUID.randomUUID();
        ownerId = fixture + "-owner";
        adminId = fixture + "-admin";
        users.insert(user(ownerId, UserRole.LANDLORD));
        users.insert(user(adminId, UserRole.ADMIN));
        writer = new LandlordProfileWriter(mongo);
        landlordService = new LandlordService(profiles, users, writer);
        exporter = new HostApplicationAuditExporter(mongo, feature);
        applications = new HostApplicationService(profiles, users, mongo, feature, exporter);
    }

    @AfterEach
    void removeOnlyOwnFixtures() {
        if (ownerId == null) return;
        mongo.remove(Query.query(Criteria.where("landlordId").is(ownerId)), AdminAuditLog.class);
        mongo.remove(Query.query(Criteria.where("landlordId").is(ownerId)), Property.class);
        mongo.remove(Query.query(Criteria.where("userId").is(ownerId)), LandlordProfile.class);
        mongo.remove(Query.query(Criteria.where("_id").in(ownerId, adminId)), User.class);
    }

    @AfterAll
    static void closeClient() {
        if (client != null) client.close();
    }

    @Test
    void profileApplicationApprovalAndAuditPersistWithoutPublishingProperties() {
        var profile = landlordService.createProfile(ownerId, profileRequest("12 Original Road"));
        assertEquals(LandlordVerificationStatus.PENDING, profile.getVerificationStatus());
        assertFalse(profile.isProfileLocked());
        PropertyService propertyService = new PropertyService(properties, profiles, users, mongo);
        var createdProperty = propertyService.createProperty(ownerId, propertyRequest());
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> propertyService.updateProperty(ownerId, createdProperty.getId(), new PropertyUpdateRequest()))
                .getStatusCode().value());
        var submitted = applications.submit(ownerId);
        assertEquals(HostApplicationStatus.PENDING, applications.getForLandlord(ownerId).status());
        var reviewed = applications.review(adminId, submitted.id(),
                new HostApplicationDecisionRequest(submitted.revision(), null), true);
        assertEquals(HostApplicationStatus.APPROVED, reviewed.status());
        assertFalse(reviewed.auditPending());
        assertEquals(LandlordVerificationStatus.VERIFIED,
                profiles.findByUserId(ownerId).orElseThrow().getVerificationStatus());
        Property stored = properties.findById(createdProperty.getId()).orElseThrow();
        assertEquals(PropertyVerificationStatus.PENDING, stored.getVerificationStatus());
        assertEquals(Boolean.FALSE, stored.getLiveSession());
        assertEquals(22.57, stored.getLatitude());
        assertEquals(88.36, stored.getLongitude());
        assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> propertyService.getPublicPropertyById(stored.getId())).getStatusCode().value());
        List<AdminAuditLog> audit = auditRecords();
        assertEquals(1, audit.size());
        assertEquals("HOST_APPLICATION_APPROVAL", audit.getFirst().getAction());
        assertEquals(adminId, audit.getFirst().getAdminId());
        assertEquals(submitted.id(), audit.getFirst().getRequestId());
    }

    @Test
    void competingAdminDecisionsHaveOneWinnerAndOneAuditEvent() throws Exception {
        landlordService.createProfile(ownerId, profileRequest("12 Original Road"));
        var application = applications.submit(ownerId);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Integer> approval = executor.submit(() -> {
                start.await();
                return decide(application.id(), application.revision(), true);
            });
            Future<Integer> rejection = executor.submit(() -> {
                start.await();
                return decide(application.id(), application.revision(), false);
            });
            start.countDown();
            List<Integer> outcomes = List.of(approval.get(10, TimeUnit.SECONDS),
                    rejection.get(10, TimeUnit.SECONDS));
            assertEquals(1, outcomes.stream().filter(value -> value == 200).count());
            assertEquals(1, outcomes.stream().filter(value -> value == 409).count());
            LandlordProfile saved = profiles.findByUserId(ownerId).orElseThrow();
            assertEquals(1, saved.getHostApplication().revision());
            assertEquals(saved.getHostApplication().status() == HostApplicationStatus.APPROVED
                            ? LandlordVerificationStatus.VERIFIED : LandlordVerificationStatus.REJECTED,
                    saved.getVerificationStatus());
            assertEquals(1, auditRecords().size());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void anAuditOutageReturnsCommittedDecisionAndReplayExportsExactlyOnce() {
        landlordService.createProfile(ownerId, profileRequest("12 Original Road"));
        var application = applications.submit(ownerId);
        MongoTemplate failingProjection = spy(mongo);
        doThrow(new DataAccessResourceFailureException("simulated audit outage"))
                .when(failingProjection).upsert(any(Query.class), any(Update.class), eq(AdminAuditLog.class));
        HostApplicationService duringOutage = new HostApplicationService(profiles, users, mongo, feature,
                new HostApplicationAuditExporter(failingProjection, feature));
        var confirmed = assertDoesNotThrow(() -> duringOutage.review(adminId, application.id(),
                new HostApplicationDecisionRequest(application.revision(), null), true));
        assertEquals(HostApplicationStatus.APPROVED, confirmed.status());
        assertTrue(confirmed.auditPending());
        LandlordProfile committed = profiles.findByUserId(ownerId).orElseThrow();
        assertEquals(LandlordVerificationStatus.VERIFIED, committed.getVerificationStatus());
        assertTrue(committed.getHostApplication().auditPending());
        assertEquals(0, auditRecords().size());
        assertTrue(exporter.tryExport(committed));
        assertTrue(exporter.tryExport(committed));
        assertFalse(profiles.findByUserId(ownerId).orElseThrow().getHostApplication().auditPending());
        assertEquals(1, auditRecords().size());
    }

    @Test
    void staleProfileAndDocumentWritesCannotErasePendingOrApprovedApplications() {
        landlordService.createProfile(ownerId, profileRequest("12 Original Road"));
        LandlordProfile stale = profiles.findByUserId(ownerId).orElseThrow();
        var application = applications.submit(ownerId);
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> writer.updateDetails(stale, profileRequest("Stale address"))).getStatusCode().value());
        stale.setVerificationStatus(LandlordVerificationStatus.VERIFIED);
        writer.synchronizeDocumentVerification(stale);
        assertEquals(LandlordVerificationStatus.PENDING,
                profiles.findByUserId(ownerId).orElseThrow().getVerificationStatus());
        applications.review(adminId, application.id(),
                new HostApplicationDecisionRequest(application.revision(), null), true);
        LandlordProfile approved = profiles.findByUserId(ownerId).orElseThrow();
        writer.setLocked(approved, true);
        LandlordProfile locked = profiles.findByUserId(ownerId).orElseThrow();
        assertEquals(HostApplicationStatus.APPROVED, locked.getHostApplication().status());
        assertTrue(locked.isProfileLocked());
        writer.setLocked(locked, false);
        landlordService.updateProfile(ownerId, profileRequest("Updated host contact address"));
        LandlordProfile changed = profiles.findByUserId(ownerId).orElseThrow();
        assertEquals(LandlordVerificationStatus.VERIFIED, changed.getVerificationStatus());
        assertEquals(application.id(), changed.getHostApplication().id());
        assertEquals("12 Original Road", changed.getHostApplication().address());
        assertEquals("Updated host contact address", changed.getAddress());
    }

    @Test
    void concurrentProfileCreatesCannotCreateDuplicateOwnerProfiles() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Integer> first = executor.submit(() -> { start.await(); return createProfileAttempt(); });
            Future<Integer> second = executor.submit(() -> { start.await(); return createProfileAttempt(); });
            start.countDown();
            List<Integer> outcomes = List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
            assertEquals(1, outcomes.stream().filter(value -> value == 201).count());
            assertEquals(1, outcomes.stream().filter(value -> value == 409).count());
            assertEquals(1, mongo.count(Query.query(Criteria.where("userId").is(ownerId)), LandlordProfile.class));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void rejectedApplicationCanBeReplacedWithoutLosingItsAuditHistory() {
        landlordService.createProfile(ownerId, profileRequest("12 Original Road"));
        var first = applications.submit(ownerId);
        applications.review(adminId, first.id(), new HostApplicationDecisionRequest(first.revision(),
                "Please clarify the host address"), false);
        landlordService.updateProfile(ownerId, profileRequest("12 Corrected Road"));
        var second = applications.submit(ownerId);
        assertNotEquals(first.id(), second.id());
        assertEquals("12 Corrected Road", second.address());
        assertEquals(HostApplicationStatus.PENDING, second.status());
        assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> applications.review(adminId, first.id(),
                        new HostApplicationDecisionRequest(0L, null), true)).getStatusCode().value());
        assertEquals(1, auditRecords().size());
        assertEquals(first.id(), auditRecords().getFirst().getRequestId());
    }

    @Test
    void aSameMillisecondProfileEditCannotSubmitAStaleApplicationSnapshot() {
        landlordService.createProfile(ownerId, profileRequest("Original contact address"));
        LandlordProfile stale = profiles.findByUserId(ownerId).orElseThrow();
        mongo.updateFirst(Query.query(Criteria.where("userId").is(ownerId)),
                new Update().set("address", "Concurrent new address").set("updatedAt", stale.getUpdatedAt()),
                LandlordProfile.class);
        LandlordProfileRepository staleRead = mock(LandlordProfileRepository.class);
        when(staleRead.findByUserId(ownerId)).thenReturn(Optional.of(stale));
        HostApplicationService racing = new HostApplicationService(staleRead, users, mongo, feature, exporter);
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> racing.submit(ownerId)).getStatusCode().value());
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> writer.updateDetails(stale, profileRequest("Another stale address"))).getStatusCode().value());
        LandlordProfile retained = profiles.findByUserId(ownerId).orElseThrow();
        assertEquals("Concurrent new address", retained.getAddress());
        assertNull(retained.getHostApplication());
    }

    @Test
    void legacyObjectIdProfileWithMissingDefaultsCanEnterDemoReviewWithoutMigration() {
        LandlordProfile legacy = new LandlordProfile(ownerId, "HOTEL_OWNER");
        legacy.setId(new ObjectId().toHexString());
        legacy.setAddress("Legacy host address");
        legacy.setCity("Kolkata");
        legacy.setState("West Bengal");
        legacy.setPostalCode("700001");
        mongo.insert(legacy);
        mongo.updateFirst(Query.query(Criteria.where("userId").is(ownerId)),
                new Update().unset("profileLocked").unset("verificationStatus"), LandlordProfile.class);
        var submitted = applications.submit(ownerId);
        assertEquals(HostApplicationStatus.PENDING, submitted.status());
        applications.review(adminId, submitted.id(),
                new HostApplicationDecisionRequest(submitted.revision(), null), true);
        LandlordProfile saved = profiles.findByUserId(ownerId).orElseThrow();
        assertEquals(legacy.getId(), saved.getId());
        assertEquals(LandlordVerificationStatus.VERIFIED, saved.getVerificationStatus());
        assertEquals(1, auditRecords().size());
    }

    private int createProfileAttempt() {
        try {
            landlordService.createProfile(ownerId, profileRequest("12 Original Road"));
            return 201;
        } catch (ResponseStatusException exception) {
            return exception.getStatusCode().value();
        }
    }

    private int decide(String id, long revision, boolean approve) {
        try {
            applications.review(adminId, id, new HostApplicationDecisionRequest(revision,
                    approve ? null : "Please clarify the host address"), approve);
            return 200;
        } catch (ResponseStatusException exception) {
            return exception.getStatusCode().value();
        }
    }

    private List<AdminAuditLog> auditRecords() {
        return mongo.find(Query.query(Criteria.where("landlordId").is(ownerId)), AdminAuditLog.class);
    }

    private User user(String id, UserRole role) {
        String phone = Long.toString(1000000000L + Math.floorMod(UUID.randomUUID().getMostSignificantBits(), 8999999999L));
        User user = new User("Host integration fixture", id + "@example.invalid", phone, "test-hash", role);
        user.setId(id);
        user.setEmailVerified(true);
        user.setPhoneVerified(true);
        return user;
    }

    private LandlordProfileRequest profileRequest(String address) {
        LandlordProfileRequest request = new LandlordProfileRequest();
        request.setLandlordType("HOTEL_OWNER");
        request.setAddress(address);
        request.setCity("Kolkata");
        request.setState("West Bengal");
        request.setPostalCode("700001");
        return request;
    }

    private PropertyCreateRequest propertyRequest() {
        PropertyCreateRequest request = new PropertyCreateRequest();
        request.setPropertyName("Host onboarding test property");
        request.setPropertyType(PropertyType.HOTEL);
        request.setAddress("12 Test Road");
        request.setCity("Kolkata");
        request.setState("West Bengal");
        request.setPostalCode("700001");
        request.setLatitude(22.57);
        request.setLongitude(88.36);
        request.setNightlyPrice(new BigDecimal("1200.00"));
        return request;
    }
}
