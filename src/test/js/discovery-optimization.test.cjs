const {test} = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const vm = require("node:vm");
const path = require("node:path");

const source = fs.readFileSync(
    path.join(
        __dirname,
        "../../main/resources/static/js/",
        "onlyrooms-discovery-refresh.js"
    ),
    "utf8"
);

function harness() {

    let time = 0;
    let nextId = 0;

    const timers = new Map();
    const intervals = new Map();
    const connections = [];

    class EventSource {

        constructor() {
            this.readyState = 0;
            this.listeners = new Map();
            connections.push(this);
        }

        addEventListener(name, callback) {
            this.listeners.set(name, callback);
        }

        emit(name, data) {
            this.listeners.get(name)?.({data});
        }

        close() {
            this.readyState = 2;
        }
    }

    const listeners = new Map();

    const document = {
        hidden: false,

        addEventListener(name, callback) {
            listeners.set(name, callback);
        },

        removeEventListener(name) {
            listeners.delete(name);
        }
    };

    const env = {

        document,
        EventSource,
        AbortController,

        performance: {
            now: () => time
        },

        setTimeout(callback, delay) {

            const id = ++nextId;

            timers.set(id, {
                callback,
                due: time + delay
            });

            return id;
        },

        clearTimeout(id) {
            timers.delete(id);
        },

        setInterval(callback) {

            const id = ++nextId;
            intervals.set(id, callback);
            return id;
        },

        clearInterval(id) {
            intervals.delete(id);
        }
    };

    vm.runInNewContext(source, {
        window: env
    });

    async function settle() {

        for (let i = 0; i < 8; i++) {
            await Promise.resolve();
        }
    }

    async function flush() {

        let attempts = 0;

        while (timers.size) {

            assert.ok(
                ++attempts <= 50,
                "Unexpected timer loop"
            );

            const [id, entry] =
                [...timers.entries()]
                    .sort((a, b) =>
                        a[1].due - b[1].due
                    )[0];

            timers.delete(id);

            time = Math.max(time, entry.due);

            entry.callback();

            await settle();
        }
    }

    async function tick(at) {

        time = Math.max(time, at);

        for (const callback of intervals.values()) {
            callback();
        }

        await settle();
        await flush();
    }

    return {
        api: env.OnlyRoomsDiscoveryRefresh,
        document,
        listeners,
        connections,
        flush,
        tick,
        settle,
        timers,
        intervals
    };
}

test("Healthy idle SSE does not cause five-second reads",
        async () => {

    const h = harness();

    let reads = 0;

    const stop = h.api.subscribe(() => {
        reads++;
    });

    try {

        h.connections[0].readyState = 1;

        await h.flush();

        assert.equal(reads, 1);

        for (const time of [
            5000, 10000, 15000, 20000, 25000
        ]) {

            await h.tick(time);
        }

        assert.equal(reads, 1);

        await h.tick(30000);

        assert.equal(reads, 2);

    } finally {
        stop();
    }
});

test("Disconnected SSE retains five-second reconciliation",
        async () => {

    const h = harness();

    let reads = 0;

    const stop = h.api.subscribe(() => {
        reads++;
    });

    try {

        await h.flush();

        assert.equal(reads, 1);

        await h.tick(5000);

        assert.equal(reads, 2);

    } finally {
        stop();
    }
});

test("Notifications received during an active read are retained",
        async () => {

    const h = harness();

    let reads = 0;
    let release;

    const stop = h.api.subscribe(() => {

        reads++;

        if (reads === 1) {

            return new Promise(resolve => {
                release = resolve;
            });
        }
    });

    try {

        await h.flush();

        assert.equal(reads, 1);

        const connection = h.connections[0];

        connection.readyState = 1;

        connection.emit("refresh", "refresh");
        connection.emit("refresh", "refresh");
        connection.emit("refresh", "refresh");

        assert.equal(reads, 1);

        release();

        await h.settle();
        await h.flush();

        assert.equal(reads, 2);

    } finally {
        stop();
    }
});

test("Busy callbacks are retried without overlapping reads",
        async () => {

    const h = harness();

    let reads = 0;

    const stop = h.api.subscribe(() => {

        reads++;

        return reads === 1 ? false : undefined;
    });

    try {

        await h.flush();

        assert.equal(reads, 2);

    } finally {
        stop();
    }
});

test("Hidden tabs suspend background reconciliation",
        async () => {

    const h = harness();

    let reads = 0;

    const stop = h.api.subscribe(() => {
        reads++;
    });

    try {

        await h.flush();

        h.document.hidden = true;

        h.listeners.get("visibilitychange")();

        await h.tick(30000);

        assert.equal(reads, 1);

        h.document.hidden = false;

        h.listeners.get("visibilitychange")();

        await h.flush();

        assert.equal(reads, 2);

    } finally {
        stop();
    }
});

test("Closed connections are reopened after cooldown",
        async () => {

    const h = harness();

    const stop = h.api.subscribe(() => {});

    try {

        await h.flush();

        h.connections[0].readyState = 2;

        await h.tick(5000);
        await h.tick(10000);
        await h.tick(15000);

        assert.equal(h.connections.length, 1);

        await h.tick(20000);

        assert.equal(h.connections.length, 2);

    } finally {
        stop();
    }
});

test("Unsubscribe releases timers and closes the connection",
        async () => {

    const h = harness();

    const stop = h.api.subscribe(() => {});

    stop();

    await h.flush();

    assert.equal(h.timers.size, 0);
    assert.equal(h.intervals.size, 0);
    assert.equal(h.connections[0].readyState, 2);
});
