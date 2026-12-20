"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const {create} = require("../../main/resources/static/js/customer-location.js");

function setup() {
    const calls = [], positions = [], statuses = [], timers = new Map(), gps = [];
    let timerId = 0;
    const env = {
        fetch(url, options) { return new Promise((resolve, reject) => calls.push({url, options, resolve, reject})); },
        setTimeout(fn) { timers.set(++timerId, fn); return timerId; },
        clearTimeout(id) { timers.delete(id); },
        navigator: {geolocation: {getCurrentPosition(success, failure, options) { gps.push({success, failure, options}); }}}
    };
    const button = {disabled: false, setAttribute(){}, removeAttribute(){}};
    const options = {button, onStatus: text => statuses.push(text), onLocation: point => positions.push(point)};
    const location = create(env);
    const response = coords => ({ok: true, json: async () => ({features: [{geometry: {type: "Point", coordinates: coords}}]})});
    return {calls, positions, statuses, timers, gps, env, options, location, button, response};
}

test("search calls the same-origin backend once and moves to validated coordinates", async () => {
    const h = setup(); const pending = h.location.search("Dum Dum", h.options);
    assert.equal(h.calls.length, 1); assert.match(h.calls[0].url, /^\/api\/public\/locations\/search\?q=Dum%20Dum$/);
    assert.equal(h.calls[0].options.credentials, "omit");
    h.calls[0].resolve(h.response([88.4,22.6])); await pending;
    assert.deepEqual(h.positions, [[88.4,22.6]]); assert.equal(h.button.disabled, false);
});

test("a late search cannot overwrite a newer device location", async () => {
    const h = setup(); const pending = h.location.search("Kolkata", h.options);
    h.location.locate(h.options);
    assert.equal(h.calls[0].options.signal.aborted, true);
    h.gps[0].success({coords: {longitude: 88.35,latitude:22.55}});
    h.calls[0].resolve(h.response([88.4,22.6])); await pending;
    assert.deepEqual(h.positions, [[88.35,22.55]]);
});

test("a late device response cannot overwrite a newer area search", async () => {
    const h = setup(); h.location.locate(h.options);
    const pending = h.location.search("Kolkata", h.options);
    h.calls[0].resolve(h.response([88.4,22.6])); await pending;
    h.gps[0].success({coords:{longitude:20,latitude:30}});
    assert.deepEqual(h.positions, [[88.4,22.6]]);
});

test("invalid coordinates never move the map and release the button", async () => {
    const h = setup(); const pending = h.location.search("Kolkata", h.options);
    h.calls[0].resolve(h.response([181,30])); await pending;
    assert.equal(h.positions.length, 0); assert.match(h.statuses.at(-1), /invalid coordinates/);
    assert.equal(h.button.disabled, false);
});

test("geolocation permission failure preserves map state and releases controls", () => {
    const h = setup(); h.location.locate(h.options); h.gps[0].failure({code:1});
    assert.match(h.statuses.at(-1), /Allow location access/);
    assert.equal(h.positions.length,0); assert.equal(h.button.disabled,false);
});

test("provider overload is an inline error without retry loops", async () => {
    const h = setup(); const pending = h.location.search("Kolkata", h.options);
    h.calls[0].resolve({ok:false,status:429}); await pending;
    assert.equal(h.calls.length,1); assert.match(h.statuses.at(-1), /busy/); assert.equal(h.timers.size,0);
});

test("invalid query performs no network call", async () => {
    const h=setup(); await h.location.search("ab",h.options); assert.equal(h.calls.length,0);
});

test("watchdog releases GPS controls and discards a late callback", () => {
    const h=setup(); h.location.locate(h.options); [...h.timers.values()][0]();
    assert.equal(h.button.disabled,false); h.gps[0].success({coords:{longitude:88,latitude:22}});
    assert.equal(h.positions.length,0); assert.match(h.statuses.at(-1),/timed out/);
});
