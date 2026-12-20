package com.onlyrooms.landlord.service;

import com.onlyrooms.customer.dto.CustomerRequestDtos.BookingStatus;
import com.onlyrooms.customer.dto.CustomerRequestDtos.StayType;
import com.onlyrooms.customer.entity.CustomerBookingRequest;
import com.onlyrooms.customer.service.CustomerAccessService;
import com.onlyrooms.landlord.dto.LandlordDashboardDtos.StatusUpdate;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertyStatus;
import com.onlyrooms.property.entity.PropertyType;
import com.onlyrooms.property.entity.PropertyVerificationStatus;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LandlordDashboardServiceTest {
    private static final Instant NOW = Instant.parse("2030-01-01T10:00:00.123456789Z");
    private MongoTemplate mongo;
    private UserRepository users;
    private LandlordDashboardService service;

    @BeforeEach
    void setUp() {
        mongo = mock(MongoTemplate.class);
        users = mock(UserRepository.class);
        service = new LandlordDashboardService(mongo, new CustomerAccessService(users),
                Clock.fixed(NOW, ZoneOffset.UTC));
        when(users.findById("owner-1")).thenReturn(Optional.of(user("owner-1", UserRole.LANDLORD)));
        when(users.findById("tenant-1")).thenReturn(Optional.of(user("tenant-1", UserRole.TENANT)));
        when(mongo.find(any(Query.class), eq(Property.class))).thenReturn(List.of());
        when(mongo.find(any(Query.class), eq(CustomerBookingRequest.class))).thenReturn(List.of());
        when(mongo.getCollectionName(Property.class)).thenReturn("properties");
        when(mongo.find(any(Query.class), eq(Document.class), eq("properties"))).thenReturn(List.of());
    }

    @Test
    void verifiedPropertyIdsAreProjectedAndCurrentEligibilityIsIncludedInEveryListRead() {
        when(mongo.find(any(Query.class), eq(Property.class)))
                .thenReturn(List.of(property("property-1"), property("property-2")));
        when(mongo.count(any(Query.class), eq(CustomerBookingRequest.class))).thenAnswer(call -> {
            Query query = call.getArgument(0);
            return query.getQueryObject().containsKey("status") ? 7L : 22L;
        });
        when(mongo.find(any(Query.class), eq(CustomerBookingRequest.class)))
                .thenReturn(List.of(booking(BookingStatus.REQUESTED, 0), booking(BookingStatus.CANCELLED, 1)));

        var response = service.requests("owner-1", 2, 10);
        assertEquals(22, response.totalElements());
        assertEquals(3, response.totalPages());
        assertEquals(7, response.verifiedRequestCount());
        assertEquals(2, response.items().size());
        assertEquals(BookingStatus.CANCELLED, response.items().getLast().status());

        ArgumentCaptor<Query> propertyQuery = ArgumentCaptor.forClass(Query.class);
        verify(mongo).find(propertyQuery.capture(), eq(Property.class));
        assertEligibility(propertyQuery.getValue(), false);
        assertEquals(new Document("_id", 1), propertyQuery.getValue().getFieldsObject());

        ArgumentCaptor<Query> requestQuery = ArgumentCaptor.forClass(Query.class);
        verify(mongo).find(requestQuery.capture(), eq(CustomerBookingRequest.class));
        assertEquals("owner-1", requestQuery.getValue().getQueryObject().get("landlordId"));
        assertEquals(List.of("property-1", "property-2"), requestQuery.getValue().getQueryObject()
                .get("propertyId", Document.class).get("$in"));
        assertEquals(20, requestQuery.getValue().getSkip());
        assertEquals(10, requestQuery.getValue().getLimit());
        assertEquals(new Document("createdAt", -1).append("_id", -1),
                requestQuery.getValue().getSortObject());
        verify(mongo, times(2)).count(any(Query.class), eq(CustomerBookingRequest.class));
    }

    @Test
    void noEligiblePropertiesNeverFallsBackToReadingEveryRequest() {
        var response = service.requests("owner-1", 0, 20);
        assertTrue(response.items().isEmpty());
        assertEquals(0, response.totalElements());
        assertEquals(0, response.verifiedRequestCount());
        verify(mongo, never()).find(any(Query.class), eq(CustomerBookingRequest.class));
        verify(mongo, never()).count(any(Query.class), eq(CustomerBookingRequest.class));
    }

    @Test
    void currentDatabaseRoleIsCheckedForEveryOperation() {
        assertStatus(403, () -> service.requests("tenant-1", 0, 20));
        assertStatus(403, () -> service.request("tenant-1", "booking-1"));
        assertStatus(403, () -> service.updateRequest("tenant-1", "booking-1", cancel(0)));
        assertStatus(403, () -> service.properties("tenant-1", "VERIFIED"));
        assertStatus(403, () -> service.summary("tenant-1"));
        verifyNoInteractions(mongo);
    }

    @Test
    void absentOrDeletedAccountIsUnauthorized() {
        assertStatus(401, () -> service.requests(null, 0, 20));
        assertStatus(401, () -> service.summary("deleted-owner"));
        verifyNoInteractions(mongo);
    }

    @Test
    void paginationAndUnsupportedPropertyFilterAreRejectedBeforeDataReads() {
        assertStatus(400, () -> service.requests("owner-1", -1, 20));
        assertStatus(400, () -> service.requests("owner-1", 0, 51));
        assertStatus(400, () -> service.requests("owner-1", 10001, 20));
        assertStatus(400, () -> service.properties("owner-1", "PENDING"));
        verifyNoInteractions(mongo);
    }

    @Test
    void detailRequiresRequestOwnerAndCurrentEligiblePropertyWithoutRequiringLiveSession() {
        when(mongo.findOne(any(Query.class), eq(CustomerBookingRequest.class)))
                .thenReturn(booking(BookingStatus.REQUESTED, 0));
        when(mongo.exists(any(Query.class), eq(Property.class))).thenReturn(true);
        assertEquals("booking-1", service.request("owner-1", "booking-1").id());

        ArgumentCaptor<Query> requestQuery = ArgumentCaptor.forClass(Query.class);
        verify(mongo).findOne(requestQuery.capture(), eq(CustomerBookingRequest.class));
        assertEquals("owner-1", requestQuery.getValue().getQueryObject().get("landlordId"));
        assertEquals("booking-1", requestQuery.getValue().getQueryObject().get("_id"));
        ArgumentCaptor<Query> propertyQuery = ArgumentCaptor.forClass(Query.class);
        verify(mongo).exists(propertyQuery.capture(), eq(Property.class));
        assertEligibility(propertyQuery.getValue(), true);
    }

    @Test
    void wrongOwnerOrMissingRequestDoesNotRevealPropertyOrData() {
        assertStatus(404, () -> service.request("owner-1", "another-booking"));
        assertStatus(404, () -> service.updateRequest("owner-1", "another-booking", cancel(0)));
        verify(mongo, never()).exists(any(Query.class), eq(Property.class));
        verifyNoWrites();
    }

    @Test
    void propertyNoLongerVerifiedOrOwnedMakesDetailAndMutationUnavailable() {
        when(mongo.findOne(any(Query.class), eq(CustomerBookingRequest.class)))
                .thenReturn(booking(BookingStatus.REQUESTED, 0));
        when(mongo.exists(any(Query.class), eq(Property.class))).thenReturn(false);
        assertStatus(404, () -> service.request("owner-1", "booking-1"));
        assertStatus(404, () -> service.updateRequest("owner-1", "booking-1", cancel(0)));
        verifyNoWrites();
    }

    @Test
    void cancellationAtomicallyChangesOnlyRequestStatusAndItsHistory() {
        when(mongo.findOne(any(Query.class), eq(CustomerBookingRequest.class)))
                .thenReturn(booking(BookingStatus.REQUESTED, 0));
        when(mongo.exists(any(Query.class), eq(Property.class))).thenReturn(true);
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(CustomerBookingRequest.class))).thenReturn(booking(BookingStatus.CANCELLED, 1));
        assertEquals(BookingStatus.CANCELLED,
                service.updateRequest("owner-1", "booking-1", cancel(0)).status());

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> change = ArgumentCaptor.forClass(Update.class);
        ArgumentCaptor<FindAndModifyOptions> options = ArgumentCaptor.forClass(FindAndModifyOptions.class);
        verify(mongo).findAndModify(query.capture(), change.capture(), options.capture(),
                eq(CustomerBookingRequest.class));
        Document match = query.getValue().getQueryObject();
        assertEquals("booking-1", match.get("_id"));
        assertEquals("owner-1", match.get("landlordId"));
        assertEquals("property-1", match.get("propertyId"));
        assertEquals(BookingStatus.REQUESTED, match.get("status"));
        assertEquals(0L, match.get("revision"));
        assertTrue(options.getValue().isReturnNew());
        Document update = change.getValue().getUpdateObject();
        assertEquals(new Document("status", BookingStatus.CANCELLED)
                        .append("updatedAt", Instant.parse("2030-01-01T10:00:00.123Z")),
                update.get("$set"));
        assertEquals(new Document("revision", 1), update.get("$inc"));
        var event = (CustomerBookingRequest.Activity) update.get("$push", Document.class).get("activity");
        assertEquals("owner-1", event.actorId());
        assertEquals(BookingStatus.CANCELLED, event.status());
        assertEquals(Instant.parse("2030-01-01T10:00:00.123Z"), event.occurredAt());
        verify(mongo, never()).save(any(Property.class));
        verify(mongo, never()).findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(Property.class));
    }

    @Test
    void cancelledRetryDoesNotWriteOrAppendAnExtraActivityEvent() {
        when(mongo.findOne(any(Query.class), eq(CustomerBookingRequest.class)))
                .thenReturn(booking(BookingStatus.CANCELLED, 1));
        when(mongo.exists(any(Query.class), eq(Property.class))).thenReturn(true);
        assertEquals(1, service.updateRequest("owner-1", "booking-1", cancel(0)).revision());
        verifyNoWrites();
    }

    @Test
    void staleRevisionCannotOverwriteANewerRequest() {
        when(mongo.findOne(any(Query.class), eq(CustomerBookingRequest.class)))
                .thenReturn(booking(BookingStatus.REQUESTED, 2));
        when(mongo.exists(any(Query.class), eq(Property.class))).thenReturn(true);
        assertStatus(409, () -> service.updateRequest("owner-1", "booking-1", cancel(0)));
        verifyNoWrites();
    }

    @Test
    void cancellationRaceReconcilesThePersistedWinner() {
        when(mongo.findOne(any(Query.class), eq(CustomerBookingRequest.class)))
                .thenReturn(booking(BookingStatus.REQUESTED, 0), booking(BookingStatus.CANCELLED, 1));
        when(mongo.exists(any(Query.class), eq(Property.class))).thenReturn(true);
        assertEquals(BookingStatus.CANCELLED,
                service.updateRequest("owner-1", "booking-1", cancel(0)).status());
        verify(mongo, times(1)).findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(CustomerBookingRequest.class));
        verify(mongo, times(2)).exists(any(Query.class), eq(Property.class));
    }

    @Test
    void lostCasWithUnchangedStatusRequiresRefresh() {
        when(mongo.findOne(any(Query.class), eq(CustomerBookingRequest.class)))
                .thenReturn(booking(BookingStatus.REQUESTED, 0), booking(BookingStatus.REQUESTED, 1));
        when(mongo.exists(any(Query.class), eq(Property.class))).thenReturn(true);
        assertStatus(409, () -> service.updateRequest("owner-1", "booking-1", cancel(0)));
    }

    @Test
    void cancelledRequestCannotBeReopenedAndInvalidIdsNeverReachDatabase() {
        assertStatus(400, () -> service.updateRequest("owner-1", "booking-1",
                new StatusUpdate(BookingStatus.REQUESTED, 0L)));
        assertStatus(400, () -> service.updateRequest("owner-1", "booking-1",
                new StatusUpdate(BookingStatus.CANCELLED, -1L)));
        assertStatus(400, () -> service.request("owner-1", "{$ne:null}"));
        verifyNoInteractions(mongo);
    }

    @Test
    void propertyEndpointRetainsLegacyLiveStateAndExistingDtoFields() {
        Property legacy = property("legacy");
        legacy.setLiveSession(null);
        legacy.setLocationVerified(true);
        legacy.setLocationLocked(true);
        Property offline = property("offline");
        offline.setLiveSession(false);
        Property suspended = property("suspended");
        suspended.setAdminSuspended(true);
        when(mongo.find(any(Query.class), eq(Property.class))).thenReturn(List.of(legacy, offline, suspended));
        var response = service.properties("owner-1", "VERIFIED");
        assertTrue(response.getFirst().isSessionActive());
        assertTrue(response.getFirst().isLiveSession());
        assertEquals("legacy", response.getFirst().getId());
        assertEquals(PropertyVerificationStatus.VERIFIED, response.getFirst().getVerificationStatus());
        assertFalse(response.get(1).isSessionActive());
        assertTrue(response.get(2).isAdminSuspended());
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).find(query.capture(), eq(Property.class));
        assertEligibility(query.getValue(), false);
        verifyNoWrites();
    }

    @Test
    void noStatusFilterRetainsAllOwnedPropertiesForManagement() {
        service.properties("owner-1", null);
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).find(query.capture(), eq(Property.class));
        assertEquals(new Document("landlordId", "owner-1"), query.getValue().getQueryObject());
    }

    @Test
    void summaryUsesCompactOwnerReadAndMatchesCatalogueEligibility() {
        Property verified = property("verified");
        verified.setLiveSession(false);
        Property suspended = property("suspended");
        suspended.setAdminSuspended(true);
        Property pending = property("pending");
        pending.setVerificationStatus(PropertyVerificationStatus.PENDING);
        Property archivedPending = property("archived-pending");
        archivedPending.setVerificationStatus(PropertyVerificationStatus.PENDING);
        archivedPending.setArchived(true);
        Property inactive = property("inactive");
        inactive.setStatus(PropertyStatus.INACTIVE);
        Document missingStatus = new Document("_id", "missing-status")
                .append("verificationStatus", "VERIFIED");
        Document nullStatus = new Document("_id", "null-status")
                .append("verificationStatus", "VERIFIED").append("status", null);
        Document missingVerification = new Document("_id", "missing-verification").append("status", "ACTIVE");
        Document nullVerification = new Document("_id", "null-verification")
                .append("verificationStatus", null).append("status", "ACTIVE");
        when(mongo.find(any(Query.class), eq(Document.class), eq("properties")))
                .thenReturn(List.of(raw(verified), raw(suspended), raw(pending),
                        raw(archivedPending), raw(inactive), missingStatus, nullStatus,
                        missingVerification, nullVerification));
        when(mongo.count(any(Query.class), eq(CustomerBookingRequest.class))).thenReturn(6L);

        var response = service.summary("owner-1");
        assertEquals(3, response.verifiedProperties());
        assertEquals(9, response.totalProperties());
        assertEquals(2, response.pendingReview());
        assertEquals(1, response.archivedProperties());
        assertEquals(6, response.incomingVerifiedRequests());
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).find(query.capture(), eq(Document.class), eq("properties"));
        assertEquals(new Document("landlordId", "owner-1"), query.getValue().getQueryObject());
        assertEquals(4, query.getValue().getFieldsObject().size());
        assertFalse(query.getValue().getFieldsObject().containsKey("roomPhotos"));
        ArgumentCaptor<Query> count = ArgumentCaptor.forClass(Query.class);
        verify(mongo).count(count.capture(), eq(CustomerBookingRequest.class));
        assertEquals(List.of("verified", "suspended", "missing-status"), count.getValue().getQueryObject()
                .get("propertyId", Document.class).get("$in"));
        assertEquals(BookingStatus.REQUESTED, count.getValue().getQueryObject().get("status"));
        verify(mongo, never()).find(any(Query.class), eq(CustomerBookingRequest.class));
    }

    private void assertEligibility(Query query, boolean hasId) {
        Document filter = query.getQueryObject();
        assertEquals("owner-1", filter.get("landlordId"));
        assertEquals(PropertyVerificationStatus.VERIFIED, filter.get("verificationStatus"));
        assertEquals(List.of(new Document("status", PropertyStatus.ACTIVE),
                new Document("status", new Document("$exists", false))), filter.get("$or"));
        assertEquals(new Document("$ne", true), filter.get("archived"));
        assertEquals(hasId ? 5 : 4, filter.size());
        assertFalse(filter.containsKey("liveSession"));
        assertFalse(filter.containsKey("adminSuspended"));
    }

    private void verifyNoWrites() {
        verify(mongo, never()).findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(CustomerBookingRequest.class));
        verify(mongo, never()).save(any(Property.class));
    }

    private StatusUpdate cancel(long revision) { return new StatusUpdate(BookingStatus.CANCELLED, revision); }

    private Property property(String id) {
        Property property = new Property("owner-1", "Test Hotel", PropertyType.HOTEL);
        property.setId(id);
        property.setVerificationStatus(PropertyVerificationStatus.VERIFIED);
        return property;
    }

    private Document raw(Property property) {
        return new Document("_id", property.getId())
                .append("verificationStatus", property.getVerificationStatus().name())
                .append("status", property.getStatus().name()).append("archived", property.isArchived());
    }

    private CustomerBookingRequest booking(BookingStatus status, long revision) {
        return new CustomerBookingRequest("booking-1", "30f26cd6-a1d0-4d24-a671-e8ca754ddfcf",
                "tenant-1", "Test Customer", "owner-1", "property-1", "Test Hotel", StayType.DAILY,
                NOW.plusSeconds(172800), NOW.plusSeconds(259200), 2, "Quiet room", status,
                new BigDecimal("1800.00"), "INR", NOW, NOW, revision,
                List.of(new CustomerBookingRequest.Activity("tenant-1", status, NOW)));
    }

    private User user(String id, UserRole role) {
        User user = new User("Test Account", "test@example.test", "9000000000", "hash", role);
        user.setId(id);
        return user;
    }

    private void assertStatus(int expected, Runnable operation) {
        assertEquals(expected, assertThrows(ResponseStatusException.class, operation::run)
                .getStatusCode().value());
    }
}
