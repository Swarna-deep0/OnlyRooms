package com.onlyrooms.property.service;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import static org.junit.jupiter.api.Assertions.*;

class PropertyDiscoveryHeartbeatTest {

    private static final class RecordingEmitter
            extends SseEmitter {

        private final BlockingQueue<String> events =
                new LinkedBlockingQueue<>();

        RecordingEmitter(long timeout) {
            super(timeout);
        }

        @Override
        public void send(SseEventBuilder builder) {

            String message = builder.build()
                    .stream()
                    .map(item -> String.valueOf(item.getData()))
                    .collect(Collectors.joining());

            events.add(message);
        }

        String nextEvent() throws InterruptedException {

            String event = events.poll(3, TimeUnit.SECONDS);

            assertNotNull(event, "Expected SSE message");

            return event;
        }
    }

    @Test
    void heartbeatDoesNotTriggerPropertyRefresh()
            throws InterruptedException {

        RecordingEmitter emitter =
                new RecordingEmitter(10000L);

        PropertyDiscoveryStreamService service =
                new PropertyDiscoveryStreamService(
                        1, 100L, 10000L,
                        timeout -> emitter
                );

        try {

            assertTrue(service.subscribe().isPresent());

            String initial = emitter.nextEvent();

            assertTrue(initial.contains("event:refresh"));

            String heartbeat = emitter.nextEvent();

            assertTrue(heartbeat.contains("heartbeat"));
            assertFalse(heartbeat.contains("event:"));
            assertFalse(heartbeat.contains("data:"));

        } finally {
            service.shutdown();
        }
    }

    @Test
    void persistedChangeSignalStillProducesRefreshEvent()
            throws InterruptedException {

        RecordingEmitter emitter =
                new RecordingEmitter(120000L);

        PropertyDiscoveryStreamService service =
                new PropertyDiscoveryStreamService(
                        1, 60000L, 120000L,
                        timeout -> emitter
                );

        try {

            assertTrue(service.subscribe().isPresent());

            assertTrue(
                    emitter.nextEvent().contains("event:refresh")
            );

            service.refreshNow();

            assertTrue(
                    emitter.nextEvent().contains("event:refresh")
            );

        } finally {
            service.shutdown();
        }
    }
}
