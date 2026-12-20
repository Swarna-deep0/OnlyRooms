"use strict";
const {test} = require("node:test");
const assert = require("node:assert/strict");
const {createHarness} = require("./support/radius-map-harness.cjs");

test("a large radius change remains visibly in motion beyond 120 ms and settles", () => {
    const h = createHarness({radius:1});
    h.select(25);
    h.frame(120);
    assert.ok(h.run("renderedRadiusKm") > 1);
    assert.ok(h.run("renderedRadiusKm") < 25);
    h.frame(350);
    assert.ok(h.run("renderedRadiusKm") < 25);
    h.animateUntil(800);
    assert.equal(h.run("renderedRadiusKm"),25);
    assert.equal(h.run("radiusCameraKm"),25);
    assert.equal(h.run("radiusMotionFrame"),null);
    assert.equal(h.requests.length,0, "animation must never fetch data");
});

test("expansion creates camera room while the geographic circle grows into it", () => {
    const h = createHarness({radius:1});
    h.select(25);
    h.frame(140);
    assert.ok(h.run("radiusCameraKm") > h.run("renderedRadiusKm"));
    const earlyFill = h.run("renderedRadiusKm / radiusCameraKm");
    h.frame(600);
    const lateFill = h.run("renderedRadiusKm / radiusCameraKm");
    assert.ok(lateFill > earlyFill, "circle must visibly fill the camera envelope");
    h.animateUntil(800);
    assert.equal(h.run("renderedRadiusKm / radiusCameraKm"),1);
});

test("contraction shrinks the circle before the camera tightens without clipping it", () => {
    const h = createHarness({radius:25});
    h.select(1);
    h.frame(140);
    assert.ok(h.run("renderedRadiusKm") < 25);
    assert.equal(h.run("radiusCameraKm"),25);
    for (let at=180;at<=800;at+=45) {
        h.frame(at);
        assert.ok(h.run("radiusCameraKm >= renderedRadiusKm"));
    }
    assert.equal(h.run("renderedRadiusKm"),1);
    assert.equal(h.run("radiusCameraKm"),1);
});

for (const hz of [60,120]) {
    test(`24 Hz radius budget preserves its timing on a ${hz} Hz display`, () => {
        const h = createHarness({radius:1});
        h.sourceUpdates.length = 0;
        h.select(25);
        h.animateUntil(800,hz);
        assert.ok(h.sourceUpdates.length >= 17 && h.sourceUpdates.length <= 19,
            `Expected about 18 updates over 700ms, got ${h.sourceUpdates.length}`);
        assert.equal(h.run("renderedRadiusKm"),25);
        assert.equal(h.requests.length,0);
    });
}

test("rapid reversals retarget one animation chain from the last painted state", () => {
    const h = createHarness({radius:10});
    h.select(25); h.frame(200);
    const before = h.run("renderedRadiusKm");
    h.select(20); h.select(8); h.select(1);
    assert.equal(h.frames.size,1);
    h.frame(350);
    assert.ok(h.run("renderedRadiusKm") < before);
    assert.ok(h.run("renderedRadiusKm") > 1);
    h.animateUntil(1000);
    assert.equal(h.run("renderedRadiusKm"),1);
    assert.equal(h.run("radiusMotionFrame"),null);
});

test("reduced motion paints the final radius once on the next frame", () => {
    const h = createHarness({radius:1,reducedMotion:true});
    h.sourceUpdates.length = 0;
    h.select(25); h.frame(16);
    assert.equal(h.sourceUpdates.length,1);
    assert.equal(h.run("renderedRadiusKm"),25);
    assert.equal(h.run("radiusCameraKm"),25);
    assert.equal(h.run("radiusMotionFrame"),null);
});

test("a changed origin cancels obsolete radius motion and uses the new origin", () => {
    const h = createHarness({radius:10});
    h.select(25); h.frame(120);
    h.run("setCurrentLocation([88.36,22.57])");
    const latestCircle = h.sourceUpdates.at(-1);
    h.frame(1000);
    assert.equal(h.sourceUpdates.at(-1),latestCircle);
    assert.equal(h.run("radiusMotionFrame"),null);
    assert.equal(h.run("radiusGeometryOrigin"),"88.36:22.57");
    assert.deepEqual(Array.from(h.cameraUpdates.at(-1).center),[88.36,22.57]);
});

test("a transient source failure releases animation and a later selection recovers", () => {
    const h = createHarness({radius:10});
    const source = h.map.getSource("search-radius");
    const original = source.setData;
    source.setData = () => {throw Error("Style unavailable");};
    h.select(15); h.frame(50);
    assert.equal(h.run("radiusMotionFrame"),null);
    assert.equal(h.warnings.length,1);
    source.setData = original;
    h.select(25); h.animateUntil(900);
    assert.equal(h.run("renderedRadiusKm"),25);
    assert.equal(h.run("radiusMotionFrame"),null);
});
