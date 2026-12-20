(function (root, factory) {
    "use strict";
    const api = factory(root);
    if (typeof module === "object" && module.exports) {
        module.exports = api;
    } else {
        root.OnlyRoomsDiscoveryRefresh = api;
    }
})(typeof window === "undefined" ? globalThis : window, function (env) {
    "use strict";

    /**
     * Serialize refreshes without dropping a change received during a fetch.
     * Return false from a callback when its existing request is still busy.
     * stop() aborts the supplied signal and makes context.isCurrent() false.
     */
    const now = () =>
        env.performance?.now?.() ?? Date.now();

    function createCoalescedRefresh(callback, options = {}) {
        if (typeof callback !== "function") {
            throw new TypeError("A refresh callback is required");
        }
        const allowed = options.isAllowed || (() => true);
        const coalesceMs = options.coalesceMs ?? 25;
        const retryMs = options.retryMs ?? 100;
        const minIntervalMs = options.minIntervalMs ?? 0;

        let lastStartedAt = -Infinity;
        let timer = null;
        let dirty = false;
        let running = false;
        let stopped = false;
        let controller = null;

        function schedule(delay) {
            if (stopped || running || timer !== null) return;
            const wait = Math.max(
                delay,
                minIntervalMs - (now() - lastStartedAt)
            );

            timer = env.setTimeout(drain, wait);
        }

        async function drain() {
            timer = null;
            if (stopped || running || !dirty || !allowed()) return;
            dirty = false;
            running = true;

            lastStartedAt = now();
            controller = typeof env.AbortController === "function"
                ? new env.AbortController() : null;
            const active = controller;
            const context = {
                signal: active ? active.signal : undefined,
                isCurrent: () => !stopped && (!active || !active.signal.aborted)
            };
            let delay = coalesceMs;
            try {
                if (await callback(context) === false) {
                    dirty = true;
                    delay = retryMs;
                }
            } catch (error) {
                // A failed read waits for the next event/fallback rather than
                // creating a retry storm. Caller owns its visible error state.
                if (context.isCurrent() && typeof options.onError === "function") {
                    try { options.onError(error); } catch (_) { /* caller error */ }
                }
            } finally {
                running = false;
                controller = null;
                if (dirty && !stopped && allowed()) schedule(delay);
            }
        }

        return {
            request() {
                if (stopped) return;
                dirty = true;
                schedule(coalesceMs);
            },
            stop() {
                stopped = true;
                dirty = false;
                if (timer !== null) env.clearTimeout(timer);
                timer = null;
                if (controller) controller.abort();
            },
            isCurrent() { return !stopped; }
        };
    }

    const subscribers = new Set();
    let source = null;
    let channel = null;
    let interval = null;
    let listening = false;
    let suspended = false;
    let lastWakeAt = -Infinity;
    let reconnectAfter = 0;

    const FALLBACK_MS = 5000;
    const HEALTHY_FALLBACK_MS = 30000;
    const CLOSED_RECONNECT_MS = 15000;

    function visible() {
        return !suspended && (!env.document || !env.document.hidden);
    }

    function wake() {

        if (!visible() || subscribers.size === 0) {
            return;
        }

        lastWakeAt = now();

        for (const queue of subscribers) {
            queue.request();
        }
    }

    function closeSource() {
        if (source) source.close();

        source = null;
        reconnectAfter = 0;
        if (channel) channel.close();
        channel = null;
    }

    function openSource() {
        if (!visible() || subscribers.size === 0) return;
        // CLOSED connections may require explicit recreation.
        // CONNECTING connections retain native reconnection.

        if (source?.readyState === 2) {

            source.close();
            source = null;

            reconnectAfter =
                now() + CLOSED_RECONNECT_MS;
        }

        if (!source &&
            now() >= reconnectAfter &&
            typeof env.EventSource === "function") {
            try {
                // This public endpoint sends generic invalidations only.
                // Authentication stays in normal REST requests, never URLs.
                source = new env.EventSource("/api/public/discovery-events", {
                    withCredentials: false
                });
                const connection = source;

                connection.addEventListener("refresh", event => {

                    if (source !== connection ||
                        event.data !== "refresh") {

                        return;
                    }

                    wake();
                });

                // Connection health is determined by readyState,
                // not by the frequency of property changes.

            } catch (_) {

                source?.close();
                source = null;

                reconnectAfter =
                    now() + CLOSED_RECONNECT_MS;
            }
        }
        if (!channel && typeof env.BroadcastChannel === "function") {
            try {
                channel = new env.BroadcastChannel("onlyrooms-discovery-refresh");
                channel.addEventListener("message", event => {
                    if (event.data === "refresh") wake();
                });
            } catch (_) {
                channel = null;
            }
        }
    }

    function startTimer() {
        if (interval !== null) return;
        interval = env.setInterval(() => {
            if (!visible()) return;
            openSource();
            const connected =
                source?.readyState === 1;

            const reconciliationInterval = connected
                ? HEALTHY_FALLBACK_MS
                : FALLBACK_MS;

            if (now() - lastWakeAt >=
                    reconciliationInterval) {

                wake();
            }
        }, FALLBACK_MS);
    }

    function visibilityChanged() {
        if (!visible()) {
            closeSource();
            return;
        }
        openSource();
        wake();
    }

    function pageHidden() {
        suspended = true;
        closeSource();
        if (interval !== null) env.clearInterval(interval);
        interval = null;
    }

    function pageShown() {
        suspended = false;
        if (subscribers.size === 0) return;
        startTimer();
        openSource();
        wake();
    }

    function attach() {
        if (listening) return;
        listening = true;
        suspended = false;

        lastWakeAt = now();
        if (env.document) {
            env.document.addEventListener("visibilitychange", visibilityChanged);
        }
        if (typeof env.addEventListener === "function") {
            env.addEventListener("pagehide", pageHidden);
            env.addEventListener("pageshow", pageShown);
        }
        startTimer();
        openSource();
    }

    function detach() {
        closeSource();
        if (interval !== null) env.clearInterval(interval);
        interval = null;
        if (env.document) {
            env.document.removeEventListener("visibilitychange", visibilityChanged);
        }
        if (typeof env.removeEventListener === "function") {
            env.removeEventListener("pagehide", pageHidden);
            env.removeEventListener("pageshow", pageShown);
        }
        listening = false;
    }

    function subscribe(callback, options = {}) {
        const queue = createCoalescedRefresh(callback, {
            coalesceMs: 100,
            retryMs: 250,
            minIntervalMs: 500,
            ...options,
            isAllowed: () => visible()
                && (!options.isAllowed || options.isAllowed())
        });
        subscribers.add(queue);
        attach();
        queue.request();
        let removed = false;
        return function unsubscribe() {
            if (removed) return;
            removed = true;
            queue.stop();
            subscribers.delete(queue);
            if (subscribers.size === 0) detach();
        };
    }

    return Object.freeze({subscribe, createCoalescedRefresh});
});
