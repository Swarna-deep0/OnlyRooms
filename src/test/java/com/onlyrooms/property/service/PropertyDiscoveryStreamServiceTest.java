package com.onlyrooms.property.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PropertyDiscoveryStreamServiceTest {

    @Test
    void concurrentConnectionLimitIsEnforced() {

        PropertyDiscoveryStreamService service =
                new PropertyDiscoveryStreamService(
                        2, 5000L, 60000L
                );

        try {

            assertTrue(service.subscribe().isPresent());
            assertTrue(service.subscribe().isPresent());

            assertTrue(
                    service.subscribe().isEmpty(),
                    "Third connection must be rejected"
            );

        } finally {

            service.shutdown();
        }
    }

    @Test
    void shutdownPreventsNewSubscriptions() {

        PropertyDiscoveryStreamService service =
                new PropertyDiscoveryStreamService(
                        2, 5000L, 60000L
                );

        try {

            assertTrue(service.subscribe().isPresent());

            service.shutdown();

            assertTrue(service.subscribe().isEmpty());

        } finally {

            service.shutdown();
        }
    }

    @Test
    void invalidStreamConfigurationIsRejected() {

        assertThrows(
                IllegalArgumentException.class,
                () -> new PropertyDiscoveryStreamService(
                        0, 5000L, 60000L
                )
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> new PropertyDiscoveryStreamService(
                        2, 0L, 60000L
                )
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> new PropertyDiscoveryStreamService(
                        2, 5000L, 1000L
                )
        );
    }
}
