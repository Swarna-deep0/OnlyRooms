package com.onlyrooms.property.service;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

class PropertyDiscoveryPushTest {

    @Test
    void successfulMutationCanRefreshBeforeThePeriodicTimer() throws Exception {
        RecordingEmitter emitter = new RecordingEmitter(2);
        PropertyDiscoveryStreamService service = new PropertyDiscoveryStreamService(
                1, 30_000, 60_000, timeout -> emitter);
        try {
            assertTrue(service.subscribe().isPresent());
            String requestThread = Thread.currentThread().getName();
            service.refreshNow();

            assertTrue(emitter.expected.await(2, TimeUnit.SECONDS));
            assertEquals(2, emitter.sends.get());
            assertNotEquals(requestThread, emitter.threads.get(1));
            assertTrue(emitter.payloads.stream().allMatch(
                    payload -> payload.contains("event:refresh")
                            && payload.contains("refresh")
                            && !payload.contains("propertyId")
                            && !payload.contains("landlordId")));
        } finally {
            service.shutdown();
        }
    }

    @Test
    void slowSubscriberDoesNotBlockMutationOrOtherSubscriber() throws Exception {
        CountDownLatch blocked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        RecordingEmitter slow = new RecordingEmitter(2) {
            @Override
            public void send(SseEventBuilder builder) throws IOException {
                super.send(builder);
                if (sends.get() == 2) {
                    blocked.countDown();
                    try {
                        if (!release.await(3, TimeUnit.SECONDS)) {
                            throw new IOException("Test subscriber timed out");
                        }
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IOException(interrupted);
                    }
                }
            }
        };
        RecordingEmitter fast = new RecordingEmitter(2);
        AtomicInteger created = new AtomicInteger();
        PropertyDiscoveryStreamService service = new PropertyDiscoveryStreamService(
                2, 30_000, 60_000,
                timeout -> created.getAndIncrement() == 0 ? slow : fast);
        try {
            assertTrue(service.subscribe().isPresent());
            assertTrue(service.subscribe().isPresent());
            assertTrue(service.subscribe().isEmpty());

            service.refreshNow();
            assertTrue(blocked.await(2, TimeUnit.SECONDS));
            assertTrue(fast.expected.await(2, TimeUnit.SECONDS));
            // These calls return while the first subscriber remains blocked.
            for (int i = 0; i < 1_000; i++) {
                service.refreshNow();
            }
            assertEquals(1L, release.getCount());
        } finally {
            release.countDown();
            service.shutdown();
        }
    }

    @Test
    void initialSendFailureReleasesTheConnectionSlot() {
        AtomicInteger created = new AtomicInteger();
        RecordingEmitter healthy = new RecordingEmitter(1);
        PropertyDiscoveryStreamService service = new PropertyDiscoveryStreamService(
                1, 30_000, 60_000, timeout -> {
                    if (created.getAndIncrement() != 0) {
                        return healthy;
                    }
                    return new SseEmitter(timeout) {
                        @Override
                        public void send(SseEventBuilder builder) throws IOException {
                            throw new IOException("Disconnected");
                        }
                    };
                });
        try {
            assertTrue(service.subscribe().isEmpty());
            assertTrue(service.subscribe().isPresent());
            assertTrue(service.subscribe().isEmpty());
        } finally {
            service.shutdown();
        }
    }

    @Test
    void shutdownRejectsNewSubscriptionsAndMutationSignalsRemainSafe() {
        PropertyDiscoveryStreamService service = new PropertyDiscoveryStreamService(
                1, 30_000, 60_000);
        assertTrue(service.subscribe().isPresent());
        service.shutdown();
        assertTrue(service.subscribe().isEmpty());
        assertDoesNotThrow(service::refreshNow);
        assertDoesNotThrow(service::shutdown);
    }

    private static class RecordingEmitter extends SseEmitter {
        final CountDownLatch expected;
        final AtomicInteger sends = new AtomicInteger();
        final List<String> threads = new CopyOnWriteArrayList<>();
        final List<String> payloads = new CopyOnWriteArrayList<>();

        RecordingEmitter(int expectedSends) {
            super(60_000L);
            expected = new CountDownLatch(expectedSends);
        }

        @Override
        public void send(SseEventBuilder builder) throws IOException {
            StringBuilder payload = new StringBuilder();
            builder.build().forEach(item -> payload.append(item.getData()));
            payloads.add(payload.toString());
            threads.add(Thread.currentThread().getName());
            sends.incrementAndGet();
            expected.countDown();
        }
    }
}
