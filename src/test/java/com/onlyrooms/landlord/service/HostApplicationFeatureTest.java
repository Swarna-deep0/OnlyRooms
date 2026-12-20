package com.onlyrooms.landlord.service;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class HostApplicationFeatureTest {
    @Test
    void demoIsAvailableInDevelopmentAndExplicitlyIdentified() {
        var feature = new HostApplicationFeature(new MockEnvironment(), true);
        assertTrue(feature.capabilities().enabled());
        assertEquals("DEMO_MANUAL_REVIEW", feature.capabilities().mode());
        assertDoesNotThrow(feature::requireEnabled);
    }

    @Test
    void productionProfilesCannotEnableDemoVerification() {
        for (String profile : new String[]{"prod", "production"}) {
            MockEnvironment environment = new MockEnvironment();
            environment.setActiveProfiles(profile);
            var feature = new HostApplicationFeature(environment, true);
            assertFalse(feature.enabled());
            assertEquals(404, assertThrows(ResponseStatusException.class,
                    feature::requireEnabled).getStatusCode().value());
        }
    }

    @Test
    void developmentCanExplicitlyDisableTheDemoFeature() {
        assertFalse(new HostApplicationFeature(new MockEnvironment(), false).enabled());
    }
}
