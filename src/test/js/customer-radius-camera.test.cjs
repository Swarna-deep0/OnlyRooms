"use strict";
const {test} = require("node:test");
const assert = require("node:assert/strict");
const {createHarness} = require("./support/radius-map-harness.cjs");

test("radius fit clears inherited preview padding and centers the selected origin", () => {
    const h = createHarness({radius:25});
    h.map.setPadding({top:400,bottom:24,left:24,right:24});
    h.run("currentLocation=[88.4,22.6];fitMapToSearchRadius()");
    const bounds = h.cameraBounds.at(-1);
    assert.equal(bounds.options.padding,49);
    assert.ok(Object.values(bounds.padding).every(value=>value===0));
    const camera = h.cameraUpdates.at(-1);
    assert.deepEqual(Array.from(camera.center),[88.4,22.6]);
    assert.equal(camera.pitch,0); assert.equal(camera.bearing,0);
    assert.ok(Object.values(camera.padding).every(value=>value===0));
});

test("1 and 25 km share a geographic calculation and compact mobile padding", () => {
    const small = createHarness({radius:1,width:320,height:340}).cameraBounds[0];
    const large = createHarness({radius:25,width:320,height:340}).cameraBounds[0];
    assert.equal(small.options.padding,22);
    const span = bounds => bounds.ne[1]-bounds.sw[1];
    assert.ok(Math.abs(span(large.bounds)/span(small.bounds)-25)<1e-8);
});

test("a hidden map cannot start a camera movement", () => {
    const h = createHarness({radius:25,width:0,height:0});
    assert.equal(h.cameraUpdates.length,0);
});

test("queries send the selected radius and filters rather than an animated radius", () => {
    const h = createHarness({radius:5});
    h.select(25); h.frame(150);
    assert.notEqual(h.run("renderedRadiusKm"),25);
    h.getNode("hourlyStayToggle").checked = true;
    h.run("apartmentsSelected=true");
    const params = new URLSearchParams(h.run("nearbySearchParams().toString()"));
    assert.equal(params.get("radiusKm"),"25");
    assert.equal(params.get("latitude"),"0");
    assert.equal(params.get("longitude"),"0");
    assert.equal(params.get("hourlyStay"),"true");
    assert.equal(params.get("apartmentsOnly"),"true");
});

test("a sustained slider drag coalesces into one settled request", () => {
    const h = createHarness({radius:5});
    for (const value of [8,12,20,25]) h.select(value);
    h.advanceTimers(3000);
    assert.equal(h.requests.length,0);
    h.release(); h.advanceTimers(3179);
    assert.equal(h.requests.length,0);
    h.advanceTimers(3180);
    assert.equal(h.requests.length,1);
    const url = new URL(h.requests[0].url,"http://localhost:8081");
    assert.equal(url.pathname,"/api/properties/nearby");
    assert.equal(url.searchParams.get("radiusKm"),"25");
});
