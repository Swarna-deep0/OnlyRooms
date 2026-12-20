package com.onlyrooms.property.service;

import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertySessionEvent;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PropertySessionActivityService {

    private final PropertyAtomicWriter atomicWriter;
    private final MongoTemplate mongoTemplate;

    public PropertySessionActivityService(
            PropertyAtomicWriter atomicWriter,
            MongoTemplate mongoTemplate) {

        this.atomicWriter = atomicWriter;
        this.mongoTemplate = mongoTemplate;
    }

    /*
     * Internal persistence operation.
     *
     * The calling service must validate landlord authorization,
     * profile eligibility and location-request restrictions
     * before staging a transition.
     *
     * Not exposed directly through a REST controller.
     */
    Property stageTransition(
            Property snapshot,
            boolean live,
            String landlordId) {

        Objects.requireNonNull(snapshot, "Property is required");

        if (landlordId == null
                || landlordId.isBlank()
                || !landlordId.equals(snapshot.getLandlordId())) {

            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Property not found"
            );
        }

        if (snapshot.isArchived()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Archived properties cannot change session state"
            );
        }

        if (live && snapshot.getPendingLocationReservation() != null) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Location review must be resolved before going live"
            );
        }

        boolean previousState = snapshot.isSessionLive();

        // Repeating the current state is idempotent.
        if (previousState == live) {
            return snapshot;
        }

        PropertySessionEvent pending =
                snapshot.getPendingSessionEvent();

        PropertySessionEvent pendingEnd =
                snapshot.getPendingSessionEndEvent();

        if (pendingEnd != null) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Previous session activity is awaiting synchronization"
            );
        }

        boolean emergencyOffline = pending != null
                && !live
                && previousState
                && pending.newState()
                && Objects.equals(
                        pending.sessionId(),
                        snapshot.getLiveSessionId()
                )
                && Objects.equals(
                        pending.propertyId(),
                        snapshot.getId()
                )
                && Objects.equals(
                        pending.landlordId(),
                        landlordId
                );

        if (pending != null && !emergencyOffline) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Previous session activity is awaiting synchronization"
            );
        }

        Instant now = Instant.now()
                .truncatedTo(ChronoUnit.MILLIS);

        String sessionId = live
                ? UUID.randomUUID().toString()
                : snapshot.getLiveSessionId();

        long nextRevision =
                snapshot.getWriteRevision() == null
                        ? 1L
                        : Math.addExact(
                                snapshot.getWriteRevision(), 1L
                        );

        PropertySessionEvent event =
                new PropertySessionEvent(
                        UUID.randomUUID().toString(),
                        snapshot.getId(),
                        landlordId,
                        sessionId,
                        previousState,
                        live,
                        now,
                        nextRevision
                );

        Update changes = new Update()
                .set("liveSession", live)
                .set("liveSessionId", sessionId)
                .set("liveSessionUpdatedAt", now)
                .set("liveSessionUpdatedBy", landlordId)
                .set(
                        emergencyOffline
                                ? "pendingSessionEndEvent"
                                : "pendingSessionEvent",
                        event
                );

        if (live) {
            changes.set("liveSessionStartedAt", now);
            changes.unset("liveSessionEndedAt");
        } else {
            changes.set("liveSessionEndedAt", now);
        }

        // Session state and event are committed together.
        return atomicWriter.update(snapshot, changes);
    }

    /*
     * Append-only event delivery.
     *
     * The unique operation ID makes repeated delivery
     * safe following interruptions or concurrent retries.
     */
    Property flushPending(Property snapshot) {

        Objects.requireNonNull(snapshot, "Property is required");

        PropertySessionEvent event =
                snapshot.getPendingSessionEvent();

        if (event == null) {
            return snapshot;
        }

        if (!Objects.equals(
                    event.propertyId(), snapshot.getId())
                || !Objects.equals(
                    event.landlordId(), snapshot.getLandlordId())) {

            throw new IllegalStateException(
                    "Session event does not belong to this property"
            );
        }

        try {
            mongoTemplate.insert(event);

        } catch (DuplicateKeyException duplicate) {

            PropertySessionEvent existing =
                    mongoTemplate.findById(
                            event.operationId(),
                            PropertySessionEvent.class
                    );

            if (!event.equals(existing)) {
                throw new IllegalStateException(
                        "Conflicting session activity record",
                        duplicate
                );
            }

            // Identical event was already delivered.
        }

        // Clear only after the permanent record is confirmed.
        // A concurrent revision change leaves the event recoverable.
        PropertySessionEvent nextEvent =
                snapshot.getPendingSessionEndEvent();

        Update cleanup = new Update();

        if (nextEvent == null) {

            cleanup.unset("pendingSessionEvent");

        } else {

            if (!Objects.equals(
                        nextEvent.propertyId(),
                        snapshot.getId())
                    || !Objects.equals(
                        nextEvent.landlordId(),
                        snapshot.getLandlordId())
                    || !Objects.equals(
                        nextEvent.sessionId(),
                        event.sessionId())
                    || !event.newState()
                    || !nextEvent.previousState()
                    || nextEvent.newState()
                    || nextEvent.transitionRevision()
                        <= event.transitionRevision()) {

                throw new IllegalStateException(
                        "Invalid pending session activity sequence"
                );
            }

            // Promote the OFF event only after the ON event
            // has been confirmed in permanent storage.
            cleanup.set("pendingSessionEvent", nextEvent);
            cleanup.unset("pendingSessionEndEvent");
        }

        return atomicWriter.update(snapshot, cleanup);
    }
}
