package com.onlyrooms.property.service;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.onlyrooms.config.PropertySessionConfiguration;
import com.onlyrooms.landlord.repository.LandlordProfileRepository;
import com.onlyrooms.property.dto.NearbyPropertyResponse;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertySessionEvent;
import com.onlyrooms.property.repository.PropertyRepository;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.beans.Introspector;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.mongodb.client.model.Filters.eq;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Explicit integration gate: mvn -Dtest=PropertyReadOptimizationIT test
 * Uses only localhost and an independently generated database. Missing MongoDB
 * fails the selected gate; it never silently skips or reads application settings.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PropertyReadOptimizationIT {

    private static final String DATABASE_PREFIX = "onlyrooms_read_optimization_test_";
    private static final String TEST_DATABASE = DATABASE_PREFIX
            + UUID.randomUUID().toString().replace("-", "").substring(0, 24);
    private static final String OWNER = "read-optimization-owner";
    private static final double LATITUDE = 22.5726;
    private static final double LONGITUDE = 88.3639;
    private static final String HISTORY_INDEX = "idx_session_property_revision_id";

    private MongoClient client;
    private MongoTemplate mongo;
    private MongoCollection<Document> properties;
    private PropertyRepository propertyRepository;
    private PropertyService service;
    private boolean connected;

    @BeforeAll
    void connectToIsolatedDatabase() {
        assertTrue(TEST_DATABASE.startsWith(DATABASE_PREFIX));
        assertTrue(TEST_DATABASE.length() < 64);
        client = MongoClients.create("mongodb://localhost:27017/"
                + "?serverSelectionTimeoutMS=2000&connectTimeoutMS=2000&socketTimeoutMS=5000");
        try {
            // A ping is a bounded connection check, not an application context load.
            client.getDatabase(TEST_DATABASE).runCommand(new Document("ping", 1));
            connected = true;
            mongo = new MongoTemplate(client, TEST_DATABASE);
            assertEquals(TEST_DATABASE, mongo.getDb().getName());
            properties = mongo.getCollection("properties");
            properties.createIndex(new Document("location", "2dsphere"));
            propertyRepository = new MongoRepositoryFactory(mongo)
                    .getRepository(PropertyRepository.class);
            service = new PropertyService(propertyRepository,
                    mock(LandlordProfileRepository.class), mock(UserRepository.class), mongo);
        } catch (RuntimeException | Error failure) {
            try {
                if (connected) client.getDatabase(TEST_DATABASE).drop();
            } catch (RuntimeException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            } finally {
                client.close();
                client = null;
            }
            throw failure;
        }
    }

    @BeforeEach
    void clearOnlyThisTestDatabaseFixtures() {
        assertEquals(TEST_DATABASE, mongo.getDb().getName());
        properties.deleteMany(new Document());
        mongo.getCollection("property_session_activity_logs").deleteMany(new Document());
    }

    @AfterAll
    void dropOnlyTheDatabaseGeneratedForThisClass() {
        if (client == null) return;
        try {
            if (connected) {
                assertTrue(TEST_DATABASE.startsWith(DATABASE_PREFIX));
                var database = client.getDatabase(TEST_DATABASE);
                assertEquals(TEST_DATABASE, database.getName());
                database.drop();
            }
        } finally {
            client.close();
        }
    }

    @Test
    void projectedNearbyReadPreservesEveryPublicDtoFieldWithoutChangingTheDocument()
            throws Exception {
        Document fixture = property("Projection hotel", LATITUDE, LONGITUDE)
                .append("nightlyPrice", new Decimal128(new BigDecimal("1800.50")))
                .append("hourlyStayAvailable", true)
                .append("roomPhotos", List.of("https://example.test/room-a.jpg",
                        "https://example.test/room-b.jpg"))
                .append("amenities", List.of("Wi-Fi", "Parking"))
                .append("adminSuspensionReason", "Private moderation metadata")
                .append("privateExtension", new Document("notes", "internal-".repeat(512)));
        properties.insertOne(fixture);
        String id = fixture.getObjectId("_id").toHexString();
        Document before = properties.find(eq("_id", fixture.getObjectId("_id"))).first();
        Property fullProperty = mongo.findById(id, Property.class);
        assertNotNull(fullProperty);
        NearbyPropertyResponse expected = new NearbyPropertyResponse(fullProperty);

        List<NearbyPropertyResponse> nearby = service.findNearbyProperties(
                LATITUDE, LONGITUDE, 5, false, false);

        assertEquals(1, nearby.size());
        // Compare all bean properties, including future DTO getters, not only ids.
        assertEquals(dtoValues(expected), dtoValues(nearby.getFirst()));
        assertEquals(dtoValues(expected), dtoValues(service.getPublicPropertyById(id)));
        assertEquals(new BigDecimal("1800.50"), nearby.getFirst().getNightlyPrice());
        assertEquals(before, properties.find(eq("_id", fixture.getObjectId("_id"))).first());
    }

    @Test
    void existingRadiusCategoryStayAndNearestFirstRulesStillApply() {
        Document daily = property("Daily hotel", LATITUDE, LONGITUDE + 0.001);
        Document hourly = property("Hourly hotel", LATITUDE, LONGITUDE + 0.002)
                .append("dailyStayAvailable", false).append("hourlyStayAvailable", true);
        Document apartment = property("Apartment", LATITUDE, LONGITUDE + 0.003)
                .append("propertyType", "APARTMENT");
        Document farther = property("Farther hotel", LATITUDE, LONGITUDE + 0.08);
        Document legacyDaily = property("Legacy daily hotel", LATITUDE, LONGITUDE + 0.004);
        legacyDaily.remove("dailyStayAvailable");
        properties.insertMany(List.of(daily, hourly, apartment, farther, legacyDaily));
        List<Document> before = propertySnapshot();

        assertEquals(List.of("Daily hotel", "Legacy daily hotel"), names(5, false, false));
        assertEquals(List.of("Daily hotel", "Legacy daily hotel", "Farther hotel"),
                names(15, false, false));
        assertEquals(List.of("Hourly hotel"), names(5, true, false));
        assertEquals(List.of("Apartment"), names(5, false, true));
        assertTrue(names(5, true, true).isEmpty());
        assertTrue(service.findNearbyProperties(LATITUDE, LONGITUDE, 5, false, false)
                .stream().filter(item -> item.getPropertyName().equals("Legacy daily hotel"))
                .findFirst().orElseThrow().isDailyStayAvailable());
        assertEquals(before, propertySnapshot());
    }

    @Test
    void visibilityRestrictionsAndLegacySessionDefaultsRemainUnchanged() {
        Document missingSession = property("Legacy missing session", LATITUDE, LONGITUDE + 0.001);
        missingSession.remove("liveSession");
        Document nullSession = property("Legacy null session", LATITUDE, LONGITUDE + 0.002)
                .append("liveSession", null);
        Document offline = property("Offline", LATITUDE, LONGITUDE).append("liveSession", false);
        List<Document> excluded = List.of(
                offline,
                property("Archived", LATITUDE, LONGITUDE).append("archived", true),
                property("Suspended", LATITUDE, LONGITUDE).append("adminSuspended", true),
                property("Pending", LATITUDE, LONGITUDE).append("verificationStatus", "PENDING"),
                property("Inactive", LATITUDE, LONGITUDE).append("status", "INACTIVE"),
                property("Occupied", LATITUDE, LONGITUDE).append("availabilityStatus", "OCCUPIED"),
                property("Reserved location", LATITUDE, LONGITUDE)
                        .append("pendingLocationReservation", new Document("status", "PENDING")),
                property("Pending decision", LATITUDE, LONGITUDE)
                        .append("pendingLocationDecision", new Document("requestId", "pending-review"))
        );
        properties.insertMany(excluded);
        properties.insertMany(List.of(missingSession, nullSession));
        List<Document> before = propertySnapshot();

        assertEquals(List.of("Legacy missing session", "Legacy null session"), names(5, false, false));
        for (Document hidden : excluded) {
            ResponseStatusException failure = assertThrows(ResponseStatusException.class,
                    () -> service.getPublicPropertyById(hidden.getObjectId("_id").toHexString()));
            assertEquals(HttpStatus.NOT_FOUND, failure.getStatusCode());
        }
        assertNotNull(service.getPublicPropertyById(missingSession.getObjectId("_id").toHexString()));
        assertNotNull(service.getPublicPropertyById(nullSession.getObjectId("_id").toHexString()));
        assertEquals(before, propertySnapshot());
    }

    @Test
    void additiveHistoryIndexPreservesRevisionAndIdTieBreakAcrossPages() throws Exception {
        Document fixture = property("History hotel", LATITUDE, LONGITUDE);
        properties.insertOne(fixture);
        String propertyId = fixture.getObjectId("_id").toHexString();
        Instant time = Instant.parse("2026-01-01T12:00:00Z");
        mongo.insert(List.of(
                event("event-old-a", propertyId, 1, time.plusSeconds(40)),
                event("event-tie-a", propertyId, 7, time.plusSeconds(20)),
                event("event-tie-b", propertyId, 7, time.plusSeconds(10)),
                event("event-new", propertyId, 8, time),
                event("unrelated-event", "another-property", 99, time)
        ), PropertySessionEvent.class);

        User owner = new User();
        owner.setRole(UserRole.LANDLORD);
        UserRepository users = mock(UserRepository.class);
        when(users.findById(OWNER)).thenReturn(Optional.of(owner));
        PropertySessionHistoryService history =
                new PropertySessionHistoryService(propertyRepository, users, mongo);
        var firstBefore = history.getOwnerHistory(OWNER, propertyId, 0, 2);
        var secondBefore = history.getOwnerHistory(OWNER, propertyId, 1, 2);
        assertEquals(List.of("event-new", "event-tie-b"),
                firstBefore.items().stream().map(PropertySessionEvent::operationId).toList());
        assertEquals(List.of("event-tie-a", "event-old-a"),
                secondBefore.items().stream().map(PropertySessionEvent::operationId).toList());
        assertEquals(4L, firstBefore.totalItems());
        assertEquals(2L, firstBefore.totalPages());
        MongoCollection<Document> activity = mongo.getCollection("property_session_activity_logs");
        List<Document> recordsBefore = activity.find().sort(new Document("_id", 1))
                .into(new ArrayList<>());

        var runner = new PropertySessionConfiguration().propertySessionActivityIndexes(mongo);
        runner.run(new DefaultApplicationArguments(new String[0]));
        runner.run(new DefaultApplicationArguments(new String[0]));

        Document index = activity.listIndexes().into(new ArrayList<>()).stream()
                .filter(item -> HISTORY_INDEX.equals(item.getString("name")))
                .findFirst().orElseThrow();
        assertEquals(new Document("propertyId", 1).append("transitionRevision", -1).append("_id", -1),
                index.get("key", Document.class));
        assertEquals(firstBefore, history.getOwnerHistory(OWNER, propertyId, 0, 2));
        assertEquals(secondBefore, history.getOwnerHistory(OWNER, propertyId, 1, 2));
        assertEquals(List.of("event-new", "event-tie-b", "event-tie-a", "event-old-a"),
                activity.find(eq("propertyId", propertyId)).hintString(HISTORY_INDEX)
                        .sort(new Document("transitionRevision", -1).append("_id", -1))
                        .map(item -> item.getString("_id")).into(new ArrayList<>()));
        assertEquals(recordsBefore, activity.find().sort(new Document("_id", 1))
                .into(new ArrayList<>()));
    }

    private static Document property(String name, double latitude, double longitude) {
        return new Document("_id", new ObjectId())
                .append("landlordId", OWNER).append("propertyName", name)
                .append("propertyType", "HOTEL").append("description", "A quiet city stay.")
                .append("address", "123 Park Street").append("city", "Kolkata")
                .append("state", "West Bengal").append("postalCode", "700012")
                .append("latitude", latitude).append("longitude", longitude)
                .append("location", new Document("type", "Point")
                        .append("coordinates", List.of(longitude, latitude)))
                .append("verificationStatus", "VERIFIED").append("status", "ACTIVE")
                .append("availabilityStatus", "AVAILABLE").append("archived", false)
                .append("adminSuspended", false).append("liveSession", true)
                .append("locationVerified", true).append("locationLocked", true)
                .append("hourlyStayAvailable", false).append("dailyStayAvailable", true)
                .append("roomDescription", "Double room with an attached bathroom.")
                .append("reviewedBy", "reviewer-only").append("writeRevision", 41L)
                .append("createdAt", Date.from(Instant.parse("2026-01-01T00:00:00Z")));
    }

    private List<String> names(double radius, boolean hourly, boolean apartments) {
        return service.findNearbyProperties(LATITUDE, LONGITUDE, radius, hourly, apartments)
                .stream().map(NearbyPropertyResponse::getPropertyName).toList();
    }

    private List<Document> propertySnapshot() {
        return properties.find().sort(new Document("_id", 1)).into(new ArrayList<>());
    }

    private static Map<String, Object> dtoValues(NearbyPropertyResponse response) throws Exception {
        Map<String, Object> values = new LinkedHashMap<>();
        for (var descriptor : Introspector.getBeanInfo(NearbyPropertyResponse.class, Object.class)
                .getPropertyDescriptors()) {
            if (descriptor.getReadMethod() != null) {
                values.put(descriptor.getName(), descriptor.getReadMethod().invoke(response));
            }
        }
        return values;
    }

    private static PropertySessionEvent event(String id, String propertyId, long revision, Instant time) {
        return new PropertySessionEvent(id, propertyId, OWNER, "session-" + id,
                false, true, time, revision);
    }
}
