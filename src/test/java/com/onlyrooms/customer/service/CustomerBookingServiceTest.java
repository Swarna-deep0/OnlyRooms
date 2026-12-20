package com.onlyrooms.customer.service;

import com.onlyrooms.customer.dto.CustomerRequestDtos.*;
import com.onlyrooms.customer.entity.CustomerBookingRequest;
import com.onlyrooms.property.dto.NearbyPropertyResponse;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertyType;
import com.onlyrooms.property.repository.PropertyRepository;
import com.onlyrooms.property.service.PropertyService;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CustomerBookingServiceTest {
    private static final Instant NOW = Instant.parse("2030-01-01T10:00:00Z");
    private static final String KEY = "30f26cd6-a1d0-4d24-a671-e8ca754ddfcf";
    private MongoTemplate mongo;
    private PropertyRepository properties;
    private PropertyService visibility;
    private UserRepository users;
    private CustomerBookingService service;
    private Property property;

    @BeforeEach
    void setUp() {
        mongo = mock(MongoTemplate.class);
        properties = mock(PropertyRepository.class);
        visibility = mock(PropertyService.class);
        users = mock(UserRepository.class);
        service = new CustomerBookingService(mongo, new CustomerAccessService(users),
                visibility, properties, Clock.fixed(NOW, ZoneOffset.UTC));
        when(users.findById("tenant-1")).thenReturn(Optional.of(user("tenant-1", UserRole.TENANT)));
        property = new Property("owner-1", "Test Hotel", PropertyType.HOTEL);
        property.setId("property-1");
        property.setNightlyPrice(new BigDecimal("1800.00"));
        property.setDailyStayAvailable(true);
        when(properties.findById("property-1")).thenReturn(Optional.of(property));
        when(visibility.getPublicPropertyById("property-1")).thenAnswer(invocation -> new NearbyPropertyResponse(property));
        when(mongo.insert(any(CustomerBookingRequest.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void createsPersistedRequestWithServerOwnedIdentityAndPrice() {
        BookingResponse response = service.create("tenant-1", request());
        assertEquals(BookingStatus.REQUESTED, response.status());
        assertEquals("tenant-1", response.requesterId());
        assertEquals("Test Hotel", response.propertyName());
        assertEquals(new BigDecimal("1800.00"), response.nightlyPriceSnapshot());
        assertEquals(0, response.revision());
        assertEquals(1, response.history().size());
        ArgumentCaptor<CustomerBookingRequest> document = ArgumentCaptor.forClass(CustomerBookingRequest.class);
        verify(mongo).insert(document.capture());
        assertEquals("owner-1", document.getValue().landlordId());
        assertEquals(KEY, document.getValue().requestId());
        verify(visibility).getPublicPropertyById("property-1");
        verify(properties, never()).save(any());
    }

    @Test
    void exactRetryReturnsStoredResultEvenWhenPropertyIsNowOffline() {
        CustomerBookingRequest existing = document(BookingStatus.REQUESTED, 0);
        when(mongo.findById(anyString(), eq(CustomerBookingRequest.class))).thenReturn(existing);
        assertEquals(existing.id(), service.create("tenant-1", request()).id());
        verifyNoInteractions(properties, visibility);
        verify(mongo, never()).insert(any(CustomerBookingRequest.class));
    }

    @Test
    void reusedKeyWithChangedPayloadIsConflict() {
        when(mongo.findById(anyString(), eq(CustomerBookingRequest.class)))
                .thenReturn(document(BookingStatus.REQUESTED, 0));
        BookingCreateRequest original = request();
        BookingCreateRequest changed = new BookingCreateRequest(KEY, "property-1", StayType.DAILY,
                original.startsAt(), original.endsAt(), 3, original.note());
        assertStatus(409, () -> service.create("tenant-1", changed));
        verifyNoInteractions(properties, visibility);
    }

    @Test
    void concurrentDuplicateInsertReturnsTheWinningRequest() {
        CustomerBookingRequest saved = document(BookingStatus.REQUESTED, 0);
        when(mongo.findById(anyString(), eq(CustomerBookingRequest.class))).thenReturn(null, saved);
        when(mongo.insert(any(CustomerBookingRequest.class))).thenThrow(new DuplicateKeyException("duplicate"));
        assertEquals(saved.id(), service.create("tenant-1", request()).id());
    }

    @Test
    void unavailablePublicPropertyCannotCreateRequest() {
        when(visibility.getPublicPropertyById("property-1"))
                .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "Hotel not found"));
        assertStatus(404, () -> service.create("tenant-1", request()));
        verify(mongo, never()).insert(any(CustomerBookingRequest.class));
    }

    @Test
    void unsupportedHourlyStayIsRejectedWithoutWriting() {
        assertStatus(409, () -> service.create("tenant-1", hourly()));
        verify(mongo, never()).insert(any(CustomerBookingRequest.class));
    }

    @Test
    void hourlyInquiryDoesNotInventAnHourlyPrice() {
        property.setHourlyStayAvailable(true);
        BookingResponse response = service.create("tenant-1", hourly());
        assertNull(response.nightlyPriceSnapshot());
        assertEquals(StayType.HOURLY, response.stayType());
    }

    @Test
    void invalidTimeRangeIsRejectedBeforeReadingProperty() {
        BookingCreateRequest invalid = new BookingCreateRequest(KEY, "property-1", StayType.HOURLY,
                NOW.plusSeconds(3600), NOW.plus(Duration.ofHours(30)), 2, "");
        assertStatus(400, () -> service.create("tenant-1", invalid));
        verifyNoInteractions(properties, visibility);
    }

    @Test
    void landlordListIsScopedInDatabaseAndPaginationIsBounded() {
        when(users.findById("owner-1")).thenReturn(Optional.of(user("owner-1", UserRole.LANDLORD)));
        when(mongo.find(any(Query.class), eq(CustomerBookingRequest.class))).thenReturn(List.of());
        service.forLandlord("owner-1", 2, 10);
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).find(query.capture(), eq(CustomerBookingRequest.class));
        assertEquals("owner-1", query.getValue().getQueryObject().get("landlordId"));
        assertEquals(20L, query.getValue().getSkip());
        assertEquals(10, query.getValue().getLimit());
        assertEquals(-1, query.getValue().getSortObject().get("_id"));
        assertStatus(400, () -> service.forLandlord("owner-1", 0, 51));
    }

    @Test
    void customerCannotReadLandlordOrAdminListsWithStaleClaims() {
        assertStatus(403, () -> service.forLandlord("tenant-1", 0, 20));
        assertStatus(403, () -> service.forAdmin("tenant-1", 0, 20));
        verifyNoInteractions(mongo);
    }

    @Test
    void cancellationAtomicallyGuardsOwnershipRevisionAndStatus() {
        when(mongo.findOne(any(Query.class), eq(CustomerBookingRequest.class)))
                .thenReturn(document(BookingStatus.REQUESTED, 0));
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(CustomerBookingRequest.class))).thenReturn(document(BookingStatus.CANCELLED, 1));
        assertEquals(BookingStatus.CANCELLED, service.cancel("tenant-1", "booking-1", 0L).status());
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).findAndModify(query.capture(), update.capture(), any(FindAndModifyOptions.class),
                eq(CustomerBookingRequest.class));
        assertEquals("tenant-1", query.getValue().getQueryObject().get("requesterId"));
        assertEquals(0L, query.getValue().getQueryObject().get("revision"));
        assertEquals(BookingStatus.REQUESTED, query.getValue().getQueryObject().get("status"));
        assertTrue(update.getValue().getUpdateObject().containsKey("$push"));
        assertTrue(update.getValue().getUpdateObject().containsKey("$inc"));
    }

    @Test
    void anotherCustomersRequestIsNotDisclosedOrUpdated() {
        when(mongo.findOne(any(Query.class), eq(CustomerBookingRequest.class))).thenReturn(null);
        assertStatus(404, () -> service.cancel("tenant-1", "another-request", 0L));
        verify(mongo, never()).findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(CustomerBookingRequest.class));
    }

    @Test
    void completedCancellationIsIdempotentWithoutAnotherHistoryEvent() {
        when(mongo.findOne(any(Query.class), eq(CustomerBookingRequest.class)))
                .thenReturn(document(BookingStatus.CANCELLED, 1));
        assertEquals(BookingStatus.CANCELLED, service.cancel("tenant-1", "booking-1", 0L).status());
        verify(mongo, never()).findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(CustomerBookingRequest.class));
    }

    @Test
    void staleCancellationRevisionCannotOverwriteCurrentRequest() {
        when(mongo.findOne(any(Query.class), eq(CustomerBookingRequest.class)))
                .thenReturn(document(BookingStatus.REQUESTED, 2));
        assertStatus(409, () -> service.cancel("tenant-1", "booking-1", 0L));
        verify(mongo, never()).findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(CustomerBookingRequest.class));
    }

    @Test
    void competingCancellationReturnsAlreadyCommittedResult() {
        when(mongo.findOne(any(Query.class), eq(CustomerBookingRequest.class)))
                .thenReturn(document(BookingStatus.REQUESTED, 0), document(BookingStatus.CANCELLED, 1));
        // A null CAS result means another request won; reconcile instead of claiming failure.
        assertEquals(BookingStatus.CANCELLED, service.cancel("tenant-1", "booking-1", 0L).status());
        verify(mongo, times(1)).findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(CustomerBookingRequest.class));
    }

    @Test
    void timestampsAreNormalizedToMongoMillisecondPrecisionBeforePersistence() {
        BookingCreateRequest request = request();
        BookingCreateRequest nanos = new BookingCreateRequest(KEY, "property-1", StayType.DAILY,
                request.startsAt().plusNanos(123456789), request.endsAt().plusNanos(123456789), 2, request.note());
        BookingResponse response = service.create("tenant-1", nanos);
        assertEquals(123000000, response.startsAt().getNano());
        assertEquals(123000000, response.endsAt().getNano());
    }

    private BookingCreateRequest request() {
        return new BookingCreateRequest(KEY, "property-1", StayType.DAILY,
                NOW.plus(Duration.ofDays(2)), NOW.plus(Duration.ofDays(3)), 2, "Quiet room");
    }

    private BookingCreateRequest hourly() {
        return new BookingCreateRequest(KEY, "property-1", StayType.HOURLY,
                NOW.plus(Duration.ofDays(2)), NOW.plus(Duration.ofDays(2)).plusSeconds(7200), 2, "");
    }

    private CustomerBookingRequest document(BookingStatus status, long revision) {
        BookingCreateRequest request = request();
        return new CustomerBookingRequest("booking-1", KEY, "tenant-1", "Test Customer",
                "owner-1", "property-1", "Test Hotel", StayType.DAILY, request.startsAt(),
                request.endsAt(), 2, request.note(), status, new BigDecimal("1800.00"),
                "INR", NOW, NOW, revision,
                List.of(new CustomerBookingRequest.Activity("tenant-1", status, NOW)));
    }

    private User user(String id, UserRole role) {
        User user = new User("Test Customer", "customer@example.test", "9000000000", "hash", role);
        user.setId(id);
        user.setEmailVerified(true);
        user.setPhoneVerified(true);
        return user;
    }

    private void assertStatus(int expected, Runnable operation) {
        assertEquals(expected, assertThrows(ResponseStatusException.class, operation::run)
                .getStatusCode().value());
    }
}
