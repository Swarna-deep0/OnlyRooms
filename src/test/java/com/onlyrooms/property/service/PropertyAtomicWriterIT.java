package com.onlyrooms.property.service;

import java.util.Optional;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.entity.User;
import org.springframework.test.util.ReflectionTestUtils;
import com.onlyrooms.user.repository.UserRepository;
import com.onlyrooms.landlord.repository.LandlordProfileRepository;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;
import com.onlyrooms.property.repository.PropertyRepository;
import com.onlyrooms.property.entity.LocationChangeRequestStatus;
import com.onlyrooms.admin.repository.AdminAuditLogRepository;
import com.onlyrooms.admin.service.AdminAuditLogService;
import com.onlyrooms.admin.entity.AdminAuditLog;
import com.onlyrooms.property.repository.LocationChangeRequestRepository;
import com.onlyrooms.property.entity.LocationChangeRequest;
import org.springframework.dao.DataAccessResourceFailureException;
import com.onlyrooms.property.entity.PropertySessionEvent;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;

import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertyVerificationStatus;

import org.bson.Document;
import org.bson.types.ObjectId;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.geo.GeoJsonPoint;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.mongodb.client.model.Filters.eq;
import static org.junit.jupiter.api.Assertions.*;

class PropertyAtomicWriterIT {

    private static final String TEST_DATABASE =
            "onlyrooms_atomic_test";

    private MongoClient client;
    private MongoTemplate mongoTemplate;
    private MongoCollection<Document> collection;
    private PropertyAtomicWriter writer;
    private ObjectId propertyId;

    @BeforeEach
    void setUp() {

        client = MongoClients.create(
                "mongodb://localhost:27017/"
                        + "?serverSelectionTimeoutMS=5000"
                        + "&connectTimeoutMS=5000"
                        + "&socketTimeoutMS=10000"
        );

        mongoTemplate = new MongoTemplate(
                client,
                TEST_DATABASE
        );

        assertEquals(
                TEST_DATABASE,
                mongoTemplate.getDb().getName()
        );

        collection = mongoTemplate.getCollection("properties");

        writer = new PropertyAtomicWriter(mongoTemplate);

        propertyId = new ObjectId();
    }

    @AfterEach
    void cleanUp() {
        try {
            // Remove only the fixture created by this test.
            if (collection != null && propertyId != null) {
                mongoTemplate.getCollection(
                        "property_session_activity_logs"
                ).deleteMany(
                        eq("propertyId", propertyId.toHexString())
                );

                Query fixtureQuery = new Query(
                        Criteria.where("propertyId")
                                .is(propertyId.toHexString())
                );

                mongoTemplate.remove(
                        fixtureQuery,
                        LocationChangeRequest.class
                );

                mongoTemplate.remove(
                        fixtureQuery,
                        AdminAuditLog.class
                );

                collection.deleteOne(eq("_id", propertyId));
            }
        } finally {
            if (client != null) {
                client.close();
            }
        }
    }

    private void insertProperty(Long revision) {

        Document property = new Document("_id", propertyId)
                .append("landlordId", "integration-landlord")
                .append("propertyName", "Atomic Test Hotel")
                .append("propertyType", "HOTEL")
                .append("verificationStatus", "VERIFIED")
                .append("status", "ACTIVE")
                .append("availabilityStatus", "AVAILABLE")
                .append("archived", false)
                .append("adminSuspended", false)
                .append("locationLocked", true)
                .append("locationVerified", true)
                .append("latitude", 22.5726)
                .append("longitude", 88.3639)
                .append("liveSession", true)
                .append(
                        "location",
                        new Document("type", "Point")
                                .append(
                                        "coordinates",
                                        List.of(88.3639, 22.5726)
                                )
                )
                .append(
                        "existingCustomField",
                        "must-not-be-overwritten"
                );

        if (revision != null) {
            property.append("writeRevision", revision);
        }

        collection.insertOne(property);
    }

    private Property readProperty() {

        Property property = mongoTemplate.findById(
                propertyId.toHexString(),
                Property.class
        );

        assertNotNull(property);

        return property;
    }

    private Document readRawProperty() {

        Document property = collection.find(
                eq("_id", propertyId)
        ).first();

        assertNotNull(property);

        return property;
    }

    @Test
    void legacyRecordReceivesRevisionWithoutLosingFields() {

        insertProperty(null);

        Property snapshot = readProperty();

        assertNull(snapshot.getWriteRevision());

        Property updated = writer.update(
                snapshot,
                new Update().set("liveSession", false)
        );

        assertEquals(
                Long.valueOf(1L),
                updated.getWriteRevision()
        );

        assertFalse(updated.isSessionLive());

        Document raw = readRawProperty();

        assertEquals(
                Boolean.FALSE,
                raw.getBoolean("liveSession")
        );

        assertEquals(
                "must-not-be-overwritten",
                raw.getString("existingCustomField")
        );

        assertEquals(
                "VERIFIED",
                raw.getString("verificationStatus")
        );

        assertTrue(raw.getBoolean("locationLocked"));
        assertFalse(raw.getBoolean("adminSuspended"));
    }

    @Test
    void staleWriteCannotOverwriteNewerSessionState() {

        insertProperty(0L);

        Property firstSnapshot = readProperty();
        Property staleSnapshot = readProperty();

        writer.update(
                firstSnapshot,
                new Update().set("liveSession", false)
        );

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> writer.update(
                        staleSnapshot,
                        new Update()
                                .set("propertyName", "Stale name")
                                .set("liveSession", true)
                )
        );

        assertEquals(
                HttpStatus.CONFLICT,
                exception.getStatusCode()
        );

        Property persisted = readProperty();

        assertFalse(persisted.isSessionLive());

        assertEquals(
                Long.valueOf(1L),
                persisted.getWriteRevision()
        );

        assertEquals(
                "Atomic Test Hotel",
                persisted.getPropertyName()
        );
    }

    @Test
    void simultaneousWritesAllowOnlyOneInitialWinner()
            throws Exception {

        insertProperty(0L);

        Property landlordSnapshot = readProperty();
        Property adminSnapshot = readProperty();

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);

        ExecutorService executor =
                Executors.newFixedThreadPool(2);

        try {
            Future<Boolean> landlord = executor.submit(() ->
                    attemptUpdate(
                            landlordSnapshot,
                            new Update().set("liveSession", false),
                            ready,
                            start
                    )
            );

            Future<Boolean> admin = executor.submit(() ->
                    attemptUpdate(
                            adminSnapshot,
                            new Update().set("adminSuspended", true),
                            ready,
                            start
                    )
            );

            assertTrue(ready.await(5, TimeUnit.SECONDS));

            start.countDown();

            boolean landlordSucceeded =
                    landlord.get(20, TimeUnit.SECONDS);

            boolean adminSucceeded =
                    admin.get(20, TimeUnit.SECONDS);

            assertTrue(
                    landlordSucceeded ^ adminSucceeded,
                    "Exactly one initial write must succeed"
            );

            Property latest = readProperty();

            assertEquals(
                    Long.valueOf(1L),
                    latest.getWriteRevision()
            );

            // Retry only the operation that lost the race.
            if (landlordSucceeded) {
                assertFalse(latest.isSessionLive());
                assertFalse(latest.isAdminSuspended());

                writer.update(
                        latest,
                        new Update().set("adminSuspended", true)
                );
            } else {
                assertTrue(latest.isSessionLive());
                assertTrue(latest.isAdminSuspended());

                writer.update(
                        latest,
                        new Update().set("liveSession", false)
                );
            }

            Property finalState = readProperty();

            assertFalse(finalState.isSessionLive());
            assertTrue(finalState.isAdminSuspended());

            assertEquals(
                    Long.valueOf(2L),
                    finalState.getWriteRevision()
            );

        } finally {
            start.countDown();
            executor.shutdownNow();

            assertTrue(
                    executor.awaitTermination(
                            20, TimeUnit.SECONDS
                    )
            );
        }
    }

    private boolean attemptUpdate(
            Property snapshot,
            Update changes,
            CountDownLatch ready,
            CountDownLatch start) throws InterruptedException {

        ready.countDown();

        if (!start.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException(
                    "Concurrent test start timed out"
            );
        }

        try {
            writer.update(snapshot, changes);

            return true;

        } catch (ResponseStatusException exception) {

            assertEquals(
                    HttpStatus.CONFLICT,
                    exception.getStatusCode()
            );

            return false;
        }
    }

    @Test
    void atomicLocationUpdatePreservesCorrectGeoJsonCoordinates() {

        insertProperty(0L);

        writer.update(
                readProperty(),
                new Update()
                        .set("latitude", 22.5958)
                        .set("longitude", 88.2636)
                        .set(
                                "location",
                                new GeoJsonPoint(88.2636, 22.5958)
                        )
                        .set(
                                "verificationStatus",
                                PropertyVerificationStatus.PENDING
                        )
                        .set("locationVerified", false)
                        .set("locationLocked", true)
        );

        Property persisted = readProperty();

        assertEquals(22.5958, persisted.getLatitude());
        assertEquals(88.2636, persisted.getLongitude());

        assertEquals(88.2636, persisted.getLocation().getX());
        assertEquals(22.5958, persisted.getLocation().getY());

        assertEquals(
                PropertyVerificationStatus.PENDING,
                persisted.getVerificationStatus()
        );

        assertFalse(persisted.isLocationVerified());
        assertTrue(persisted.isLocationLocked());

        Document raw = readRawProperty();

        Document location = raw.get(
                "location",
                Document.class
        );

        assertEquals("Point", location.getString("type"));

        assertEquals(
                List.of(88.2636, 22.5958),
                location.getList("coordinates", Double.class)
        );
    }

    private PropertySessionActivityService activityService() {
        return new PropertySessionActivityService(
                writer,
                mongoTemplate
        );
    }

    private long activityCount() {
        return mongoTemplate.getCollection(
                "property_session_activity_logs"
        ).countDocuments(
                eq("propertyId", propertyId.toHexString())
        );
    }

    @Test
    void sessionTransitionAndPendingEventAreCommittedTogether() {

        insertProperty(0L);

        Property updated = activityService().stageTransition(
                readProperty(),
                false,
                "integration-landlord"
        );

        assertFalse(updated.isSessionLive());

        Property persisted = readProperty();

        assertFalse(persisted.isSessionLive());
        assertNotNull(persisted.getPendingSessionEvent());
        assertNotNull(persisted.getLiveSessionEndedAt());

        PropertySessionEvent event =
                persisted.getPendingSessionEvent();

        assertTrue(event.previousState());
        assertFalse(event.newState());

        assertEquals(
                persisted.getLiveSessionEndedAt(),
                event.occurredAt()
        );

        assertEquals(
                propertyId.toHexString(),
                event.propertyId()
        );

        assertEquals(1L, event.transitionRevision());

        assertEquals(0L, activityCount());

        Property synchronizedProperty =
                activityService().flushPending(persisted);

        assertNull(
                synchronizedProperty.getPendingSessionEvent()
        );

        assertEquals(1L, activityCount());
        assertFalse(readProperty().isSessionLive());

        // An identical state request creates no transition.
        Property unchanged =
                activityService().stageTransition(
                        readProperty(),
                        false,
                        "integration-landlord"
                );

        assertNull(unchanged.getPendingSessionEvent());
        assertEquals(1L, activityCount());
    }

    @Test
    void sessionStartAndEndShareTheSameSessionIdentifier() {

        insertProperty(0L);

        // Establish the initial OFF state.
        writer.update(
                readProperty(),
                new Update().set("liveSession", false)
        );

        PropertySessionActivityService activity =
                activityService();

        Property started = activity.stageTransition(
                readProperty(),
                true,
                "integration-landlord"
        );

        String sessionId = started.getLiveSessionId();

        PropertySessionEvent startEvent =
                started.getPendingSessionEvent();

        assertNotNull(sessionId);
        assertTrue(startEvent.newState());
        assertFalse(startEvent.previousState());
        assertEquals(sessionId, startEvent.sessionId());
        assertNotNull(started.getLiveSessionStartedAt());
        assertNull(started.getLiveSessionEndedAt());

        activity.flushPending(started);

        Property ended = activity.stageTransition(
                readProperty(),
                false,
                "integration-landlord"
        );

        PropertySessionEvent endEvent =
                ended.getPendingSessionEvent();

        assertFalse(endEvent.newState());
        assertTrue(endEvent.previousState());
        assertEquals(sessionId, endEvent.sessionId());

        assertFalse(
                endEvent.occurredAt().isBefore(
                        startEvent.occurredAt()
                )
        );

        assertTrue(
                endEvent.transitionRevision()
                        > startEvent.transitionRevision()
        );

        activity.flushPending(ended);

        assertEquals(2L, activityCount());
        assertFalse(readProperty().isSessionLive());
    }

    @Test
    void failedActivityInsertLeavesEventRecoverable() {

        insertProperty(0L);

        Property staged = activityService().stageTransition(
                readProperty(),
                false,
                "integration-landlord"
        );

        MongoTemplate unavailableActivityStorage =
                org.mockito.Mockito.mock(MongoTemplate.class);

        org.mockito.Mockito.when(
                unavailableActivityStorage.insert(
                        org.mockito.ArgumentMatchers.any(
                                PropertySessionEvent.class
                        )
                )
        ).thenThrow(
                new DataAccessResourceFailureException(
                        "Simulated activity storage failure"
                )
        );

        PropertySessionActivityService failingService =
                new PropertySessionActivityService(
                        writer,
                        unavailableActivityStorage
                );

        assertThrows(
                DataAccessResourceFailureException.class,
                () -> failingService.flushPending(staged)
        );

        Property persisted = readProperty();

        assertFalse(persisted.isSessionLive());
        assertNotNull(persisted.getPendingSessionEvent());
        assertEquals(0L, activityCount());

        // A new service instance recovers the stored event.
        activityService().flushPending(persisted);

        assertNull(
                readProperty().getPendingSessionEvent()
        );

        assertEquals(1L, activityCount());
    }

    @Test
    void alreadyInsertedEventIsNotDuplicatedDuringRecovery() {

        insertProperty(0L);

        Property staged = activityService().stageTransition(
                readProperty(),
                false,
                "integration-landlord"
        );

        PropertySessionEvent event =
                staged.getPendingSessionEvent();

        // Simulate interruption after permanent insertion
        // but before pending-event cleanup.
        mongoTemplate.insert(event);

        assertEquals(1L, activityCount());

        assertNotNull(
                readProperty().getPendingSessionEvent()
        );

        activityService().flushPending(readProperty());

        assertEquals(1L, activityCount());

        assertNull(
                readProperty().getPendingSessionEvent()
        );
    }

    @Test
    void staleSessionTransitionCannotOverwritePendingEvent() {

        insertProperty(0L);

        Property firstSnapshot = readProperty();
        Property staleSnapshot = readProperty();

        Property first = activityService().stageTransition(
                firstSnapshot,
                false,
                "integration-landlord"
        );

        String operationId =
                first.getPendingSessionEvent().operationId();

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> activityService().stageTransition(
                        staleSnapshot,
                        false,
                        "integration-landlord"
                )
        );

        assertEquals(
                HttpStatus.CONFLICT,
                error.getStatusCode()
        );

        assertEquals(
                operationId,
                readProperty()
                        .getPendingSessionEvent()
                        .operationId()
        );

        activityService().flushPending(readProperty());

        assertEquals(1L, activityCount());
    }

    @Test
    void anotherLandlordCannotStageSessionTransition() {

        insertProperty(0L);

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> activityService().stageTransition(
                        readProperty(),
                        false,
                        "different-landlord"
                )
        );

        assertEquals(
                HttpStatus.NOT_FOUND,
                error.getStatusCode()
        );

        assertTrue(readProperty().isSessionLive());

        assertNull(
                readProperty().getPendingSessionEvent()
        );

        assertEquals(0L, activityCount());
    }

    @Test
    void legacySessionDoesNotInventHistoricalStartTime() {

        insertProperty(null);

        collection.updateOne(
                eq("_id", propertyId),
                new Document(
                        "$unset",
                        new Document("liveSession", "")
                )
        );

        Property legacy = readProperty();

        assertNull(legacy.getLiveSession());
        assertNull(legacy.getLiveSessionStartedAt());
        assertTrue(legacy.isSessionLive());

        Property stopped =
                activityService().stageTransition(
                        legacy,
                        false,
                        "integration-landlord"
                );

        assertNull(stopped.getLiveSessionStartedAt());
        assertNotNull(stopped.getLiveSessionEndedAt());

        assertNull(
                stopped.getPendingSessionEvent().sessionId()
        );

        activityService().flushPending(stopped);

        assertEquals(1L, activityCount());
    }

    @Test
    void recoveryWorkerFindsAndDeliversPendingEvent() {

        insertProperty(0L);

        activityService().stageTransition(
                readProperty(),
                false,
                "integration-landlord"
        );

        assertNotNull(
                readProperty().getPendingSessionEvent()
        );

        assertEquals(0L, activityCount());

        PropertySessionRecoveryService recovery =
                new PropertySessionRecoveryService(
                        mongoTemplate,
                        activityService()
                );

        recovery.recoverPendingEvents();

        Property persisted = readProperty();

        assertFalse(persisted.isSessionLive());

        assertNull(
                persisted.getPendingSessionEvent()
        );

        assertEquals(1L, activityCount());

        // Repeated scans must not create extra activity records.
        recovery.recoverPendingEvents();

        assertEquals(1L, activityCount());
    }

    @Test
    void recoveryWorkerHandlesPreviouslyDeliveredEvent() {

        insertProperty(0L);

        Property staged = activityService().stageTransition(
                readProperty(),
                false,
                "integration-landlord"
        );

        mongoTemplate.insert(
                staged.getPendingSessionEvent()
        );

        assertEquals(1L, activityCount());

        PropertySessionRecoveryService recovery =
                new PropertySessionRecoveryService(
                        mongoTemplate,
                        activityService()
                );

        recovery.recoverPendingEvents();

        assertNull(
                readProperty().getPendingSessionEvent()
        );

        assertEquals(1L, activityCount());
        assertFalse(readProperty().isSessionLive());
    }

    @Test
    void offlineTransitionPreservesUndeliveredOnEvent() {

        insertProperty(0L);

        writer.update(
                readProperty(),
                new Update().set("liveSession", false)
        );

        PropertySessionActivityService activity =
                activityService();

        Property started = activity.stageTransition(
                readProperty(),
                true,
                "integration-landlord"
        );

        PropertySessionEvent onEvent =
                started.getPendingSessionEvent();

        assertNotNull(onEvent);
        assertTrue(onEvent.newState());

        // The ON event has not yet been permanently delivered.
        Property stopped = activity.stageTransition(
                readProperty(),
                false,
                "integration-landlord"
        );

        assertFalse(stopped.isSessionLive());

        Property persisted = readProperty();

        assertFalse(persisted.isSessionLive());
        assertEquals(onEvent, persisted.getPendingSessionEvent());

        PropertySessionEvent offEvent =
                persisted.getPendingSessionEndEvent();

        assertNotNull(offEvent);
        assertFalse(offEvent.newState());
        assertTrue(offEvent.previousState());

        assertEquals(
                onEvent.sessionId(),
                offEvent.sessionId()
        );

        assertTrue(
                offEvent.transitionRevision()
                        > onEvent.transitionRevision()
        );

        assertEquals(0L, activityCount());

        // Deliver the original ON event.
        Property promoted =
                activity.flushPending(persisted);

        assertEquals(1L, activityCount());

        assertEquals(
                offEvent,
                promoted.getPendingSessionEvent()
        );

        assertNull(promoted.getPendingSessionEndEvent());

        // Deliver the promoted OFF event.
        activity.flushPending(promoted);

        assertEquals(2L, activityCount());

        Property completed = readProperty();

        assertFalse(completed.isSessionLive());
        assertNull(completed.getPendingSessionEvent());
        assertNull(completed.getPendingSessionEndEvent());
    }

    @Test
    void activationIsBlockedUntilOutstandingEventsAreDelivered() {

        insertProperty(0L);

        writer.update(
                readProperty(),
                new Update().set("liveSession", false)
        );

        PropertySessionActivityService activity =
                activityService();

        activity.stageTransition(
                readProperty(),
                true,
                "integration-landlord"
        );

        activity.stageTransition(
                readProperty(),
                false,
                "integration-landlord"
        );

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> activity.stageTransition(
                        readProperty(),
                        true,
                        "integration-landlord"
                )
        );

        assertEquals(
                HttpStatus.CONFLICT,
                error.getStatusCode()
        );

        assertFalse(readProperty().isSessionLive());

        activity.flushPending(readProperty());

        ResponseStatusException secondError = assertThrows(
                ResponseStatusException.class,
                () -> activity.stageTransition(
                        readProperty(),
                        true,
                        "integration-landlord"
                )
        );

        assertEquals(
                HttpStatus.CONFLICT,
                secondError.getStatusCode()
        );

        activity.flushPending(readProperty());

        Property activated = activity.stageTransition(
                readProperty(),
                true,
                "integration-landlord"
        );

        assertTrue(activated.isSessionLive());

        activity.flushPending(activated);

        assertEquals(3L, activityCount());
    }

    @Test
    void repeatedOfflineRequestDoesNotCreateDuplicateEvents() {

        insertProperty(0L);

        PropertySessionActivityService activity =
                activityService();

        Property stopped = activity.stageTransition(
                readProperty(),
                false,
                "integration-landlord"
        );

        Long revision = stopped.getWriteRevision();

        PropertySessionEvent original =
                stopped.getPendingSessionEvent();

        Property repeated = activity.stageTransition(
                readProperty(),
                false,
                "integration-landlord"
        );

        assertFalse(repeated.isSessionLive());

        assertEquals(
                revision,
                repeated.getWriteRevision()
        );

        assertEquals(
                original,
                repeated.getPendingSessionEvent()
        );

        assertNull(
                repeated.getPendingSessionEndEvent()
        );

        activity.flushPending(readProperty());

        assertEquals(1L, activityCount());
    }

    @Test
    void staleRecoveryCannotDiscardNewOfflineEvent() {

        insertProperty(0L);

        writer.update(
                readProperty(),
                new Update().set("liveSession", false)
        );

        PropertySessionActivityService activity =
                activityService();

        Property staleRecoverySnapshot =
                activity.stageTransition(
                        readProperty(),
                        true,
                        "integration-landlord"
                );

        activity.stageTransition(
                readProperty(),
                false,
                "integration-landlord"
        );

        // A recovery worker holding an earlier revision
        // must not clear the newer OFF event.
        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> activity.flushPending(
                        staleRecoverySnapshot
                )
        );

        assertEquals(
                HttpStatus.CONFLICT,
                error.getStatusCode()
        );

        Property persisted = readProperty();

        assertFalse(persisted.isSessionLive());

        assertNotNull(
                persisted.getPendingSessionEvent()
        );

        assertNotNull(
                persisted.getPendingSessionEndEvent()
        );

        // The ON event may already have reached permanent
        // storage, but both pending slots remain recoverable.
        assertEquals(1L, activityCount());

        PropertySessionRecoveryService recovery =
                new PropertySessionRecoveryService(
                        mongoTemplate,
                        activity
                );

        recovery.recoverPendingEvents();

        assertEquals(1L, activityCount());

        assertNotNull(
                readProperty().getPendingSessionEvent()
        );

        recovery.recoverPendingEvents();

        assertEquals(2L, activityCount());

        assertNull(
                readProperty().getPendingSessionEvent()
        );

        assertNull(
                readProperty().getPendingSessionEndEvent()
        );

        assertFalse(readProperty().isSessionLive());
    }

    private LocationChangeRequest proposedLocation() {

        LocationChangeRequest request =
                new LocationChangeRequest(
                        propertyId.toHexString(),
                        "integration-landlord",
                        "New approved address",
                        "Howrah",
                        "West Bengal",
                        "711101",
                        22.5958,
                        88.2636,
                        "Property location correction"
                );

        request.setId(
                java.util.UUID.randomUUID().toString()
        );

        return request;
    }

    private PropertyLocationReservationService reservationService() {

        return new PropertyLocationReservationService(
                writer,
                org.mockito.Mockito.mock(
                        LocationChangeRequestRepository.class
                )
        );
    }

    @Test
    void locationReservationPreventsConcurrentActivation() {

        insertProperty(0L);

        writer.update(
                readProperty(),
                new Update().set("liveSession", false)
        );

        Property locationSnapshot = readProperty();
        Property activationSnapshot = readProperty();

        LocationChangeRequest request = proposedLocation();

        reservationService().reserve(
                locationSnapshot,
                request
        );

        ResponseStatusException staleError = assertThrows(
                ResponseStatusException.class,
                () -> activityService().stageTransition(
                        activationSnapshot,
                        true,
                        "integration-landlord"
                )
        );

        assertEquals(
                HttpStatus.CONFLICT,
                staleError.getStatusCode()
        );

        Property persisted = readProperty();

        assertFalse(persisted.isSessionLive());

        assertEquals(
                request.getId(),
                persisted.getPendingLocationReservation().getId()
        );

        // Even a fresh activation attempt must be rejected.
        ResponseStatusException freshError = assertThrows(
                ResponseStatusException.class,
                () -> activityService().stageTransition(
                        persisted,
                        true,
                        "integration-landlord"
                )
        );

        assertEquals(
                HttpStatus.CONFLICT,
                freshError.getStatusCode()
        );
    }

    @Test
    void successfulActivationPreventsConcurrentLocationReservation() {

        insertProperty(0L);

        writer.update(
                readProperty(),
                new Update().set("liveSession", false)
        );

        Property locationSnapshot = readProperty();

        activityService().stageTransition(
                readProperty(),
                true,
                "integration-landlord"
        );

        ResponseStatusException staleError = assertThrows(
                ResponseStatusException.class,
                () -> reservationService().reserve(
                        locationSnapshot,
                        proposedLocation()
                )
        );

        assertEquals(
                HttpStatus.CONFLICT,
                staleError.getStatusCode()
        );

        assertTrue(readProperty().isSessionLive());

        assertNull(
                readProperty().getPendingLocationReservation()
        );

        ResponseStatusException liveError = assertThrows(
                ResponseStatusException.class,
                () -> reservationService().reserve(
                        readProperty(),
                        proposedLocation()
                )
        );

        assertEquals(
                HttpStatus.CONFLICT,
                liveError.getStatusCode()
        );
    }

    @Test
    void locationReservationDoesNotModifyApprovedCoordinates() {

        insertProperty(0L);

        writer.update(
                readProperty(),
                new Update().set("liveSession", false)
        );

        LocationChangeRequest request = proposedLocation();

        reservationService().reserve(
                readProperty(),
                request
        );

        Property persisted = readProperty();

        assertEquals(22.5726, persisted.getLatitude());
        assertEquals(88.3639, persisted.getLongitude());

        assertEquals(
                PropertyVerificationStatus.VERIFIED,
                persisted.getVerificationStatus()
        );

        assertTrue(persisted.isLocationVerified());
        assertTrue(persisted.isLocationLocked());

        assertEquals(
                request.getId(),
                persisted.getPendingLocationReservation().getId()
        );

        assertEquals(
                22.5958,
                persisted.getPendingLocationReservation().getLatitude()
        );

        assertEquals(
                88.2636,
                persisted.getPendingLocationReservation().getLongitude()
        );
    }

    @Test
    void secondLocationReservationCannotReplaceFirstReservation() {

        insertProperty(0L);

        writer.update(
                readProperty(),
                new Update().set("liveSession", false)
        );

        LocationChangeRequest first = proposedLocation();

        reservationService().reserve(
                readProperty(),
                first
        );

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> reservationService().reserve(
                        readProperty(),
                        proposedLocation()
                )
        );

        assertEquals(
                HttpStatus.CONFLICT,
                error.getStatusCode()
        );

        assertEquals(
                first.getId(),
                readProperty().getPendingLocationReservation().getId()
        );
    }

    private PropertyLocationReviewService realReviewService() {

        MongoRepositoryFactory factory =
                new MongoRepositoryFactory(mongoTemplate);

        return new PropertyLocationReviewService(
                factory.getRepository(PropertyRepository.class),
                factory.getRepository(
                        LocationChangeRequestRepository.class
                ),
                writer,
                new AdminAuditLogService(
                        factory.getRepository(
                                AdminAuditLogRepository.class
                        )
                ),
                mongoTemplate
        );
    }

    private LocationChangeRequest prepareLocationReview() {

        insertProperty(0L);

        writer.update(
                readProperty(),
                new Update().set("liveSession", false)
        );

        LocationChangeRequest request = proposedLocation();

        reservationService().reserve(
                readProperty(),
                request
        );

        mongoTemplate.insert(request);

        return request;
    }

    private LocationChangeRequest readLocationRequest(
            String requestId) {

        LocationChangeRequest request =
                mongoTemplate.findById(
                        requestId,
                        LocationChangeRequest.class
                );

        assertNotNull(request);

        return request;
    }

    private long completedLocationAuditCount() {

        return mongoTemplate.count(
                new Query(
                        Criteria.where("propertyId")
                                .is(propertyId.toHexString())
                                .and("outcome").is("COMPLETED")
                ),
                AdminAuditLog.class
        );
    }

    @Test
    void approvedLocationReviewIsDurableAndReleasesReservation() {

        LocationChangeRequest request =
                prepareLocationReview();

        LocationChangeRequest approved =
                realReviewService().review(
                        request.getId(),
                        "admin-1",
                        true,
                        null
                );

        assertEquals(
                LocationChangeRequestStatus.APPROVED,
                approved.getStatus()
        );

        Property persisted = readProperty();

        assertEquals(22.5958, persisted.getLatitude());
        assertEquals(88.2636, persisted.getLongitude());

        assertEquals(
                PropertyVerificationStatus.PENDING,
                persisted.getVerificationStatus()
        );

        assertFalse(persisted.isLocationVerified());
        assertTrue(persisted.isLocationLocked());
        assertFalse(persisted.isSessionLive());

        assertNull(
                persisted.getPendingLocationReservation()
        );

        assertNull(
                persisted.getPendingLocationDecision()
        );

        assertEquals(1L, completedLocationAuditCount());
    }

    @Test
    void rejectedLocationReviewPreservesOriginalCoordinates() {

        LocationChangeRequest request =
                prepareLocationReview();

        LocationChangeRequest rejected =
                realReviewService().review(
                        request.getId(),
                        "admin-1",
                        false,
                        "Insufficient location evidence"
                );

        assertEquals(
                LocationChangeRequestStatus.REJECTED,
                rejected.getStatus()
        );

        Property persisted = readProperty();

        assertEquals(22.5726, persisted.getLatitude());
        assertEquals(88.3639, persisted.getLongitude());

        assertEquals(
                PropertyVerificationStatus.VERIFIED,
                persisted.getVerificationStatus()
        );

        assertFalse(persisted.isSessionLive());

        assertNull(
                persisted.getPendingLocationReservation()
        );

        assertNull(
                persisted.getPendingLocationDecision()
        );

        assertEquals(1L, completedLocationAuditCount());
    }

    @Test
    void competingLocationReviewCannotReplaceCommittedDecision() {

        LocationChangeRequest request =
                prepareLocationReview();

        Property firstSnapshot = readProperty();
        Property staleSnapshot = readProperty();

        PropertyLocationReviewService review =
                realReviewService();

        Property committed = review.claimDecision(
                firstSnapshot,
                request,
                "admin-1",
                true,
                null
        );

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> review.claimDecision(
                        staleSnapshot,
                        request,
                        "admin-2",
                        false,
                        "Conflicting administrative decision"
                )
        );

        assertEquals(
                HttpStatus.CONFLICT,
                error.getStatusCode()
        );

        assertEquals(
                LocationChangeRequestStatus.APPROVED,
                readProperty()
                        .getPendingLocationDecision()
                        .outcome()
        );

        review.finalizeDecision(committed);

        assertEquals(
                LocationChangeRequestStatus.APPROVED,
                readLocationRequest(request.getId()).getStatus()
        );

        assertEquals(1L, completedLocationAuditCount());
    }

    @Test
    void interruptedLocationReviewRecoversWithoutDuplicateAudit() {

        LocationChangeRequest request =
                prepareLocationReview();

        PropertyLocationReviewService review =
                realReviewService();

        Property committed = review.claimDecision(
                readProperty(),
                request,
                "admin-1",
                true,
                null
        );

        // The decision and coordinates are committed,
        // but request finalization has not yet occurred.
        assertEquals(
                LocationChangeRequestStatus.PENDING,
                readLocationRequest(request.getId()).getStatus()
        );

        assertNotNull(
                readProperty().getPendingLocationDecision()
        );

        realReviewService().recoverPendingReviews();

        assertEquals(
                LocationChangeRequestStatus.APPROVED,
                readLocationRequest(request.getId()).getStatus()
        );

        assertEquals(1L, completedLocationAuditCount());

        assertNull(
                readProperty().getPendingLocationReservation()
        );

        // Simulate a delayed recovery worker that retained
        // the previously committed property snapshot.
        review.finalizeDecision(committed);

        assertEquals(1L, completedLocationAuditCount());

        assertNull(
                readProperty().getPendingLocationDecision()
        );
    }

    @Test
    void recoveryPublishesPreviouslyReservedLocationRequest() {

        insertProperty(0L);

        writer.update(
                readProperty(),
                new Update().set("liveSession", false)
        );

        LocationChangeRequest request = proposedLocation();

        reservationService().reserve(
                readProperty(),
                request
        );

        assertNull(
                mongoTemplate.findById(
                        request.getId(),
                        LocationChangeRequest.class
                )
        );

        realReviewService().recoverPendingReviews();

        assertEquals(
                LocationChangeRequestStatus.PENDING,
                readLocationRequest(request.getId()).getStatus()
        );

        // Publication alone must not release the reservation.
        assertNotNull(
                readProperty().getPendingLocationReservation()
        );

        assertFalse(readProperty().isSessionLive());

        assertEquals(0L, completedLocationAuditCount());
    }

    private PropertyService publicPropertyService() {

        // The index is created only in the isolated test database.
        collection.createIndex(
                new Document("location", "2dsphere")
        );

        MongoRepositoryFactory factory =
                new MongoRepositoryFactory(mongoTemplate);

        PropertyService service = new PropertyService(
                factory.getRepository(PropertyRepository.class),
                org.mockito.Mockito.mock(
                        LandlordProfileRepository.class
                ),
                org.mockito.Mockito.mock(
                        UserRepository.class
                ),
                mongoTemplate
        );

        ReflectionTestUtils.setField(
                service,
                "sessionApiEnabled",
                true
        );

        return service;
    }

    private void assertPubliclyHidden(PropertyService service) {

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> service.getPublicPropertyById(
                        propertyId.toHexString()
                )
        );

        assertEquals(
                HttpStatus.NOT_FOUND,
                error.getStatusCode()
        );

        assertTrue(
                service.findNearbyProperties(
                        22.5726,
                        88.3639,
                        5,
                        false,
                        false
                ).isEmpty()
        );
    }

    private void assertPubliclyVisible(PropertyService service) {

        assertNotNull(
                service.getPublicPropertyById(
                        propertyId.toHexString()
                )
        );

        assertEquals(
                1,
                service.findNearbyProperties(
                        22.5726,
                        88.3639,
                        5,
                        false,
                        false
                ).size()
        );
    }

    @Test
    void offlinePropertyDisappearsFromBothPublicEndpoints() {

        insertProperty(0L);

        PropertyService service =
                publicPropertyService();

        assertPubliclyVisible(service);

        PropertySessionActivityService activity =
                activityService();

        Property stopped = activity.stageTransition(
                readProperty(),
                false,
                "integration-landlord"
        );

        // Visibility changes immediately after the
        // property write, not after activity delivery.
        assertPubliclyHidden(service);

        assertNotNull(stopped.getPendingSessionEvent());

        activity.flushPending(stopped);

        assertPubliclyHidden(service);

        Property started = activity.stageTransition(
                readProperty(),
                true,
                "integration-landlord"
        );

        assertTrue(started.isSessionLive());

        assertPubliclyVisible(service);

        activity.flushPending(started);
    }

    @Test
    void suspensionAndRestorationCannotOverrideOfflineState() {

        insertProperty(0L);

        PropertyService service =
                publicPropertyService();

        assertPubliclyVisible(service);

        writer.update(
                readProperty(),
                new Update().set("adminSuspended", true)
        );

        assertPubliclyHidden(service);

        writer.update(
                readProperty(),
                new Update().set("liveSession", false)
        );

        writer.update(
                readProperty(),
                new Update().set("adminSuspended", false)
        );

        // Admin restoration must not make an OFF
        // property publicly accessible.
        assertPubliclyHidden(service);

        assertFalse(readProperty().isSessionLive());
        assertFalse(readProperty().isAdminSuspended());
    }

    @Test
    void unresolvedLocationReviewPreventsPublicVisibility() {

        insertProperty(0L);

        PropertyService service =
                publicPropertyService();

        // Deliberately simulate inconsistent stored state
        // to verify defence-in-depth visibility restrictions.
        writer.update(
                readProperty(),
                new Update().set(
                        "pendingLocationReservation",
                        proposedLocation()
                )
        );

        assertPubliclyHidden(service);

        writer.update(
                readProperty(),
                new Update()
                        .unset("pendingLocationReservation")
                        .set(
                                "verificationStatus",
                                PropertyVerificationStatus.PENDING
                        )
        );

        assertPubliclyHidden(service);
    }

    @Test
    void legacyMissingAndNullSessionFieldsRemainCompatible() {

        insertProperty(null);

        PropertyService service =
                publicPropertyService();

        writer.update(
                readProperty(),
                new Update().unset("liveSession")
        );

        assertNull(readProperty().getLiveSession());
        assertPubliclyVisible(service);

        writer.update(
                readProperty(),
                new Update().set("liveSession", null)
        );

        assertPubliclyVisible(service);

        writer.update(
                readProperty(),
                new Update().set("liveSession", false)
        );

        assertPubliclyHidden(service);
    }

    @Test
    void existingStayCategoryAndRadiusFiltersRemainIntact() {

        insertProperty(0L);

        PropertyService service =
                publicPropertyService();

        writer.update(
                readProperty(),
                new Update()
                        .set("hourlyStayAvailable", false)
                        .set("dailyStayAvailable", true)
        );

        assertPubliclyVisible(service);

        assertTrue(
                service.findNearbyProperties(
                        22.5726,
                        88.3639,
                        5,
                        true,
                        false
                ).isEmpty()
        );

        assertTrue(
                service.findNearbyProperties(
                        22.5726,
                        88.3639,
                        5,
                        false,
                        true
                ).isEmpty()
        );

        assertTrue(
                service.findNearbyProperties(
                        23.5726,
                        88.3639,
                        1,
                        false,
                        false
                ).isEmpty()
        );

        writer.update(
                readProperty(),
                new Update().set(
                        "hourlyStayAvailable",
                        true
                )
        );

        assertEquals(
                1,
                service.findNearbyProperties(
                        22.5726,
                        88.3639,
                        5,
                        true,
                        false
                ).size()
        );

        writer.update(
                readProperty(),
                new Update().set("liveSession", false)
        );

        assertTrue(
                service.findNearbyProperties(
                        22.5726,
                        88.3639,
                        5,
                        true,
                        false
                ).isEmpty()
        );
    }

    private PropertySessionHistoryService historyService() {

        MongoRepositoryFactory factory =
                new MongoRepositoryFactory(mongoTemplate);

        UserRepository users =
                org.mockito.Mockito.mock(UserRepository.class);

        User landlord = org.mockito.Mockito.mock(User.class);
        User admin = org.mockito.Mockito.mock(User.class);
        User tenant = org.mockito.Mockito.mock(User.class);

        org.mockito.Mockito.when(landlord.getRole())
                .thenReturn(UserRole.LANDLORD);

        org.mockito.Mockito.when(admin.getRole())
                .thenReturn(UserRole.ADMIN);

        org.mockito.Mockito.when(tenant.getRole())
                .thenReturn(UserRole.TENANT);

        org.mockito.Mockito.when(
                users.findById("integration-landlord")
        ).thenReturn(Optional.of(landlord));

        org.mockito.Mockito.when(
                users.findById("another-landlord")
        ).thenReturn(Optional.of(landlord));

        org.mockito.Mockito.when(
                users.findById("integration-admin")
        ).thenReturn(Optional.of(admin));

        org.mockito.Mockito.when(
                users.findById("integration-tenant")
        ).thenReturn(Optional.of(tenant));

        return new PropertySessionHistoryService(
                factory.getRepository(PropertyRepository.class),
                users,
                mongoTemplate
        );
    }

    @Test
    void ownerSessionHistoryReturnsNewestTransitionFirst() {

        insertProperty(0L);

        PropertySessionActivityService activity =
                activityService();

        Property stopped = activity.stageTransition(
                readProperty(),
                false,
                "integration-landlord"
        );

        activity.flushPending(stopped);

        Property started = activity.stageTransition(
                readProperty(),
                true,
                "integration-landlord"
        );

        activity.flushPending(started);

        PropertySessionHistoryService history =
                historyService();

        var first = history.getOwnerHistory(
                "integration-landlord",
                propertyId.toHexString(),
                0,
                1
        );

        assertEquals(2L, first.totalItems());
        assertEquals(2L, first.totalPages());
        assertEquals(1, first.items().size());

        assertTrue(
                first.items().getFirst().newState()
        );

        var second = history.getOwnerHistory(
                "integration-landlord",
                propertyId.toHexString(),
                1,
                1
        );

        assertEquals(1, second.items().size());

        assertFalse(
                second.items().getFirst().newState()
        );

        assertTrue(
                first.items().getFirst().transitionRevision()
                        > second.items().getFirst().transitionRevision()
        );

        var beyondLastPage = history.getOwnerHistory(
                "integration-landlord",
                propertyId.toHexString(),
                2,
                1
        );

        assertTrue(beyondLastPage.items().isEmpty());

        assertEquals(2L, beyondLastPage.totalItems());
    }

    @Test
    void adminMonitoringIncludesArchivedPropertiesAndHistory() {

        insertProperty(0L);

        Property stopped = activityService().stageTransition(
                readProperty(),
                false,
                "integration-landlord"
        );

        activityService().flushPending(stopped);

        writer.update(
                readProperty(),
                new Update()
                        .set("archived", true)
                        .set("adminSuspended", true)
        );

        PropertySessionHistoryService history =
                historyService();

        var catalogue = history.getAdminProperties(
                "integration-admin",
                0,
                20
        );

        var monitored = catalogue.items().stream()
                .filter(item ->
                        propertyId.toHexString().equals(
                                item.property().getId()
                        )
                )
                .findFirst()
                .orElseThrow();

        assertFalse(monitored.live());
        assertTrue(monitored.property().isArchived());
        assertTrue(monitored.property().isAdminSuspended());

        assertFalse(monitored.activityPending());
        assertFalse(monitored.locationReviewPending());

        var propertyHistory =
                history.getAdminPropertyHistory(
                        "integration-admin",
                        propertyId.toHexString(),
                        0,
                        20
                );

        assertEquals(1L, propertyHistory.totalItems());

        assertFalse(
                propertyHistory.items().getFirst().newState()
        );

        var global = history.getAdminActivity(
                "integration-admin",
                0,
                20
        );

        assertTrue(
                global.items().stream()
                        .anyMatch(event ->
                                propertyId.toHexString().equals(
                                        event.propertyId()
                                )
                        )
        );
    }

    @Test
    void sessionHistoryEnforcesDatabaseRoleAndPropertyOwnership() {

        insertProperty(0L);

        PropertySessionHistoryService history =
                historyService();

        ResponseStatusException ownershipError = assertThrows(
                ResponseStatusException.class,
                () -> history.getOwnerHistory(
                        "another-landlord",
                        propertyId.toHexString(),
                        0,
                        20
                )
        );

        assertEquals(
                HttpStatus.NOT_FOUND,
                ownershipError.getStatusCode()
        );

        ResponseStatusException adminError = assertThrows(
                ResponseStatusException.class,
                () -> history.getAdminProperties(
                        "integration-landlord",
                        0,
                        20
                )
        );

        assertEquals(
                HttpStatus.FORBIDDEN,
                adminError.getStatusCode()
        );

        ResponseStatusException tenantError = assertThrows(
                ResponseStatusException.class,
                () -> history.getOwnerHistory(
                        "integration-tenant",
                        propertyId.toHexString(),
                        0,
                        20
                )
        );

        assertEquals(
                HttpStatus.FORBIDDEN,
                tenantError.getStatusCode()
        );
    }

    @Test
    void monitoringRejectsUnsafePaginationLimits() {

        PropertySessionHistoryService history =
                historyService();

        int[][] invalid = {
                {-1, 20},
                {0, 0},
                {0, 101},
                {Integer.MAX_VALUE, 100},
                {1001, 100}
        };

        for (int[] values : invalid) {

            ResponseStatusException error = assertThrows(
                    ResponseStatusException.class,
                    () -> history.getAdminActivity(
                            "integration-admin",
                            values[0],
                            values[1]
                    )
            );

            assertEquals(
                    HttpStatus.BAD_REQUEST,
                    error.getStatusCode()
            );
        }
    }


    @Test
    void maintenanceModeKeepsOfflinePropertiesHidden() {

        insertProperty(0L);

        PropertyService service = publicPropertyService();

        ReflectionTestUtils.setField(
                service,
                "sessionApiEnabled",
                false
        );

        ReflectionTestUtils.setField(
                service,
                "sessionEnforcementEnabled",
                true
        );

        assertPubliclyVisible(service);

        writer.update(
                readProperty(),
                new Update().set("liveSession", false)
        );

        assertPubliclyHidden(service);

        writer.update(
                readProperty(),
                new Update()
                        .set("liveSession", true)
                        .set("adminSuspended", true)
        );

        assertPubliclyHidden(service);
    }


    @Test
    void offlinePropertyRemainsHiddenWithSessionApiDisabled() {

        insertProperty(0L);

        PropertyService service = publicPropertyService();

        ReflectionTestUtils.setField(
                service,
                "sessionApiEnabled",
                false
        );

        assertPubliclyVisible(service);

        writer.update(
                readProperty(),
                new Update().set("liveSession", false)
        );

        assertPubliclyHidden(service);

        assertFalse(readProperty().isSessionLive());

        writer.update(
                readProperty(),
                new Update().set("liveSession", true)
        );

        assertPubliclyVisible(service);
    }



    @Test
    void landlordSessionSynchronizesPublicAndAdminState() {

        insertProperty(0L);

        PropertyService publicService =
                publicPropertyService();

        PropertySessionActivityService activity =
                activityService();

        PropertySessionHistoryService history =
                historyService();

        assertPubliclyVisible(publicService);

        Property stopped = activity.stageTransition(
                readProperty(),
                false,
                "integration-landlord"
        );

        assertFalse(readProperty().isSessionLive());

        assertPubliclyHidden(publicService);

        var offline = history.getAdminProperties(
                "integration-admin",
                0,
                20
        ).items().stream()
                .filter(item ->
                        propertyId.toHexString().equals(
                                item.property().getId()
                        )
                )
                .findFirst()
                .orElseThrow();

        assertFalse(offline.live());

        assertEquals(
                PropertyVerificationStatus.VERIFIED,
                offline.property().getVerificationStatus()
        );

        activity.flushPending(stopped);

        Property started = activity.stageTransition(
                readProperty(),
                true,
                "integration-landlord"
        );

        assertTrue(readProperty().isSessionLive());

        assertPubliclyVisible(publicService);

        var online = history.getAdminProperties(
                "integration-admin",
                0,
                20
        ).items().stream()
                .filter(item ->
                        propertyId.toHexString().equals(
                                item.property().getId()
                        )
                )
                .findFirst()
                .orElseThrow();

        assertTrue(online.live());

        assertEquals(
                PropertyVerificationStatus.VERIFIED,
                online.property().getVerificationStatus()
        );

        activity.flushPending(started);

        assertEquals(
                2L,
                history.getOwnerHistory(
                        "integration-landlord",
                        propertyId.toHexString(),
                        0,
                        20
                ).totalItems()
        );
    }



    @Test
    void sessionTogglePreservesApprovedPropertyLocation() {

        insertProperty(0L);

        Property original = readProperty();

        assertTrue(original.isLocationVerified());
        assertTrue(original.isLocationLocked());

        PropertySessionActivityService activity =
                activityService();

        Property stopped = activity.stageTransition(
                original,
                false,
                "integration-landlord"
        );

        assertFalse(stopped.isSessionLive());

        activity.flushPending(stopped);

        Property started = activity.stageTransition(
                readProperty(),
                true,
                "integration-landlord"
        );

        assertTrue(started.isSessionLive());

        activity.flushPending(started);

        for (Property property : new Property[]{
                stopped, started, readProperty()
        }) {

            assertEquals(
                    original.getVerificationStatus(),
                    property.getVerificationStatus()
            );

            assertEquals(
                    original.getLatitude(),
                    property.getLatitude()
            );

            assertEquals(
                    original.getLongitude(),
                    property.getLongitude()
            );

            assertEquals(
                    original.getLocation().getX(),
                    property.getLocation().getX()
            );

            assertEquals(
                    original.getLocation().getY(),
                    property.getLocation().getY()
            );

            assertEquals(
                    original.getAddress(),
                    property.getAddress()
            );

            assertEquals(
                    original.getReviewedAt(),
                    property.getReviewedAt()
            );

            assertEquals(
                    original.getReviewedBy(),
                    property.getReviewedBy()
            );

            assertTrue(property.isLocationVerified());
            assertTrue(property.isLocationLocked());
        }
    }



    private PropertyLiveSessionService rapidSessionService(
            PropertySessionActivityService activity) {

        var properties = org.mockito.Mockito.mock(
                com.onlyrooms.property.repository.PropertyRepository.class
        );

        var users = org.mockito.Mockito.mock(
                com.onlyrooms.user.repository.UserRepository.class
        );

        var profiles = org.mockito.Mockito.mock(
                com.onlyrooms.landlord.repository.LandlordProfileRepository.class
        );

        var locations = org.mockito.Mockito.mock(
                com.onlyrooms.property.repository.LocationChangeRequestRepository.class
        );

        var user = org.mockito.Mockito.mock(
                com.onlyrooms.user.entity.User.class
        );

        var profile = org.mockito.Mockito.mock(
                com.onlyrooms.landlord.entity.LandlordProfile.class
        );

        String owner = "integration-landlord";
        String id = readProperty().getId();

        org.mockito.Mockito.when(
                properties.findByIdAndLandlordId(id, owner)
        ).thenAnswer(invocation ->
                java.util.Optional.of(readProperty())
        );

        org.mockito.Mockito.when(users.findById(owner))
                .thenReturn(java.util.Optional.of(user));

        org.mockito.Mockito.when(user.getId())
                .thenReturn(owner);

        org.mockito.Mockito.when(user.getRole())
                .thenReturn(
                        com.onlyrooms.user.entity.UserRole.LANDLORD
                );

        org.mockito.Mockito.when(user.isEmailVerified())
                .thenReturn(true);

        org.mockito.Mockito.when(user.isPhoneVerified())
                .thenReturn(true);

        org.mockito.Mockito.when(profiles.findByUserId(owner))
                .thenReturn(java.util.Optional.of(profile));

        org.mockito.Mockito.when(profile.getVerificationStatus())
                .thenReturn(
                        com.onlyrooms.landlord.entity
                                .LandlordVerificationStatus.VERIFIED
                );

        return new PropertyLiveSessionService(
                properties,
                users,
                profiles,
                locations,
                activity
        );
    }

    @Test
    void rapidSessionTransitionsDrainOutstandingHistory() {

        insertProperty(0L);

        writer.update(
                readProperty(),
                new Update().set("liveSession", true)
        );

        var original = readProperty();

        var activity = activityService();

        var service = rapidSessionService(activity);

        String owner = "integration-landlord";
        String id = original.getId();

        assertFalse(
                service.changeSession(owner, id, false).live()
        );

        // No scheduled recovery or artificial delay.
        assertTrue(
                service.changeSession(owner, id, true).live()
        );

        assertFalse(
                service.changeSession(owner, id, false).live()
        );

        assertTrue(
                service.changeSession(owner, id, true).live()
        );

        for (int i = 0; i < 2; i++) {

            Property pending = readProperty();

            if (pending.getPendingSessionEvent() == null) {
                break;
            }

            activity.flushPending(pending);
        }

        Property finalState = readProperty();

        assertTrue(finalState.isSessionLive());

        assertNull(finalState.getPendingSessionEvent());
        assertNull(finalState.getPendingSessionEndEvent());

        assertEquals(
                original.getLatitude(),
                finalState.getLatitude()
        );

        assertEquals(
                original.getLongitude(),
                finalState.getLongitude()
        );

        assertEquals(
                original.getVerificationStatus(),
                finalState.getVerificationStatus()
        );

        assertEquals(
                4L,
                historyService().getOwnerHistory(
                        owner, id, 0, 20
                ).totalItems()
        );
    }

    @Test
    void failedActivityDeliveryRetainsRecoverableEvent() {

        insertProperty(0L);

        writer.update(
                readProperty(),
                new Update().set("liveSession", true)
        );

        var activity = activityService();

        String owner = "integration-landlord";
        String id = readProperty().getId();

        var service = rapidSessionService(activity);

        assertFalse(
                service.changeSession(owner, id, false).live()
        );

        var pending = readProperty().getPendingSessionEvent();

        assertNotNull(pending);

        var failingActivity =
                org.mockito.Mockito.spy(activity);

        org.mockito.Mockito.doThrow(
                new IllegalStateException("Simulated delivery failure")
        ).when(failingActivity)
                .flushPending(
                        org.mockito.ArgumentMatchers.any(Property.class)
                );

        var failingService =
                rapidSessionService(failingActivity);

        var error = assertThrows(
                ResponseStatusException.class,
                () -> failingService.changeSession(
                        owner, id, true
                )
        );

        assertEquals(
                HttpStatus.SERVICE_UNAVAILABLE,
                error.getStatusCode()
        );

        assertFalse(readProperty().isSessionLive());

        assertEquals(
                pending,
                readProperty().getPendingSessionEvent()
        );

        // Once delivery is available, activation succeeds.
        assertTrue(
                service.changeSession(owner, id, true).live()
        );

        activity.flushPending(readProperty());

        assertEquals(
                2L,
                historyService().getOwnerHistory(
                        owner, id, 0, 20
                ).totalItems()
        );
    }

}
