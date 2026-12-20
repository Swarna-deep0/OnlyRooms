package com.onlyrooms.property.service;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongFunction;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Public invalidation channel. Events contain no property or account data;
 * clients fetch current data through their normal authorized REST endpoints.
 */
@Service
public class PropertyDiscoveryStreamService {

    private static final long DEFAULT_INTERVAL_MS = 20000L;
    private static final long DEFAULT_TIMEOUT_MS = 300000L;
    private static final int DEFAULT_MAX_CONNECTIONS = 64;
    private static final long COALESCE_MS = 40L;

    private final long intervalMs;
    private final long timeoutMs;
    private final Semaphore permits;
    private final LongFunction<SseEmitter> emitterFactory;
    private final ScheduledThreadPoolExecutor executor;
    private final ThreadPoolExecutor sendExecutor;
    private final Set<Client> clients = ConcurrentHashMap.newKeySet();
    private volatile boolean stopping;

    public PropertyDiscoveryStreamService() {
        this(DEFAULT_MAX_CONNECTIONS, DEFAULT_INTERVAL_MS,
                DEFAULT_TIMEOUT_MS);
    }

    // Retained for existing tests and callers.
    PropertyDiscoveryStreamService(
            int maxConnections, long intervalMs, long timeoutMs) {
        this(maxConnections, intervalMs, timeoutMs, SseEmitter::new);
    }

    PropertyDiscoveryStreamService(
            int maxConnections,
            long intervalMs,
            long timeoutMs,
            LongFunction<SseEmitter> emitterFactory) {

        if (maxConnections < 1 || intervalMs < 1 || timeoutMs <= intervalMs) {
            throw new IllegalArgumentException(
                    "Invalid discovery stream configuration");
        }

        this.intervalMs = intervalMs;
        this.timeoutMs = timeoutMs;
        this.permits = new Semaphore(maxConnections);
        this.emitterFactory = Objects.requireNonNull(emitterFactory);

        // This executor only schedules work; it never writes to a socket.
        this.executor = new ScheduledThreadPoolExecutor(
                1, Thread.ofPlatform().daemon(true)
                        .name("onlyrooms-discovery-scheduler-", 0).factory());
        executor.setRemoveOnCancelPolicy(true);
        executor.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
        executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);

        // At most one queued/running delivery per client. A disconnected,
        // slow client cannot create an unbounded queue of refresh events.
        this.sendExecutor = new ThreadPoolExecutor(
                4, 4, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(maxConnections),
                Thread.ofPlatform().daemon(true)
                        .name("onlyrooms-discovery-send-", 0).factory(),
                new ThreadPoolExecutor.AbortPolicy());
    }

    public synchronized Optional<SseEmitter> subscribe() {
        if (stopping || !permits.tryAcquire()) {
            return Optional.empty();
        }

        Client client;
        try {
            client = new Client(emitterFactory.apply(timeoutMs));
        } catch (RuntimeException exception) {
            permits.release();
            throw exception;
        }
        clients.add(client);
        client.emitter.onCompletion(client::close);
        client.emitter.onTimeout(() -> {
            client.close();
            client.emitter.complete();
        });
        client.emitter.onError(error -> client.close());

        try {
            // Before MVC attaches the response, this one initial event is
            // buffered by SseEmitter; subsequent events use sendExecutor.
            client.send(true);
            return client.start()
                    ? Optional.of(client.emitter) : Optional.empty();
        } catch (RuntimeException exception) {
            client.close();
            client.emitter.completeWithError(exception);
            throw exception;
        }
    }

    /**
     * Signal after a successful persisted change. This method performs no
     * network writes and coalesces bursts independently for each subscriber.
     * Periodic heartbeats maintain connections without triggering REST reads.
     */
    public void refreshNow() {
        if (!stopping) {
            clients.forEach(Client::requestSend);
        }
    }

    private final class Client {
        private final SseEmitter emitter;
        private final AtomicBoolean closed = new AtomicBoolean();
        private final AtomicBoolean dirty = new AtomicBoolean();
        private final AtomicBoolean queued = new AtomicBoolean();
        private volatile ScheduledFuture<?> task;
        private volatile ScheduledFuture<?> delivery;

        Client(SseEmitter emitter) {
            this.emitter = Objects.requireNonNull(emitter);
        }

        boolean start() {
            if (closed.get()) {
                return false;
            }
            try {
                task = executor.scheduleWithFixedDelay(
                        this::requestHeartbeat, intervalMs, intervalMs,
                        TimeUnit.MILLISECONDS);
            } catch (RejectedExecutionException shutdown) {
                close();
                return false;
            }
            if (closed.get()) {
                task.cancel(false);
                return false;
            }
            return true;
        }

        void requestSend() {
            if (closed.get() || stopping) {
                return;
            }
            dirty.set(true);
            enqueueDelivery();
        }

        void requestHeartbeat() {

            enqueueDelivery();
        }

        private void enqueueDelivery() {

            if (closed.get() || stopping) {
                return;
            }

            if (!queued.compareAndSet(false, true)) {
                return;
            }
            try {
                delivery = executor.schedule(
                        this::dispatch, COALESCE_MS, TimeUnit.MILLISECONDS);
                if (closed.get()) {
                    delivery.cancel(false);
                }
            } catch (RejectedExecutionException shutdown) {
                queued.set(false);
            }
        }

        void dispatch() {
            if (closed.get() || stopping) {
                queued.set(false);
                return;
            }
            try {
                sendExecutor.execute(this::deliver);
            } catch (RejectedExecutionException busyOrShutdown) {
                // Do not fail the property mutation or use its request
                // thread for I/O. The next periodic signal can retry.
                queued.set(false);
            }
        }

        void deliver() {
            try {
                boolean refresh = dirty.getAndSet(false);
                send(refresh);
            } finally {
                queued.set(false);
                // A mutation during an in-flight send needs one follow-up.
                if (dirty.get()) {
                    requestSend();
                }
            }
        }

        void send(boolean refresh) {
            if (closed.get()) {
                return;
            }
            try {
                if (refresh) {

                    emitter.send(SseEmitter.event()
                            .name("refresh")
                            .data("refresh")
                            .reconnectTime(5000L));

                } else {

                    emitter.send(SseEmitter.event()
                            .comment("heartbeat"));
                }
            } catch (IOException disconnected) {
                // Spring MVC/Servlet completes the I/O failure. Release
                // local resources without calling completeWithError here.
                close();
            } catch (IllegalStateException completed) {
                close();
            }
        }

        void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            ScheduledFuture<?> periodic = task;
            if (periodic != null) {
                periodic.cancel(false);
            }
            ScheduledFuture<?> pending = delivery;
            if (pending != null) {
                pending.cancel(false);
            }
            clients.remove(this);
            permits.release();
        }
    }

    @PreDestroy
    public synchronized void shutdown() {
        stopping = true;
        for (Client client : clients) {
            client.close();
            client.emitter.complete();
        }
        executor.shutdownNow();
        sendExecutor.shutdownNow();
    }
}
