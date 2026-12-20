"use strict";
const {test} = require("node:test");
const assert = require("node:assert/strict");
const Core = require("../../main/resources/static/js/landlord-onboarding-core.js");

const contact = {email: "owner@example.test", phone: "9876543210"};
const login = {accessToken: "opaque-bearer-token", tokenType: "Bearer", role: "LANDLORD", userId: "owner-1", expiresIn: 3600};
const identity = {id: "owner-1", role: "LANDLORD", emailVerified: true, phoneVerified: true};
const property = {id: "property-1", landlordId: "owner-1", propertyName: "Approved hotel", propertyType: "HOTEL",
    description: "Existing description", address: "Park Street", city: "Kolkata", state: "West Bengal", postalCode: "700016",
    latitude: 22.55, longitude: 88.36, nightlyPrice: 1800, roomPhotos: ["https://example.test/room.jpg"],
    roomDescription: "Double room", amenities: ["Wi-Fi"], hourlyStayAvailable: false, dailyStayAvailable: true,
    verificationStatus: "VERIFIED", locationApprovalStatus: "VERIFIED", liveSession: true, adminSuspended: false};
const error = (message, status) => Object.assign(new Error(message), {status});

test("session storage is namespaced, expiry-aware, and excludes credentials and contact data", () => {
    const data = new Map(); let now = 10000;
    const storage = {getItem: key => data.get(key), setItem: (key, value) => data.set(key, value), removeItem: key => data.delete(key)};
    const store = Core.createSessionStore({storage, now: () => now});
    store.write({...login, password: "never-store", otp: "123456", phone: contact.phone});
    assert.equal(data.size, 1);
    const stored = JSON.parse(data.get(Core.SESSION_KEY));
    assert.deepEqual(Object.keys(stored).sort(), ["accessToken", "expiresAt", "role", "userId", "version"]);
    assert.equal(store.read().userId, login.userId);
    now = stored.expiresAt;
    assert.equal(store.read(), null);
    assert.equal(data.size, 0);
});

test("malformed, wrong-role and newline-bearing stored tokens are discarded", () => {
    let value = "broken-json";
    const store = Core.createSessionStore({storage: {getItem: () => value, removeItem: () => { value = null; }}, now: () => 0});
    assert.equal(store.read(), null);
    for (const patch of [{role: "ADMIN"}, {accessToken: "abc\r\nInjected: true"}, {userId: null}]) {
        value = JSON.stringify({version: 1, ...login, expiresAt: 100, ...patch});
        assert.equal(store.read(), null);
    }
    assert.throws(() => store.write({...login, role: "TENANT"}), /Invalid landlord session/);
    assert.throws(() => store.write({...login, expiresIn: 0}), /Invalid landlord session/);
});

test("a blocked storage provider permits an in-memory session without crashing", () => {
    const storage = {setItem() { throw new Error("denied"); }, getItem() { throw new Error("denied"); }, removeItem() { throw new Error("denied"); }};
    const store = Core.createSessionStore({storage, now: () => 0});
    assert.equal(store.write(login).expiresAt, 3600000);
    assert.equal(store.read(), null);
    assert.doesNotThrow(store.clear);
});

test("restoration requires the backend's matching landlord identity and both verified contacts", () => {
    assert.equal(Core.verifiedLandlord(identity, "owner-1"), true);
    for (const patch of [{role: "TENANT"}, {role: "ADMIN"}, {emailVerified: false}, {phoneVerified: false}, {id: "other"}]) {
        assert.equal(Core.verifiedLandlord({...identity, ...patch}, "owner-1"), false);
    }
});

test("dashboard routes are allowlisted and preserve private onboarding destinations", () => {
    assert.equal(Core.routeFor("/dashboard/"), "home");
    assert.equal(Core.routeFor("/dashboard/register"), "register");
    assert.equal(Core.routeFor("/dashboard/properties/new"), "create");
    assert.equal(Core.isPrivateRoute("create"), true);
    assert.equal(Core.isPrivateRoute("register"), false);
    assert.equal(Core.routeFor("https://attacker.test/"), "home");
});

test("host registration always assigns LANDLORD and enforces the backend password byte limit", () => {
    const input = {fullName: "Hotel Owner", ...contact, email: " OWNER@EXAMPLE.TEST ", password: "safe-password", confirmPassword: "safe-password", role: "ADMIN"};
    const payload = Core.registrationPayload(input);
    assert.equal(payload.role, "LANDLORD");
    assert.equal(payload.email, contact.email);
    assert.throws(() => Core.registrationPayload({...input, confirmPassword: "different"}), /do not match/);
    assert.throws(() => Core.password("₹".repeat(25)), /72 UTF-8 bytes/);
    assert.throws(() => Core.registrationPayload({...input, phone: "123"}), /10-digit/);
});

test("property editing preserves the approved location and never sends moderation or live-state flags", () => {
    const payload = Core.propertyPayload({...property, address: "Unapproved address", latitude: 1, longitude: 2, propertyName: "Updated hotel"}, property);
    assert.equal(payload.address, property.address);
    assert.equal(payload.latitude, property.latitude);
    assert.equal(payload.longitude, property.longitude);
    assert.equal(payload.propertyName, "Updated hotel");
    assert.deepEqual(payload.roomPhotos, property.roomPhotos);
    assert.deepEqual(payload.amenities, property.amenities);
    for (const key of ["landlordId", "verificationStatus", "locationVerified", "liveSession", "adminSuspended", "archived"]) assert.equal(key in payload, false);
});

test("pending location review cannot be bypassed by editing details", () => {
    const pending = {...property, verificationStatus: "PENDING", locationApprovalStatus: "PENDING_REVIEW"};
    const payload = Core.propertyPayload({...pending, latitude: 10}, pending);
    assert.equal(payload.latitude, property.latitude);
});

test("new property payload rejects missing or invalid coordinates, unsafe photo URLs, and invalid price", () => {
    for (const patch of [{latitude: ""}, {longitude: 181}, {latitude: NaN}, {nightlyPrice: "1.001"},
        {roomPhotos: "javascript:alert(1)"}, {roomPhotos: "https://user:password@example.test/image"}]) {
        assert.throws(() => Core.propertyPayload({...property, ...patch}));
    }
    const result = Core.propertyPayload({...property, latitude: "0", longitude: "0", nightlyPrice: "0.01"});
    assert.equal(result.latitude, 0);
    assert.equal(result.longitude, 0);
    assert.equal(result.nightlyPrice, 0.01);
});

test("OTP flow uses the existing email then phone API contracts", async () => {
    const calls = [];
    const flow = Core.createVerification({api: async (url, init) => { calls.push([url, init.body]); }});
    flow.reset(contact);
    await flow.request();
    assert.equal(flow.snapshot().sent, true);
    await flow.verify("123456");
    assert.equal(flow.snapshot().stage, "phone");
    assert.equal(flow.snapshot().complete, false);
    await flow.request();
    await flow.verify("654321");
    assert.equal(flow.snapshot().complete, true);
    assert.deepEqual(calls.map(([, body]) => body.purpose), ["EMAIL_VERIFICATION", "EMAIL_VERIFICATION", "PHONE_VERIFICATION", "PHONE_VERIFICATION"]);
    assert.deepEqual(calls[2][1], {destination: contact.phone, purpose: "PHONE_VERIFICATION"});
    assert.equal(calls.some(([url]) => url.includes("login")), false);
});

test("resume skips only the backend's already-verified contact response", async () => {
    const calls = [];
    const flow = Core.createVerification({api: async (url, {body}) => {
        calls.push(body.purpose);
        if (body.purpose === "EMAIL_VERIFICATION") throw error("Email is already verified.", 400);
    }});
    flow.reset(contact);
    await flow.request();
    assert.deepEqual(calls, ["EMAIL_VERIFICATION", "PHONE_VERIFICATION"]);
    assert.equal(flow.snapshot().stage, "phone");
    assert.equal(flow.snapshot().sent, true);
});

test("OTP failures release the in-flight guard and do not advance verification", async () => {
    let failures = 1;
    const flow = Core.createVerification({api: async () => { if (failures--) throw error("Delivery unavailable", 503); }});
    flow.reset(contact);
    await assert.rejects(flow.request(), /Delivery unavailable/);
    assert.equal(flow.snapshot().busy, false);
    assert.equal(flow.snapshot().stage, "email");
    assert.equal(flow.snapshot().sent, false);
    await flow.request();
    assert.equal(flow.snapshot().sent, true);
});

test("a reset invalidates late OTP responses without locking the next account", async () => {
    let resolve;
    const flow = Core.createVerification({api: () => new Promise(done => { resolve = done; })});
    flow.reset(contact);
    const pending = flow.request();
    flow.reset({email: "next@example.test", phone: "9123456789"});
    resolve();
    await assert.rejects(pending, {name: "AbortError"});
    assert.equal(flow.snapshot().email, "next@example.test");
    assert.equal(flow.snapshot().busy, false);
    assert.equal(flow.snapshot().sent, false);
});

test("duplicate requests in flight and resend cooldown do not create additional OTP calls", async () => {
    let calls = 0; let resolve; let now = 0;
    const flow = Core.createVerification({now: () => now, api: () => { calls++; return new Promise(done => { resolve = done; }); }});
    flow.reset(contact);
    const first = flow.request();
    await flow.request();
    assert.equal(calls, 1);
    resolve(); await first;
    await assert.rejects(flow.request(), /Wait a moment/);
    assert.equal(calls, 1);
    now = 60000;
    const retry = flow.request(); resolve(); await retry;
    assert.equal(calls, 2);
});


test("verified phone is not challenged again when only email remains", async () => {
    const calls = [];
    const flow = Core.createVerification({api: async (url, options) => calls.push({url, ...options})});
    flow.reset({email: "owner@example.test", phone: "9876543210", emailVerified: false, phoneVerified: true});
    await flow.request();
    await flow.verify("123456");
    assert.equal(flow.snapshot().complete, true);
    assert.deepEqual(calls.map(c => c.body.purpose), ["EMAIL_VERIFICATION", "EMAIL_VERIFICATION"]);
});
