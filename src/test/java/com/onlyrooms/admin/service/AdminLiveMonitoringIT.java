package com.onlyrooms.admin.service;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.onlyrooms.admin.dto.AdminLiveOwnerPage;
import com.onlyrooms.admin.dto.AdminOwnerPropertiesResponse;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** Uses a unique disposable database, never georent or an existing test database. */
class AdminLiveMonitoringIT {
    private MongoClient client;
    private MongoTemplate mongo;
    private AdminLiveMonitoringService service;
    private String database;
    private final Map<String, User> accounts = new HashMap<>();

    @BeforeEach
    void setUp() {
        database = "onlyrooms_monitoring_it_" + UUID.randomUUID().toString().replace("-", "");
        client = MongoClients.create("mongodb://localhost:27017/?serverSelectionTimeoutMS=3000");
        mongo = new MongoTemplate(client, database);
        UserRepository users = mock(UserRepository.class);
        accounts.clear();
        accounts.put("admin", user("admin", UserRole.ADMIN, "Administrator"));
        accounts.put("owner-a", user("owner-a", UserRole.LANDLORD, "Owner A"));
        accounts.put("owner-b", user("owner-b", UserRole.LANDLORD, "Owner B"));
        when(users.findById(anyString())).thenAnswer(invocation ->
                Optional.ofNullable(accounts.get(invocation.getArgument(0, String.class))));
        when(users.findAllById(any())).thenAnswer(invocation -> {
            List<User> result = new ArrayList<>();
            for (Object id : invocation.getArgument(0, Iterable.class)) {
                if (accounts.containsKey(id)) result.add(accounts.get(id));
            }
            return result;
        });
        service = new AdminLiveMonitoringService(mongo, users);
    }

    @AfterEach
    void cleanUp() {
        try {
            if (client != null && database != null && database.startsWith("onlyrooms_monitoring_it_")) {
                client.getDatabase(database).drop();
            }
        } finally {
            if (client != null) client.close();
        }
    }

    @Test
    void ownerPaginationDoesNotSplitOwnersAndExcludesIneligibleProperties() {
        for (int i = 0; i < 5; i++) insert("a-live-" + i, "owner-a", new Document());
        insert("b-live", "owner-b", new Document());
        insert("a-offline", "owner-a", new Document("liveSession", false));
        insert("a-pending", "owner-a", new Document("verificationStatus", "PENDING"));
        insert("a-archived", "owner-a", new Document("archived", true));
        insert("a-suspended", "owner-a", new Document("adminSuspended", true));
        insert("a-inactive", "owner-a", new Document("status", "INACTIVE"));
        insert("a-reserved", "owner-a", new Document("pendingLocationReservation", new Document("id", "request")));
        insert("a-deciding", "owner-a", new Document("pendingLocationDecision", new Document("operationId", "decision")));

        AdminLiveOwnerPage first = service.getOwners("admin", 0, 1);
        AdminLiveOwnerPage second = service.getOwners("admin", 1, 1);
        assertEquals(2, first.totalItems());
        assertEquals(2, first.totalPages());
        assertEquals("owner-a", first.items().get(0).ownerId());
        assertEquals(5, first.items().get(0).livePropertyCount());
        assertEquals("Owner A", first.items().get(0).ownerName());
        assertEquals("owner-b", second.items().get(0).ownerId());

        AdminOwnerPropertiesResponse live = service.getOwnerProperties("admin", "owner-a", "live", 0, 20);
        assertEquals(5, live.items().size());
        assertTrue(live.items().stream().allMatch(item -> item.live()
                && item.property().getId().startsWith("a-live-")));

        // These two documents deliberately contain only a marker, not complete
        // reservation/decision payloads. Their exclusion was tested above.
        // Remove the markers before mapping the unrestricted management DTOs.
        mongo.getCollection("properties").deleteMany(new Document("_id",
                new Document("$in", List.of("a-reserved", "a-deciding"))));
        AdminOwnerPropertiesResponse all = service.getOwnerProperties("admin", "owner-a", "all", 0, 20);
        assertEquals(10, all.totalItems());
        assertTrue(all.items().stream().allMatch(item -> "owner-a".equals(item.property().getLandlordId())));
    }

    @Test
    void completedOffOnTransitionsAreVisibleOnTheNextQueryWithoutCaching() {
        insert("hotel", "owner-a", new Document());
        assertEquals(1, service.getOwners("admin", 0, 20).totalItems());
        mongo.getCollection("properties").updateOne(new Document("_id", "hotel"),
                new Document("$set", new Document("liveSession", false)));
        assertTrue(service.getOwners("admin", 0, 20).items().isEmpty());
        assertTrue(service.getOwnerProperties("admin", "owner-a", "live", 0, 20).items().isEmpty());
        mongo.getCollection("properties").updateOne(new Document("_id", "hotel"),
                new Document("$set", new Document("liveSession", true)));
        assertEquals(1, service.getOwners("admin", 0, 20).items().get(0).livePropertyCount());
        assertEquals(1, service.getOwnerProperties("admin", "owner-a", "live", 0, 20).items().size());
    }

    @Test
    void occupancyIsIndependentFromOperationalSessionMonitoring() {
        insert("occupied", "owner-a", new Document("availabilityStatus", "OCCUPIED"));
        assertEquals(1, service.getOwners("admin", 0, 20).items().get(0).livePropertyCount());
    }

    private void insert(String id, String ownerId, Document changes) {
        Document value = new Document("_id", id)
                .append("landlordId", ownerId).append("propertyName", id)
                .append("verificationStatus", "VERIFIED").append("status", "ACTIVE")
                .append("availabilityStatus", "AVAILABLE").append("liveSession", true)
                .append("archived", false).append("adminSuspended", false);
        value.putAll(changes);
        mongo.getCollection("properties").insertOne(value);
    }

    private static User user(String id, UserRole role, String name) {
        User user = new User();
        user.setId(id);
        user.setRole(role);
        user.setFullName(name);
        return user;
    }
}
