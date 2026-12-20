package com.onlyrooms.landlord.service;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.onlyrooms.customer.config.CustomerRequestIndexConfiguration;
import com.onlyrooms.customer.dto.CustomerRequestDtos.BookingStatus;
import com.onlyrooms.customer.dto.CustomerRequestDtos.StayType;
import com.onlyrooms.customer.entity.CustomerBookingRequest;
import com.onlyrooms.customer.service.CustomerAccessService;
import com.onlyrooms.customer.service.CustomerBookingService;
import com.onlyrooms.landlord.config.LandlordDashboardIndexConfiguration;
import com.onlyrooms.landlord.dto.LandlordDashboardDtos.StatusUpdate;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertyStatus;
import com.onlyrooms.property.entity.PropertyType;
import com.onlyrooms.property.entity.PropertyVerificationStatus;
import com.onlyrooms.property.repository.PropertyRepository;
import com.onlyrooms.property.service.PropertyService;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.geo.GeoJsonPoint;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Explicit local-Mongo gate. Only this randomly named test database is written/dropped. */
class LandlordDashboardMongoIT {
    private static final String DATABASE = "onlyrooms_ld_it_"
            + UUID.randomUUID().toString().replace("-", "");
    private static final Instant NOW = Instant.parse("2030-01-01T10:00:00.123456789Z");
    private static MongoClient client;
    private static MongoTemplate mongo;
    private static boolean initialized;
    private LandlordDashboardService dashboard;
    private CustomerBookingService customerBookings;

    @BeforeAll
    static void connect() throws Exception {
        client = MongoClients.create("mongodb://localhost:27017/?serverSelectionTimeoutMS=3000");
        mongo = new MongoTemplate(client, DATABASE);
        mongo.getDb().runCommand(new Document("ping", 1));
        initialized = true;
        new CustomerRequestIndexConfiguration().customerRequestIndexes(mongo)
                .run(new DefaultApplicationArguments(new String[0]));
        new LandlordDashboardIndexConfiguration().landlordDashboardIndexes(mongo)
                .run(new DefaultApplicationArguments(new String[0]));
    }

    @AfterAll
    static void cleanUp() {
        try {
            if (initialized && mongo != null && DATABASE.matches("onlyrooms_ld_it_[a-f0-9]{32}")) {
                mongo.getDb().drop();
            }
        } finally {
            if (client != null) client.close();
        }
    }

    @BeforeEach
    void services() {
        mongo.remove(new Query(), CustomerBookingRequest.class);
        mongo.remove(new Query(), Property.class);
        UserRepository users = mock(UserRepository.class);
        when(users.findById("owner-1")).thenReturn(Optional.of(user("owner-1", UserRole.LANDLORD)));
        when(users.findById("owner-2")).thenReturn(Optional.of(user("owner-2", UserRole.LANDLORD)));
        when(users.findById("tenant-1")).thenReturn(Optional.of(user("tenant-1", UserRole.TENANT)));
        CustomerAccessService access = new CustomerAccessService(users);
        dashboard = new LandlordDashboardService(mongo, access, Clock.fixed(NOW, ZoneOffset.UTC));
        customerBookings = new CustomerBookingService(mongo, access,
                mock(PropertyService.class), mock(PropertyRepository.class));
    }

    @Test
    void currentOwnershipVerificationAndArchiveStateGateAllRequestReads() {
        Property offline = property("offline", "owner-1");
        offline.setLiveSession(false);
        mongo.insert(offline);
        Property suspended = property("suspended", "owner-1");
        suspended.setAdminSuspended(true);
        mongo.insert(suspended);
        Property pending = property("pending", "owner-1");
        pending.setVerificationStatus(PropertyVerificationStatus.PENDING);
        mongo.insert(pending);
        Property archived = property("archived", "owner-1");
        archived.setArchived(true);
        mongo.insert(archived);
        Property inactive = property("inactive", "owner-1");
        inactive.setStatus(PropertyStatus.INACTIVE);
        mongo.insert(inactive);
        mongo.insert(property("foreign", "owner-2"));
        mongo.insert(property("missing-status", "owner-1"));
        mongo.updateFirst(Query.query(Criteria.where("_id").is("missing-status")),
                new Update().unset("status"), Property.class);
        mongo.insert(property("null-status", "owner-1"));
        mongo.updateFirst(Query.query(Criteria.where("_id").is("null-status")),
                new Update().set("status", null), Property.class);
        mongo.insert(property("missing-verification", "owner-1"));
        mongo.updateFirst(Query.query(Criteria.where("_id").is("missing-verification")),
                new Update().unset("verificationStatus"), Property.class);
        mongo.insert(property("null-verification", "owner-1"));
        mongo.updateFirst(Query.query(Criteria.where("_id").is("null-verification")),
                new Update().set("verificationStatus", null), Property.class);
        insertRequest("offline-requested", "offline", "owner-1", BookingStatus.REQUESTED, 1);
        insertRequest("offline-cancelled", "offline", "owner-1", BookingStatus.CANCELLED, 2);
        insertRequest("suspended-requested", "suspended", "owner-1", BookingStatus.REQUESTED, 3);
        insertRequest("pending-requested", "pending", "owner-1", BookingStatus.REQUESTED, 4);
        insertRequest("archived-requested", "archived", "owner-1", BookingStatus.REQUESTED, 5);
        insertRequest("inactive-requested", "inactive", "owner-1", BookingStatus.REQUESTED, 6);
        insertRequest("foreign-requested", "foreign", "owner-2", BookingStatus.REQUESTED, 7);
        insertRequest("stale-owner", "foreign", "owner-1", BookingStatus.REQUESTED, 8);
        insertRequest("missing-status-requested", "missing-status", "owner-1", BookingStatus.REQUESTED, 9);
        insertRequest("null-status-requested", "null-status", "owner-1", BookingStatus.REQUESTED, 10);

        var page = dashboard.requests("owner-1", 0, 20);
        assertEquals(4, page.totalElements());
        assertEquals(3, page.verifiedRequestCount());
        assertEquals(List.of("missing-status-requested", "suspended-requested", "offline-cancelled", "offline-requested"),
                page.items().stream().map(item -> item.id()).toList());
        assertEquals("offline-requested", dashboard.request("owner-1", "offline-requested").id());
        assertEquals("missing-status-requested", dashboard.request("owner-1", "missing-status-requested").id());
        assertEquals(PropertyStatus.ACTIVE, mongo.findById("missing-status", Property.class).getStatus());
        assertNull(mongo.findById("null-status", Property.class).getStatus());
        assertEquals(PropertyVerificationStatus.PENDING,
                mongo.findById("missing-verification", Property.class).getVerificationStatus());
        assertNull(mongo.findById("null-verification", Property.class).getVerificationStatus());
        for (String unavailable : List.of("pending-requested", "archived-requested", "inactive-requested",
                "foreign-requested", "stale-owner", "null-status-requested")) {
            assertStatus(404, () -> dashboard.request("owner-1", unavailable));
            assertStatus(404, () -> dashboard.updateRequest("owner-1", unavailable, cancel()));
        }
        var summary = dashboard.summary("owner-1");
        assertEquals(3, summary.verifiedProperties());
        assertEquals(9, summary.totalProperties());
        assertEquals(2, summary.pendingReview());
        assertEquals(1, summary.archivedProperties());
        assertEquals(page.verifiedRequestCount(), summary.incomingVerifiedRequests());
        assertEquals(3, dashboard.properties("owner-1", "VERIFIED").size());
        assertEquals(9, dashboard.properties("owner-1", null).size());
    }

    @Test
    void incomingCountIsNotLimitedToCurrentPageAndStableSortSupportsPageTwo() {
        mongo.insert(property("property-1", "owner-1"));
        for (int i = 0; i < 30; i++) {
            insertRequest("booking-" + i, "property-1", "owner-1",
                    i < 25 ? BookingStatus.REQUESTED : BookingStatus.CANCELLED, i);
        }
        var page = dashboard.requests("owner-1", 2, 10);
        assertEquals(30, page.totalElements());
        assertEquals(3, page.totalPages());
        assertEquals(25, page.verifiedRequestCount());
        assertEquals(10, page.items().size());
        assertEquals("booking-9", page.items().getFirst().id());
        assertEquals("booking-0", page.items().getLast().id());
    }

    @Test
    void verificationChangeImmediatelyRemovesRequestWithoutRewritingHistory() {
        mongo.insert(property("property-1", "owner-1"));
        insertRequest("booking-1", "property-1", "owner-1", BookingStatus.REQUESTED, 1);
        assertEquals(1, dashboard.requests("owner-1", 0, 20).verifiedRequestCount());
        mongo.updateFirst(Query.query(Criteria.where("_id").is("property-1")),
                new Update().set("verificationStatus", PropertyVerificationStatus.PENDING), Property.class);
        assertTrue(dashboard.requests("owner-1", 0, 20).items().isEmpty());
        assertEquals(0, dashboard.summary("owner-1").incomingVerifiedRequests());
        assertStatus(404, () -> dashboard.updateRequest("owner-1", "booking-1", cancel()));
        assertEquals(BookingStatus.REQUESTED, mongo.findById("booking-1", CustomerBookingRequest.class).status());
    }

    @Test
    void nativeObjectIdAndStringPropertyIdsResolveWithoutTypeMismatch() {
        String objectId = new ObjectId().toHexString();
        Property nativeId = property(objectId, "owner-1");
        nativeId.setLiveSession(null);
        mongo.insert(nativeId);
        Property stringId = property("string-property", "owner-1");
        stringId.setLiveSession(false);
        mongo.insert(stringId);
        assertNotNull(mongo.getCollection("properties").find(new Document("_id", new ObjectId(objectId))).first());
        insertRequest("object-request", objectId, "owner-1", BookingStatus.REQUESTED, 1);
        insertRequest("string-request", "string-property", "owner-1", BookingStatus.REQUESTED, 2);

        assertEquals(2, dashboard.requests("owner-1", 0, 20).verifiedRequestCount());
        assertEquals(2, dashboard.summary("owner-1").incomingVerifiedRequests());
        assertEquals(objectId, dashboard.request("owner-1", "object-request").propertyId());
        assertEquals("string-property", dashboard.request("owner-1", "string-request").propertyId());
        var properties = dashboard.properties("owner-1", "VERIFIED");
        assertTrue(properties.stream().filter(item -> item.getId().equals(objectId)).findFirst().orElseThrow().isSessionActive());
        assertFalse(properties.stream().filter(item -> item.getId().equals("string-property")).findFirst().orElseThrow().isSessionActive());
    }

    @Test
    void cancellationPersistsAtomicActivityAndNeverChangesPropertyOrLocation() {
        Property property = property("property-1", "owner-1");
        property.setLatitude(22.5535);
        property.setLongitude(88.3536);
        property.setLocation(new GeoJsonPoint(88.3536, 22.5535));
        property.setLocationVerified(true);
        property.setLocationLocked(true);
        property.setLiveSession(false);
        mongo.insert(property);
        Document before = mongo.getCollection("properties").find(new Document("_id", "property-1")).first();
        insertRequest("booking-1", "property-1", "owner-1", BookingStatus.REQUESTED, 1);
        dashboard.updateRequest("owner-1", "booking-1", cancel());
        var repeated = dashboard.updateRequest("owner-1", "booking-1", cancel());
        assertEquals(BookingStatus.CANCELLED, repeated.status());
        assertEquals(1, repeated.revision());
        assertEquals(Instant.parse("2030-01-01T10:00:00.123Z"), repeated.updatedAt());
        CustomerBookingRequest saved = mongo.findById("booking-1", CustomerBookingRequest.class);
        assertNotNull(saved);
        assertEquals(2, saved.activity().size());
        assertEquals("owner-1", saved.activity().getLast().actorId());
        assertEquals(saved.updatedAt(), saved.activity().getLast().occurredAt());
        assertEquals(0, dashboard.requests("owner-1", 0, 20).verifiedRequestCount());
        assertEquals(before, mongo.getCollection("properties").find(new Document("_id", "property-1")).first());
        assertEquals(BookingStatus.CANCELLED, customerBookings.forCustomer("tenant-1", 0, 20).items().getFirst().status());
    }

    @Test
    void concurrentCustomerAndLandlordCancellationAppendExactlyOneEvent() throws Exception {
        mongo.insert(property("property-1", "owner-1"));
        insertRequest("booking-1", "property-1", "owner-1", BookingStatus.REQUESTED, 1);
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Future<BookingStatus>> results = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                boolean landlord = i % 2 == 0;
                results.add(executor.submit(() -> {
                    if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Start timed out");
                    return landlord ? dashboard.updateRequest("owner-1", "booking-1", cancel()).status()
                            : customerBookings.cancel("tenant-1", "booking-1", 0L).status();
                }));
            }
            start.countDown();
            for (Future<BookingStatus> result : results) {
                assertEquals(BookingStatus.CANCELLED, result.get(10, TimeUnit.SECONDS));
            }
        }
        CustomerBookingRequest saved = mongo.findById("booking-1", CustomerBookingRequest.class);
        assertNotNull(saved);
        assertEquals(1, saved.revision());
        assertEquals(2, saved.activity().size());
        assertTrue(List.of("owner-1", "tenant-1").contains(saved.activity().getLast().actorId()));
    }

    @Test
    void newIndexesAreAdditiveAndDoNotReplaceExistingHistoryIndexes() {
        List<String> indexes = mongo.getCollection("customer_booking_requests").listIndexes()
                .map(document -> document.getString("name")).into(new ArrayList<>());
        assertTrue(indexes.contains("idx_booking_landlord_created_id"));
        assertTrue(indexes.contains("uq_booking_customer_request"));
        assertTrue(indexes.contains("idx_landlord_booking_incoming_property"));
        assertNotNull(mongo.getCollection("properties").listIndexes()
                .into(new ArrayList<>()).stream().filter(index ->
                        "idx_landlord_property_verification_created_id".equals(index.getString("name")))
                .findFirst().orElse(null));
    }

    private Property property(String id, String owner) {
        Property property = new Property(owner, "Test Hotel", PropertyType.HOTEL);
        property.setId(id);
        property.setVerificationStatus(PropertyVerificationStatus.VERIFIED);
        return property;
    }

    private void insertRequest(String id, String propertyId, String owner, BookingStatus status, int offset) {
        Instant now = NOW.truncatedTo(java.time.temporal.ChronoUnit.MILLIS)
                .minusSeconds(3600).plusSeconds(offset);
        mongo.insert(new CustomerBookingRequest(id, UUID.randomUUID().toString(), "tenant-1", "Test Customer",
                owner, propertyId, "Test Hotel", StayType.DAILY, now.plusSeconds(172800),
                now.plusSeconds(259200), 2, "Quiet room", status, new BigDecimal("1800.00"),
                "INR", now, now, 0, List.of(new CustomerBookingRequest.Activity("tenant-1", status, now))));
    }

    private User user(String id, UserRole role) {
        User user = new User("Test Account", "test@example.test", "9000000000", "hash", role);
        user.setId(id);
        user.setEmailVerified(true);
        user.setPhoneVerified(true);
        return user;
    }

    private StatusUpdate cancel() { return new StatusUpdate(BookingStatus.CANCELLED, 0L); }

    private void assertStatus(int expected, Runnable operation) {
        assertEquals(expected, assertThrows(ResponseStatusException.class, operation::run)
                .getStatusCode().value());
    }
}
