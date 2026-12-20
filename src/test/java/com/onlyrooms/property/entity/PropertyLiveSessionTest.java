package com.onlyrooms.property.entity;

import com.onlyrooms.property.dto.PropertyResponse;
import java.time.Instant;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PropertyLiveSessionTest {

    @Test
    void legacyPropertyPreservesEffectiveLiveSession() {
        Property property = new Property();

        assertNull(property.getLiveSession());
        assertTrue(property.isSessionLive());
    }

    @Test
    void explicitOfflineSessionIsNotLive() {
        Property property = new Property();

        property.setLiveSession(false);

        assertFalse(property.isSessionLive());
        assertEquals(Boolean.FALSE, property.getLiveSession());
    }

    @Test
    void explicitOnlineSessionIsLive() {
        Property property = new Property();

        property.setLiveSession(true);

        assertTrue(property.isSessionLive());
        assertEquals(Boolean.TRUE, property.getLiveSession());
    }

    @Test
    void administrativeSuspensionDoesNotChangeSessionPreference() {
        Property property = new Property();

        property.setLiveSession(true);
        property.setAdminSuspended(true);

        assertTrue(property.isSessionLive());
        assertTrue(property.isAdminSuspended());
    }

    @Test
    void sessionChangesDoNotRemoveApprovedLocationLock() {
        Property property = new Property();

        property.setLocationLocked(true);
        property.setLocationVerified(true);

        property.setLiveSession(true);
        property.setLiveSession(false);

        assertTrue(property.isLocationLocked());
        assertTrue(property.isLocationVerified());
    }

    @Test
    void sessionStateDoesNotChangePropertyVerification() {
        Property property = new Property();

        property.setVerificationStatus(
                PropertyVerificationStatus.PENDING);

        property.setLiveSession(true);

        assertEquals(
                PropertyVerificationStatus.PENDING,
                property.getVerificationStatus()
        );
    }

    @Test
    void propertyResponseExposesEffectiveOfflineState() {
        Property property = new Property();

        property.setLiveSession(false);

        PropertyResponse response =
                new PropertyResponse(property);

        assertFalse(response.isLiveSession());
    }

    @Test
    void propertyResponseExposesLegacyLiveState() {
        Property property = new Property();

        PropertyResponse response =
                new PropertyResponse(property);

        assertTrue(response.isLiveSession());
    }

    @Test
    void sessionTimestampsAreMappedToPropertyResponse() {
        Property property = new Property();

        Instant started =
                Instant.parse("2026-12-07T08:00:00Z");

        Instant ended =
                Instant.parse("2026-12-07T18:00:00Z");

        property.setLiveSession(false);
        property.setLiveSessionStartedAt(started);
        property.setLiveSessionEndedAt(ended);
        property.setLiveSessionUpdatedAt(ended);

        PropertyResponse response =
                new PropertyResponse(property);

        assertEquals(
                started,
                response.getLiveSessionStartedAt()
        );

        assertEquals(
                ended,
                response.getLiveSessionEndedAt()
        );

        assertEquals(
                ended,
                response.getLiveSessionUpdatedAt()
        );
    }
}
