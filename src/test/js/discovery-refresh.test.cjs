"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const {setTimeout: delay} = require("node:timers/promises");
const {readFileSync} = require("node:fs");
const vm = require("node:vm");
const {createCoalescedRefresh} = require(
    "../../main/resources/static/js/onlyrooms-discovery-refresh.js"
);

function deferred() {
    let resolve;
    const promise = new Promise(done => { resolve = done; });
    return {promise, resolve};
}

async function until(predicate) {
    const deadline = Date.now() + 1000;
    while (!predicate()) {
        if (Date.now() >= deadline) throw new Error("Refresh did not settle");
        await delay(2);
    }
}

test("bursts coalesce and an event during a read triggers one follow-up", async () => {
    const pending = deferred();
    let calls = 0;
    let active = 0;
    let maximumActive = 0;
    const queue = createCoalescedRefresh(async () => {
        calls++;
        active++;
        maximumActive = Math.max(maximumActive, active);
        if (calls === 1) await pending.promise;
        active--;
    }, {coalesceMs: 1});
    try {
        for (let i = 0; i < 100; i++) queue.request();
        await until(() => calls === 1);
        for (let i = 0; i < 100; i++) queue.request();
        pending.resolve();
        await until(() => calls === 2 && active === 0);
        assert.equal(maximumActive, 1);
    } finally {
        pending.resolve();
        queue.stop();
    }
});

test("busy callbacks retain invalidation until the existing read finishes", async () => {
    let busy = true;
    let attempts = 0;
    let reads = 0;
    const queue = createCoalescedRefresh(() => {
        attempts++;
        if (busy) return false;
        reads++;
    }, {coalesceMs: 1, retryMs: 5});
    try {
        queue.request();
        await until(() => attempts > 0);
        assert.equal(reads, 0);
        busy = false;
        await until(() => reads === 1);
    } finally {
        queue.stop();
    }
});

test("hidden views retain an invalidation and refresh when explicitly woken", async () => {
    let allowed = false;
    let calls = 0;
    const queue = createCoalescedRefresh(() => { calls++; }, {
        coalesceMs: 1,
        isAllowed: () => allowed
    });
    try {
        queue.request();
        await delay(10);
        assert.equal(calls, 0);
        allowed = true;
        queue.request();
        await until(() => calls === 1);
    } finally {
        queue.stop();
    }
});

test("unsubscription aborts in-flight context and prevents late follow-ups", async () => {
    const pending = deferred();
    let context;
    let calls = 0;
    const queue = createCoalescedRefresh(async current => {
        context = current;
        calls++;
        await pending.promise;
    }, {coalesceMs: 1});
    queue.request();
    await until(() => calls === 1);
    queue.request();
    queue.stop();
    assert.equal(context.signal.aborted, true);
    assert.equal(context.isCurrent(), false);
    pending.resolve();
    await delay(10);
    assert.equal(calls, 1);
    assert.equal(queue.isCurrent(), false);
});

test("a failed read can recover on a later invalidation without a retry loop", async () => {
    let calls = 0;
    const errors = [];
    const queue = createCoalescedRefresh(() => {
        calls++;
        if (calls === 1) throw new Error("Offline");
    }, {coalesceMs: 1, onError: error => errors.push(error.message)});
    try {
        queue.request();
        await until(() => errors.length === 1);
        await delay(10);
        assert.equal(calls, 1);
        queue.request();
        await until(() => calls === 2);
        assert.deepEqual(errors, ["Offline"]);
    } finally {
        queue.stop();
    }
});

test("browser subscribers share one stream and recover after page-cache restoration", async () => {
    const listeners = new Map();
    const documentListeners = new Map();
    const sources = [];
    const channels = [];
    class Source {
        constructor(url, options) {
            this.url = url;
            this.options = options;
            this.readyState = 1;
            this.events = new Map();
            this.closed = false;
            sources.push(this);
        }
        addEventListener(name, listener) { this.events.set(name, listener); }
        close() { this.closed = true; this.readyState = 2; }
    }
    class Channel {
        constructor(name) { this.name = name; this.closed = false; channels.push(this); }
        addEventListener() {}
        close() { this.closed = true; }
    }
    const browser = {
        AbortController, setTimeout, clearTimeout, setInterval, clearInterval,
        EventSource: Source,
        BroadcastChannel: Channel,
        addEventListener: (name, fn) => listeners.set(name, fn),
        removeEventListener: name => listeners.delete(name),
        document: {
            hidden: false,
            addEventListener: (name, fn) => documentListeners.set(name, fn),
            removeEventListener: name => documentListeners.delete(name)
        }
    };
    const source = readFileSync(require.resolve(
        "../../main/resources/static/js/onlyrooms-discovery-refresh.js"
    ), "utf8");
    vm.runInNewContext(source, {window: browser});
    const api = browser.OnlyRoomsDiscoveryRefresh;
    let firstReads = 0;
    let secondReads = 0;
    const first = api.subscribe(() => { firstReads++; }, {coalesceMs: 1});
    const second = api.subscribe(() => { secondReads++; }, {coalesceMs: 1});
    try {
        assert.equal(sources.length, 1);
        assert.equal(channels.length, 1);
        assert.equal(sources[0].url, "/api/public/discovery-events");
        assert.equal(sources[0].options.withCredentials, false);
        await until(() => firstReads === 1 && secondReads === 1);

        listeners.get("pagehide")();
        assert.equal(sources[0].closed, true);
        assert.equal(channels[0].closed, true);
        listeners.get("pageshow")();
        assert.equal(sources.length, 2);
        await until(() => firstReads === 2 && secondReads === 2);

        first();
        assert.equal(sources[1].closed, false);
        sources[1].events.get("refresh")({data: "refresh"});
        await until(() => secondReads === 3);
        assert.equal(firstReads, 2);
        second();
        assert.equal(sources[1].closed, true);
        assert.equal(listeners.size, 0);
        assert.equal(documentListeners.size, 0);
    } finally {
        first();
        second();
    }
});
