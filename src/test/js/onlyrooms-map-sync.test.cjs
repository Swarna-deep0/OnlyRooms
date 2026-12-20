"use strict";
// Run from the OnlyRooms project root. Tests only, no HTTP or database operations.
const {test} = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const root = fs.existsSync(path.join(__dirname, "support/radius-map-harness.cjs"))
    ? path.resolve(__dirname, "../../..") : process.cwd();
const {createHarness, hotel} = require(path.join(root, "src/test/js/support/radius-map-harness.cjs"));
const discovery = fs.readFileSync(path.join(root,
    "src/main/resources/static/js/onlyrooms-discovery-refresh.js"), "utf8");

function start(t, state = 1) {
    const h = createHarness({radius:17});
    h.acknowledge();
    // The existing harness captures the production map callback during startup.
    // Connect it to the real discovery module using the same virtual clock as the map.
    const callback = h.window.discoveryRefresh;
    assert.equal(typeof callback, "function");
    const streams = [];
    class Stream {
        constructor(url, options) {
            assert.equal(url, "/api/public/discovery-events");
            assert.equal(options.withCredentials, false);
            this.readyState = state;
            this.listeners = new Map();
            streams.push(this);
        }
        addEventListener(type, fn) { this.listeners.set(type, fn); }
        refresh() { this.listeners.get("refresh")({data:"refresh"}); }
        close() { this.readyState = 2; }
    }
    Object.assign(h.window, {
        EventSource: Stream, document:h.document, performance:h.env.performance,
        setInterval:h.env.setInterval, clearInterval:h.env.clearInterval, AbortController
    });
    h.document.removeEventListener = (...args) => h.document.body.removeEventListener(...args);
    h.run(discovery);
    const stop = h.window.OnlyRoomsDiscoveryRefresh.subscribe(callback);
    t.after(stop);
    assert.equal(streams.length, 1);
    if (state === 1) streams[0].refresh();
    const times = [];
    let seen = 0;
    async function until(end, answer = true) {
        while (h.now() < end) {
            h.advanceTimers(Math.min(end, h.now() + 25));
            await h.flush();
            while (seen < h.requests.length) {
                const i = seen++;
                const req = h.requests[i];
                const url = new URL(req.url, "http://localhost:8081");
                assert.equal(url.pathname, "/api/properties/nearby");
                assert.equal(url.searchParams.get("radiusKm"), "17");
                assert.equal(req.options.method, "GET");
                times.push(h.now());
                if (answer) await h.respond(i, []);
            }
        }
    }
    return {h, streams, times, until};
}

for (const [label, state, period] of [["open",1,30000],["connecting",0,5000]]) {
    test("90 seconds of visible map with SSE " + label, async t => {
        const {times, until, streams} = start(t, state);
        await until(90100);
        assert.equal(streams.length, 1);
        assert.equal(times[0],100);
        const reads = times.slice(1);
        t.diagnostic("Nearby calls after initial load: " + reads.length);
        assert.equal(reads.length, 90000 / period);
        for (const [i, at] of reads.entries()) {
            assert.equal(at, times[i] + period);
        }
    });
}

test("A hidden map makes no idle reads and resuming reconciles once", async t => {
    const {h, streams, times, until} = start(t);
    await until(1000);
    h.document.hidden = true;
    h.document.dispatchEvent({type:"visibilitychange"});
    assert.equal(streams[0].readyState, 2);
    await until(91000);
    assert.equal(times.length, 1);
    h.document.hidden = false;
    h.document.dispatchEvent({type:"visibilitychange"});
    assert.equal(streams.length, 2);
    streams[1].refresh();
    await until(92000);
    assert.equal(times.length, 2);
});

test("A burst during a slow nearby read triggers one follow-up that removes an offline hotel", async t => {
    const {h, streams, times, until} = start(t);
    await until(200, false);
    assert.equal(times.length, 1);
    for (let i = 0; i < 10; i++) streams[0].refresh();
    await until(1600, false);
    assert.equal(times.length, 1);
    assert.equal(h.requests[0].options.signal.aborted, false);
    await h.respond(0, [hotel("near",2)]);
    assert.equal(h.run("lastNearbySnapshot.hotels.length"), 1);
    await until(4000);
    assert.equal(times.length, 2);
    assert.equal(h.run("lastNearbySnapshot.hotels.length"), 0);
    assert.equal(h.getNode("hotelResults").querySelector(".loading-state"), null);
});
