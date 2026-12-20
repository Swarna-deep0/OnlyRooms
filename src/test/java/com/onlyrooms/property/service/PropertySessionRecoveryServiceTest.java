package com.onlyrooms.property.service;

import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertySessionEvent;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PropertySessionRecoveryServiceTest {

    private MongoTemplate mongoTemplate;
    private PropertySessionActivityService activityService;
    private PropertySessionRecoveryService recoveryService;

    @BeforeEach
    void setUp() {

        mongoTemplate = mock(MongoTemplate.class);

        activityService =
                mock(PropertySessionActivityService.class);

        recoveryService = new PropertySessionRecoveryService(
                mongoTemplate,
                activityService
        );
    }

    private Property pendingProperty(String id) {

        Property property = new Property();

        property.setId(id);
        property.setLandlordId("landlord-1");
        property.setWriteRevision(1L);
        property.setLiveSession(false);

        property.setPendingSessionEvent(
                new PropertySessionEvent(
                        "operation-" + id,
                        id,
                        "landlord-1",
                        "session-" + id,
                        true,
                        false,
                        Instant.now(),
                        1L
                )
        );

        return property;
    }

    @Test
    void failedEventDoesNotPreventRecoveryOfOtherProperties() {

        Property first = pendingProperty("property-1");
        Property second = pendingProperty("property-2");

        AtomicBoolean closed = new AtomicBoolean(false);

        when(mongoTemplate.stream(
                any(Query.class),
                eq(Property.class)
        )).thenReturn(
                Stream.of(first, second)
                        .onClose(() -> closed.set(true))
        );

        when(activityService.flushPending(first))
                .thenThrow(
                        new DataAccessResourceFailureException(
                                "Simulated activity write failure"
                        )
                );

        assertDoesNotThrow(
                () -> recoveryService.recoverPendingEvents()
        );

        verify(activityService).flushPending(first);
        verify(activityService).flushPending(second);

        assertTrue(closed.get());
    }

    @Test
    void concurrentRevisionConflictDoesNotStopRecovery() {

        Property first = pendingProperty("property-1");
        Property second = pendingProperty("property-2");

        when(mongoTemplate.stream(
                any(Query.class),
                eq(Property.class)
        )).thenReturn(Stream.of(first, second));

        when(activityService.flushPending(first))
                .thenThrow(
                        new ResponseStatusException(
                                HttpStatus.CONFLICT,
                                "Concurrent revision change"
                        )
                );

        assertDoesNotThrow(
                () -> recoveryService.recoverPendingEvents()
        );

        verify(activityService).flushPending(first);
        verify(activityService).flushPending(second);
    }

    @Test
    void databaseConnectionFailureDoesNotDisableFutureRecovery() {

        Property property = pendingProperty("property-1");

        when(mongoTemplate.stream(
                any(Query.class),
                eq(Property.class)
        )).thenThrow(
                new DataAccessResourceFailureException(
                        "Simulated MongoDB outage"
                )
        ).thenReturn(Stream.of(property));

        assertDoesNotThrow(
                () -> recoveryService.recoverPendingEvents()
        );

        verifyNoInteractions(activityService);

        assertDoesNotThrow(
                () -> recoveryService.recoverPendingEvents()
        );

        verify(activityService).flushPending(property);
    }
}
