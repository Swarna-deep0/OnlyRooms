"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { createRefreshQueue, locationConfirmationBody } = require("../../main/resources/static/js/admin-owner-monitor.js");
const pause = ms => new Promise(resolve => setTimeout(resolve, ms));
function deferred() {
    let resolve;
    const promise = new Promise(done => { resolve = done; });
    return { promise, resolve };
}

test("refresh during a request retains its snapshot and queues one follow-up without starving reads", async () => {
    const pending = deferred();
    let reads = 0;
    const commits = [];
    const queue = createRefreshQueue(async (_, current) => {
        const read = ++reads;
        if (read === 1) await pending.promise;
        if (current()) commits.push(read);
    }, error => { throw error; }, 1);
    try {
        queue.request();
        await pause(20);
        queue.request(); queue.request(); queue.request();
        assert.equal(reads, 1);
        pending.resolve();
        await pause(30);
        assert.equal(reads, 2);
        assert.deepEqual(commits, [1, 2]);
    } finally { queue.dispose(); }
});

test("logout aborts the pending request and prevents commits and retries", async () => {
    const pending = deferred();
    let signal, current;
    let reads = 0;
    const queue = createRefreshQueue(async (value, check) => {
        reads++; signal = value; current = check; await pending.promise;
    }, () => {}, 1);
    queue.request();
    await pause(20);
    queue.request();
    queue.dispose();
    assert.equal(signal.aborted, true);
    assert.equal(current(), false);
    pending.resolve();
    await pause(20);
    assert.equal(reads, 1);
});

test("a failed read does not lock subsequent refreshes", async () => {
    let calls = 0;
    const errors = [];
    const queue = createRefreshQueue(async () => {
        if (++calls === 1) throw new Error("Unavailable");
    }, error => errors.push(error.message), 1);
    try {
        queue.request(); await pause(20);
        queue.request(); await pause(20);
        assert.equal(calls, 2);
        assert.deepEqual(errors, ["Unavailable"]);
    } finally { queue.dispose(); }
});

test("location confirmation echoes the reviewed snapshot without live or coordinates mutations", () => {
    const body = locationConfirmationBody({
        propertyId: "property-1", expectedRevision: 3,
        latitude: 22.5535, longitude: 88.3536,
        address: "123 Park Street", city: "Kolkata", state: "West Bengal", postalCode: null
    }, "  Inspected approved address  ");
    assert.deepEqual(body, {
        confirmed: true, reason: "Inspected approved address", expectedRevision: 3,
        expectedLatitude: 22.5535, expectedLongitude: 88.3536,
        expectedAddress: "123 Park Street", expectedCity: "Kolkata", expectedState: "West Bengal", expectedPostalCode: null
    });
    assert.equal(Object.hasOwn(body, "liveSession"), false);
    assert.equal(Object.hasOwn(body, "verificationStatus"), false);
});

test("an unsafe revision or incomplete location cannot be confirmed", () => {
    assert.throws(() => locationConfirmationBody({ propertyId: "p", expectedRevision: 2 ** 54, latitude: 0, longitude: 0 }, "Checked"));
    assert.throws(() => locationConfirmationBody({ propertyId: "p", expectedRevision: 1, latitude: NaN, longitude: 0 }, "Checked"));
});
