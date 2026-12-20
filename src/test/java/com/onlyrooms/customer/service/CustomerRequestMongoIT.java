package com.onlyrooms.customer.service;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.onlyrooms.customer.config.CustomerRequestIndexConfiguration;
import com.onlyrooms.customer.dto.CustomerRequestDtos.*;
import com.onlyrooms.customer.entity.CustomerBookingRequest;
import com.onlyrooms.customer.entity.CustomerSupportRequest;
import com.onlyrooms.property.dto.NearbyPropertyResponse;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertyType;
import com.onlyrooms.property.repository.PropertyRepository;
import com.onlyrooms.property.service.PropertyService;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Explicit integration gate: requires local MongoDB; uses only its own random test database. */
class CustomerRequestMongoIT {
    private static final String DATABASE = "onlyrooms_customer_it_" + UUID.randomUUID().toString().replace("-", "");
    private static final Instant NOW = Instant.parse("2030-01-01T10:00:00Z");
    private static MongoClient client;
    private static MongoTemplate mongo;
    private static boolean databaseInitialized;
    private CustomerBookingService bookings;
    private CustomerSupportService support;
    private PropertyService visibility;

    @BeforeAll
    static void connect() throws Exception {
        client = MongoClients.create("mongodb://localhost:27017/?serverSelectionTimeoutMS=3000");
        mongo = new MongoTemplate(client, DATABASE);
        mongo.getDb().runCommand(new Document("ping", 1));
        databaseInitialized = true;
        new CustomerRequestIndexConfiguration().customerRequestIndexes(mongo)
                .run(new DefaultApplicationArguments(new String[0]));
    }

    @AfterAll
    static void cleanUp() {
        try {
            if (databaseInitialized && mongo != null && DATABASE.matches("onlyrooms_customer_it_[a-f0-9]{32}")) {
                mongo.getDb().drop();
            }
        } finally {
            if (client != null) client.close();
        }
    }

    @BeforeEach
    void services() {
        mongo.remove(new Query(), CustomerBookingRequest.class);
        mongo.remove(new Query(), CustomerSupportRequest.class);
        UserRepository users = mock(UserRepository.class);
        when(users.findById("tenant-1")).thenReturn(Optional.of(user("tenant-1", UserRole.TENANT)));
        when(users.findById("owner-1")).thenReturn(Optional.of(user("owner-1", UserRole.LANDLORD)));
        when(users.findById("admin-1")).thenReturn(Optional.of(user("admin-1", UserRole.ADMIN)));
        CustomerAccessService access = new CustomerAccessService(users);
        Property property = new Property("owner-1", "Test Hotel", PropertyType.HOTEL);
        property.setId("property-1");
        property.setDailyStayAvailable(true);
        property.setNightlyPrice(new BigDecimal("1800.00"));
        PropertyRepository properties = mock(PropertyRepository.class);
        when(properties.findById("property-1")).thenReturn(Optional.of(property));
        visibility = mock(PropertyService.class);
        when(visibility.getPublicPropertyById("property-1")).thenReturn(new NearbyPropertyResponse(property));
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        bookings = new CustomerBookingService(mongo, access, visibility, properties, clock);
        support = new CustomerSupportService(mongo, access, clock);
    }

    @Test
    void persistedRequestIsVisibleToCustomerLandlordAndAdministrator() {
        BookingResponse created = bookings.create("tenant-1", request());
        assertEquals(created.id(), bookings.forCustomer("tenant-1", 0, 20).items().getFirst().id());
        assertEquals(created.id(), bookings.forLandlord("owner-1", 0, 20).items().getFirst().id());
        assertEquals(created.id(), bookings.forAdmin("admin-1", 0, 20).items().getFirst().id());
        assertEquals(0, created.nightlyPriceSnapshot().compareTo(new BigDecimal("1800.00")));
    }

    @Test
    void simultaneousDuplicateSubmissionsPersistOnlyOneRequest() throws Exception {
        BookingCreateRequest request = request();
        NearbyPropertyResponse available = visibility.getPublicPropertyById("property-1");
        CyclicBarrier beforeInsert = new CyclicBarrier(4);
        when(visibility.getPublicPropertyById("property-1")).thenAnswer(invocation -> {
            // All first-wave writers have read a missing id before any can insert it.
            beforeInsert.await(5, TimeUnit.SECONDS);
            return available;
        });
        try (var executor = Executors.newFixedThreadPool(4)) {
            List<Future<BookingResponse>> results = new ArrayList<>();
            for (int i = 0; i < 8; i++) results.add(executor.submit(() -> bookings.create("tenant-1", request)));
            String id = results.getFirst().get(10, TimeUnit.SECONDS).id();
            for (Future<BookingResponse> result : results) {
                assertEquals(id, result.get(10, TimeUnit.SECONDS).id());
            }
        }
        assertEquals(1, mongo.count(new Query(), CustomerBookingRequest.class));
    }

    @Test
    void cancellationAndHistoryCommitTogetherAndRetryDoesNotDuplicateEvent() {
        BookingResponse created = bookings.create("tenant-1", request());
        bookings.cancel("tenant-1", created.id(), 0L);
        BookingResponse retried = bookings.cancel("tenant-1", created.id(), 0L);
        assertEquals(BookingStatus.CANCELLED, retried.status());
        assertEquals(1, retried.revision());
        assertEquals(2, retried.history().size());
        CustomerBookingRequest persisted = mongo.findById(created.id(), CustomerBookingRequest.class);
        assertNotNull(persisted);
        assertEquals(2, persisted.activity().size());
        assertEquals("tenant-1", persisted.activity().getLast().actorId());
    }

    @Test
    void millisecondDateStorageDoesNotBreakAnExactRequestRetry() {
        BookingCreateRequest original = request();
        BookingCreateRequest nanos = new BookingCreateRequest(original.requestId(), original.propertyId(),
                original.stayType(), original.startsAt().plusNanos(123456789),
                original.endsAt().plusNanos(123456789), original.guests(), original.note());
        String id = bookings.create("tenant-1", nanos).id();
        assertEquals(id, bookings.create("tenant-1", nanos).id());
        assertEquals(1, mongo.count(new Query(), CustomerBookingRequest.class));
    }

    @Test
    void actualAdminReplyAppearsInCustomerSupportHistoryWithDurableActorAudit() {
        SupportResponse created = support.create("tenant-1", new SupportCreateRequest(
                UUID.randomUUID().toString(), "Booking help", "Please review my booking request."));
        support.update("admin-1", created.id(),
                new SupportUpdateRequest(0L, SupportStatus.RESOLVED, "Your request has been reviewed."));
        SupportResponse read = support.forCustomer("tenant-1", 0, 20).items().getFirst();
        assertEquals(SupportStatus.RESOLVED, read.status());
        assertEquals("Your request has been reviewed.", read.replies().getFirst().message());
        CustomerSupportRequest persisted = mongo.findById(created.id(), CustomerSupportRequest.class);
        assertNotNull(persisted);
        assertEquals("admin-1", persisted.activity().getLast().actorId());
        assertEquals(2, persisted.activity().size());
    }

    private BookingCreateRequest request() {
        return new BookingCreateRequest(UUID.randomUUID().toString(), "property-1", StayType.DAILY,
                NOW.plusSeconds(172800), NOW.plusSeconds(259200), 2, "Quiet room");
    }

    private User user(String id, UserRole role) {
        User user = new User("Test Account", "test@example.test", "9000000000", "hash", role);
        user.setId(id);
        user.setEmailVerified(true);
        user.setPhoneVerified(true);
        return user;
    }
}
