"use strict";
const {test} = require("node:test");
const assert = require("node:assert/strict");
const {createHarness, hotel} = require("./support/radius-map-harness.cjs");
for (const [label, items, status] of [["empty", [], 200], ["populated", [hotel("near", 2)], 200], ["failed", {message:"Unavailable"}, 503]]) {
    test(`initial loading placeholder is removed after a current ${label} nearby response`, async () => {
        const h = createHarness({radius:17});
        h.run('const initialLoading = document.createElement("div"); initialLoading.className = "loading-state"; hotelResults.appendChild(initialLoading);');
        h.acknowledge();
        h.run("void fetchNearbyHotels()");
        assert.ok(h.getNode("hotelResults").querySelector(".loading-state"));
        await h.respond(h.requests.length - 1, items, status);
        assert.equal(h.getNode("hotelResults").querySelector(".loading-state"), null);
    });
}
