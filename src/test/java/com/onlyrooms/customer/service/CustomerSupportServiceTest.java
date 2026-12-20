package com.onlyrooms.customer.service;

import com.onlyrooms.customer.dto.CustomerRequestDtos.*;
import com.onlyrooms.customer.entity.CustomerSupportRequest;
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
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CustomerSupportServiceTest {
    private static final Instant NOW = Instant.parse("2030-01-01T10:00:00Z");
    private static final String KEY = "c2b91b43-9309-4129-bad8-c916672d8b7d";
    private MongoTemplate mongo;
    private UserRepository users;
    private CustomerSupportService service;

    @BeforeEach
    void setUp() {
        mongo = mock(MongoTemplate.class);
        users = mock(UserRepository.class);
        service = new CustomerSupportService(mongo, new CustomerAccessService(users),
                Clock.fixed(NOW, ZoneOffset.UTC));
        when(users.findById("tenant-1")).thenReturn(Optional.of(user("tenant-1", UserRole.TENANT)));
        when(users.findById("admin-1")).thenReturn(Optional.of(user("admin-1", UserRole.ADMIN)));
        when(mongo.insert(any(CustomerSupportRequest.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void persistsCustomerBoundRequestWithoutAnInventedReply() {
        SupportResponse saved = service.create("tenant-1", request());
        assertEquals(SupportStatus.OPEN, saved.status());
        assertEquals("tenant-1", saved.requesterId());
        assertEquals("Booking help", saved.subject());
        assertTrue(saved.replies().isEmpty());
        ArgumentCaptor<CustomerSupportRequest> document = ArgumentCaptor.forClass(CustomerSupportRequest.class);
        verify(mongo).insert(document.capture());
        assertEquals(1, document.getValue().activity().size());
        assertEquals("tenant-1", document.getValue().activity().get(0).actorId());
    }

    @Test
    void duplicateNetworkRetryReturnsOriginalRequest() {
        when(mongo.findById(anyString(), eq(CustomerSupportRequest.class))).thenReturn(document());
        assertEquals("support-1", service.create("tenant-1", request()).id());
        verify(mongo, never()).insert(any(CustomerSupportRequest.class));
    }

    @Test
    void concurrentInsertCollisionReconcilesById() {
        when(mongo.findById(anyString(), eq(CustomerSupportRequest.class))).thenReturn(null, document());
        when(mongo.insert(any(CustomerSupportRequest.class))).thenThrow(new DuplicateKeyException("duplicate"));
        assertEquals("support-1", service.create("tenant-1", request()).id());
    }

    @Test
    void changedMessageCannotReuseIdempotencyKey() {
        when(mongo.findById(anyString(), eq(CustomerSupportRequest.class))).thenReturn(document());
        assertStatus(409, () -> service.create("tenant-1",
                new SupportCreateRequest(KEY, "Booking help", "This is a different issue.")));
    }

    @Test
    void customerHistoryQueryCannotReadOtherCustomers() {
        when(mongo.find(any(Query.class), eq(CustomerSupportRequest.class))).thenReturn(List.of());
        service.forCustomer("tenant-1", 0, 20);
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).find(query.capture(), eq(CustomerSupportRequest.class));
        assertEquals("tenant-1", query.getValue().getQueryObject().get("requesterId"));
    }

    @Test
    void administratorReplyAppendsActivityInSameGuardedUpdate() {
        CustomerSupportRequest saved = new CustomerSupportRequest("support-1", KEY, "tenant-1", "Customer",
                "Booking help", request().message(), SupportStatus.RESOLVED, NOW, NOW, 1,
                List.of(new CustomerSupportRequest.Activity("admin-1", SupportStatus.RESOLVED, NOW,
                        "Your request has been reviewed.")));
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(CustomerSupportRequest.class))).thenReturn(saved);
        SupportResponse response = service.update("admin-1", "support-1",
                new SupportUpdateRequest(0L, SupportStatus.RESOLVED, "Your request has been reviewed."));
        assertEquals(SupportStatus.RESOLVED, response.status());
        assertEquals(1, response.replies().size());
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).findAndModify(query.capture(), update.capture(), any(FindAndModifyOptions.class),
                eq(CustomerSupportRequest.class));
        assertEquals(0L, query.getValue().getQueryObject().get("revision"));
        assertTrue(query.getValue().getQueryObject().containsKey("activity.99"));
        assertTrue(update.getValue().getUpdateObject().containsKey("$push"));
        assertTrue(update.getValue().getUpdateObject().containsKey("$inc"));
    }

    @Test
    void staleReplyCannotOverwriteAnotherAdministratorsReply() {
        when(mongo.findById("support-1", CustomerSupportRequest.class)).thenReturn(document());
        assertStatus(409, () -> service.update("admin-1", "support-1",
                new SupportUpdateRequest(0L, SupportStatus.RESOLVED, "Reviewed.")));
    }

    @Test
    void tenantCannotPostAnAdministratorReply() {
        assertStatus(403, () -> service.update("tenant-1", "support-1",
                new SupportUpdateRequest(0L, SupportStatus.RESOLVED, "Pretend administrator.")));
        verifyNoInteractions(mongo);
    }

    @Test
    void blankOrOversizedSupportPayloadIsRejectedBeforeWriting() {
        assertStatus(400, () -> service.create("tenant-1", new SupportCreateRequest(KEY, "    ", "x")));
        assertStatus(400, () -> service.create("tenant-1",
                new SupportCreateRequest(KEY, "Booking help", "x".repeat(2001))));
        verifyNoInteractions(mongo);
    }

    private SupportCreateRequest request() {
        return new SupportCreateRequest(KEY, "Booking help", "Please check my booking request.");
    }

    private CustomerSupportRequest document() {
        return new CustomerSupportRequest("support-1", KEY, "tenant-1", "Customer",
                "Booking help", request().message(), SupportStatus.OPEN, NOW, NOW, 0,
                List.of(new CustomerSupportRequest.Activity("tenant-1", SupportStatus.OPEN, NOW, null)));
    }

    private User user(String id, UserRole role) {
        User user = new User("Customer", "customer@example.test", "9000000000", "hash", role);
        user.setId(id);
        user.setEmailVerified(true);
        user.setPhoneVerified(true);
        return user;
    }

    private void assertStatus(int status, Runnable operation) {
        assertEquals(status, assertThrows(ResponseStatusException.class, operation::run)
                .getStatusCode().value());
    }
}
