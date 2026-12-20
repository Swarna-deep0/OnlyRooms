"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const {webcrypto} = require("node:crypto");
const Core = require("../../main/resources/static/js/customer-core.js");

const NOW = Date.parse("2026-12-10T10:00:00Z");
const KEY = "37ae2e92-629d-445c-a125-091a40d2d1ed";
const login = (token = "customer-token") => ({
    accessToken: token, tokenType: "Bearer", role: "TENANT", userId: "tenant-1", expiresIn: 3600,
    password: "never-store-this", fullName: "Private Customer", email: "private@example.test"
});
const json = (data, status = 200, headers = {}) => new Response(JSON.stringify(data), {
    status, headers: {"Content-Type": "application/json", ...headers}
});
function storage(initial = {}) {
    const data = new Map(Object.entries(initial));
    return {data, getItem: key => data.get(key) ?? null,
        setItem: (key, value) => data.set(key, value), removeItem: key => data.delete(key)};
}
function deferred() {
    let resolve;
    let reject;
    const promise = new Promise((yes, no) => { resolve = yes; reject = no; });
    return {promise, resolve, reject};
}
function booking(changes = {}) {
    return {requestId: KEY, propertyId: "property-1", stayType: "DAILY",
        startsAt: "2026-12-11T10:00:00Z", endsAt: "2026-12-12T10:00:00Z",
        guests: 2, note: "  Late arrival  ", ...changes};
}

test("customer credentials are stored without password or private profile fields", () => {
    const store = storage({onlyrooms_admin_access_token: "admin-token"});
    const client = Core.createClient({fetch: async () => json({}), storage: store, now: () => NOW});
    client.setSession(login());
    assert.deepEqual(JSON.parse(store.getItem(Core.SESSION_KEY)), {
        accessToken: "customer-token", expiresAt: NOW + 3600000
    });
    assert.equal(store.getItem("onlyrooms_admin_access_token"), "admin-token");
    client.clearSession();
    assert.equal(store.getItem(Core.SESSION_KEY), null);
    assert.equal(store.getItem("onlyrooms_admin_access_token"), "admin-token");
});

test("only verified customer login contract is accepted; roles cannot be reused", () => {
    const client = Core.createClient({fetch: async () => json({}), storage: null, now: () => NOW});
    for (const changed of [{role: "LANDLORD"}, {role: "ADMIN"}, {role: "CUSTOMER"},
        {tokenType: "Basic"}, {expiresIn: 0}, {expiresIn: Infinity}, {userId: ""},
        {accessToken: "abc\r\nAuthorization: evil"}]) {
        assert.throws(() => client.setSession({...login(), ...changed}));
    }
    assert.equal(client.getSession(), null);
});

test("expired or corrupt stored sessions are removed without touching other panels", () => {
    for (const value of ["{broken", JSON.stringify({accessToken: "old", expiresAt: NOW - 1}),
        JSON.stringify({accessToken: "old", expiresAt: "forever"})]) {
        const store = storage({[Core.SESSION_KEY]: value, landlord: "host-session"});
        const client = Core.createClient({fetch: async () => json({}), storage: store, now: () => NOW});
        assert.equal(client.getSession(), null);
        assert.equal(store.getItem(Core.SESSION_KEY), null);
        assert.equal(store.getItem("landlord"), "host-session");
    }
});

test("a session expires on access and cannot authorize another request", async () => {
    let time = NOW;
    let calls = 0;
    const client = Core.createClient({fetch: async () => { calls++; return json({}); },
        storage: null, now: () => time});
    client.setSession({...login(), expiresIn: 1});
    time += 1000;
    assert.equal(client.getSession(), null);
    await assert.rejects(client.request("/api/tenant/customer/account"), {status: 401});
    assert.equal(calls, 0);
});

test("missing or expired sessions notify the owning UI before rejecting a private request", async () => {
    let notices = 0;
    let calls = 0;
    const client = Core.createClient({fetch: async () => { calls++; return json({}); }, storage: null,
        now: () => NOW, onUnauthorized: error => { assert.equal(error.status, 401); notices++; }});
    await assert.rejects(client.request("/api/tenant/customer/account"), {status: 401});
    assert.equal(notices, 1);
    assert.equal(calls, 0);
});

test("expiry while a successful read is pending notifies once and discards the response", async () => {
    let time = NOW;
    let notices = 0;
    const slow = deferred();
    const client = Core.createClient({fetch: () => slow.promise, storage: null, now: () => time,
        onUnauthorized: () => notices++});
    client.setSession({...login(), expiresIn: 1});
    const request = client.request("/api/tenant/customer/account");
    time += 1001;
    slow.resolve(json({id: "private-profile"}));
    await assert.rejects(request, {status: 401});
    assert.equal(notices, 1);
    assert.equal(client.getSession(), null);
});

test("blocked browser storage still permits memory-only authentication", async () => {
    const blocked = {getItem() { throw new Error("blocked"); }, setItem() { throw new Error("blocked"); },
        removeItem() { throw new Error("blocked"); }};
    const client = Core.createClient({fetch: async () => json({id: "tenant-1"}), storage: blocked,
        now: () => NOW});
    client.setSession(login());
    assert.equal((await client.request("/api/tenant/customer/account")).id, "tenant-1");
    client.clearSession();
    assert.equal(client.getSession(), null);
});

test("private requests send only customer bearer auth, no cookies, cache or redirects", async () => {
    let seen;
    const client = Core.createClient({fetch: async (...args) => { seen = args; return json({items: []}); },
        storage: null, now: () => NOW});
    client.setSession(login());
    assert.deepEqual(await client.request("/api/tenant/customer/booking-requests?page=0&size=10"), {items: []});
    assert.equal(seen[1].headers.Authorization, "Bearer customer-token");
    assert.equal(seen[1].credentials, "omit");
    assert.equal(seen[1].redirect, "error");
    assert.equal(seen[1].cache, "no-store");
    assert.ok(seen[1].signal instanceof AbortSignal);
});

test("public auth and property reads never receive the stored bearer token", async () => {
    const calls = [];
    const client = Core.createClient({fetch: async (path, init) => { calls.push({path, init}); return json({}); },
        storage: null, now: () => NOW});
    client.setSession(login());
    await client.request("/api/auth/customer/login", {auth: false, method: "POST", body: {email: "a@b.test", password: "secret"}});
    await client.request("/api/properties/public/property-1", {auth: false});
    assert.ok(calls.every(call => !Object.hasOwn(call.init.headers, "Authorization")));
    assert.equal(calls[0].init.headers["Content-Type"], "application/json");
});

test("API allowlist rejects external URLs, path traversal, private bypass and admin token use", async () => {
    let calls = 0;
    const client = Core.createClient({fetch: async () => { calls++; return json({}); }, storage: null, now: () => NOW});
    client.setSession(login());
    for (const path of ["https://evil.example/api/tenant/customer/account", "//evil.example/api", 
        "/api/tenant/customer/../admin", "/api/tenant/customer/%2e%2e/admin", "/api/tenant/customer/%252e%252e/admin",
        "/api/tenant/customer//account", "/api/tenant/customer\\account", "/api/tenant/customer/account#fragment",
        "/api/admin/customer-requests", "/api/auth/customer/login", "/api/landlord/customer-requests",
        "/api/tenant/customer/account\n"]) {
        await assert.rejects(client.request(path), undefined, path);
    }
    await assert.rejects(client.request("/api/tenant/customer/account", {auth: false}));
    await assert.rejects(client.request("/api/auth/customer/login", {auth: false, method: "GET"}));
    await assert.rejects(client.request("/api/properties/public/property-1", {auth: false, method: "POST"}));
    assert.equal(calls, 0);
});

test("401 clears only the current customer session and notifies the owning UI", async () => {
    let notices = 0;
    const client = Core.createClient({fetch: async () => json({message: "Expired"}, 401),
        storage: null, now: () => NOW, onUnauthorized: () => notices++});
    client.setSession(login());
    await assert.rejects(client.request("/api/tenant/customer/account"), {status: 401, message: "Expired"});
    assert.equal(client.getSession(), null);
    assert.equal(notices, 1);
});

test("an old 401 cannot log out a freshly signed-in customer", async () => {
    const slow = deferred();
    let notices = 0;
    const client = Core.createClient({fetch: () => slow.promise, storage: null, now: () => NOW,
        onUnauthorized: () => notices++});
    client.setSession(login("old-token"));
    const request = client.request("/api/tenant/customer/account");
    client.clearSession();
    client.setSession(login("new-token"));
    slow.resolve(json({message: "Old session expired"}, 401));
    await assert.rejects(request, {name: "AbortError"});
    assert.equal(client.getSession().accessToken, "new-token");
    assert.equal(notices, 0);
});

test("an old successful private response cannot be rendered after sign-out", async () => {
    const slow = deferred();
    const client = Core.createClient({fetch: () => slow.promise, storage: null, now: () => NOW});
    client.setSession(login());
    const request = client.request("/api/tenant/customer/booking-requests");
    client.clearSession();
    slow.resolve(json({items: [{id: "private-booking"}]}));
    await assert.rejects(request, {name: "AbortError"});
});

test("403 preserves customer authentication while surfacing permission errors", async () => {
    let notices = 0;
    const client = Core.createClient({fetch: async () => json({message: "Not allowed"}, 403),
        storage: null, now: () => NOW, onUnauthorized: () => notices++});
    client.setSession(login());
    await assert.rejects(client.request("/api/tenant/customer/account"), {status: 403});
    assert.ok(client.getSession());
    assert.equal(notices, 0);
});

test("5xx database errors are replaced with safe text", async () => {
    const client = Core.createClient({fetch: async () => json({message: "Mongo secret uri; full stack trace"}, 500),
        storage: null, now: () => NOW});
    await assert.rejects(client.request("/api/auth/customer/login", {auth: false, method: "POST", body: {}}), error => {
        assert.equal(error.status, 500);
        assert.ok(!error.message.includes("secret"));
        return true;
    });
});

test("validation fields and bounded retry guidance are preserved for registration", async () => {
    const client = Core.createClient({fetch: async () => json({messages: {email: "Enter a valid email"}},
        429, {"Retry-After": "9999"}), storage: null, now: () => NOW});
    await assert.rejects(client.request("/api/auth/customer/register", {auth: false, method: "POST", body: {}}), error => {
        assert.equal(error.fieldErrors.email, "Enter a valid email");
        assert.equal(error.retryAfter, 300);
        return true;
    });
});

test("unexpected HTML and invalid JSON do not masquerade as a valid API response", async () => {
    for (const response of [new Response("<html>Sign in</html>", {headers: {"Content-Type": "text/html"}}),
        new Response("{broken", {headers: {"Content-Type": "application/json"}}), json("invalid primitive")]) {
        const client = Core.createClient({fetch: async () => response, storage: null, now: () => NOW});
        await assert.rejects(client.request("/api/properties/public/property-1", {auth: false}), {status: 502});
    }
});

test("caller cancellation aborts fetch without clearing authentication", async () => {
    const client = Core.createClient({fetch: (path, init) => new Promise((resolve, reject) => {
        init.signal.addEventListener("abort", () => reject(Object.assign(new Error("aborted"), {name: "AbortError"})));
    }), storage: null, now: () => NOW});
    client.setSession(login());
    const controller = new AbortController();
    const request = client.request("/api/tenant/customer/account", {signal: controller.signal});
    controller.abort();
    await assert.rejects(request, {name: "AbortError"});
    assert.ok(client.getSession());
});

test("already-aborted requests never reach the API", async () => {
    let calls = 0;
    const client = Core.createClient({fetch: async () => { calls++; return json({}); }, storage: null, now: () => NOW});
    const controller = new AbortController();
    controller.abort();
    await assert.rejects(client.request("/api/properties/public/property-1", {auth: false, signal: controller.signal}), {name: "AbortError"});
    assert.equal(calls, 0);
});

test("timeout aborts at most 12 seconds, clears its timer, and permits retry", async () => {
    let callback;
    let delay;
    let cleared = false;
    const client = Core.createClient({fetch: (path, init) => new Promise((resolve, reject) => {
        init.signal.addEventListener("abort", () => reject(Object.assign(new Error("aborted"), {name: "AbortError"})));
    }), storage: null, now: () => NOW, timeoutMs: 99999,
    setTimeout: (fn, ms) => { callback = fn; delay = ms; return 7; },
    clearTimeout: id => { assert.equal(id, 7); cleared = true; }});
    const request = client.request("/api/properties/public/property-1", {auth: false});
    assert.equal(delay, 12000);
    callback();
    await assert.rejects(request, {name: "TimeoutError", status: 0});
    assert.ok(cleared);
});

test("password validation uses UTF-8 bytes and validates confirmation", () => {
    assert.equal(Core.validatePassword("abcdefgh", "abcdefgh"), null);
    assert.match(Core.validatePassword("short"), /8 characters/);
    assert.match(Core.validatePassword("abcdefgh", "different"), /do not match/);
    assert.equal(Core.validatePassword("é".repeat(36)), null);
    assert.match(Core.validatePassword("é".repeat(37)), /72 UTF-8 bytes/);
    assert.equal(Core.normalizeEmail("  Example@Mail.TEST  "), "example@mail.test");
});

test("booking payloads normalize dates and exclude attacker-supplied identity and price", () => {
    const payload = Core.bookingPayload(booking({customerId: "someone-else", landlordId: "x", nightlyPrice: 1}), NOW);
    assert.deepEqual(payload, {
        requestId: KEY, propertyId: "property-1", stayType: "DAILY",
        startsAt: "2026-12-11T10:00:00.000Z", endsAt: "2026-12-12T10:00:00.000Z",
        guests: 2, note: "Late arrival"
    });
});

test("booking validation rejects invalid duration, past dates, impossible counts and identifiers", () => {
    for (const changes of [
        {propertyId: "../property"}, {stayType: "FREE"}, {requestId: "no-uuid"},
        {startsAt: "2026-12-01T10:00:00Z"}, {startsAt: "2028-12-11T10:00:00Z", endsAt: "2028-12-12T10:00:00Z"},
        {startsAt: "2026-12-11"}, {endsAt: "2026-12-11T09:59:59Z"},
        {startsAt: "2027-02-30T10:00:00Z", endsAt: "2027-03-03T10:00:00Z"},
        {startsAt: "2026-12-11T24:00:00Z"},
        {endsAt: "2027-02-01T10:00:00Z"}, {stayType: "HOURLY", endsAt: "2026-12-12T10:00:01Z"},
        {guests: 0}, {guests: 21}, {guests: 1.5}, {note: "x".repeat(1001)}
    ]) assert.throws(() => Core.bookingPayload(booking(changes), NOW), undefined, JSON.stringify(changes));
});

test("brief clock skew tolerance and exact duration boundaries remain valid", () => {
    const payload = Core.bookingPayload(booking({startsAt: "2026-12-10T09:59:00Z"}), NOW);
    assert.equal(payload.startsAt, "2026-12-10T09:59:00.000Z");
    assert.ok(Core.bookingPayload(booking({stayType: "HOURLY"}), NOW));
    assert.ok(Core.bookingPayload(booking({endsAt: "2027-01-11T10:00:00Z"}), NOW));
});

test("support payload validation preserves only the customer message contract", () => {
    assert.deepEqual(Core.supportPayload({requestId: KEY, subject: "  Booking issue ",
        message: "  Please review my request.  ", customerId: "other", status: "RESOLVED"}), {
        requestId: KEY, subject: "Booking issue", message: "Please review my request."
    });
    assert.throws(() => Core.supportPayload({requestId: KEY, subject: "Bad", message: "x".repeat(12)}));
    assert.throws(() => Core.supportPayload({requestId: KEY, subject: "Valid subject", message: "x".repeat(2001)}));
});

test("an identical retry reuses its request key; edited details or a completed form get a new key", () => {
    const keys = Core.createIdempotencyKeyStore({crypto: webcrypto});
    const first = keys.keyFor({subject: "Help", message: "Message"});
    assert.equal(keys.keyFor({message: "Message", subject: "Help", requestId: "ignored"}), first);
    const second = keys.keyFor({subject: "Help", message: "Changed"});
    assert.notEqual(second, first);
    keys.clear();
    assert.notEqual(keys.keyFor({subject: "Help", message: "Changed"}), second);
});

test("request IDs use cryptographic randomness and fail closed without it", () => {
    assert.match(Core.newRequestId(webcrypto), /^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/);
    assert.match(Core.newRequestId({getRandomValues: array => webcrypto.getRandomValues(array)}),
        /^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/);
    assert.throws(() => Core.newRequestId({}), /Secure request identifiers/);
});

test("customer auth client rejects every legacy shared auth path without sending a request", async () => {
    let calls = 0;
    const client = Core.createClient({fetch: async () => { calls++; return json({}); }, storage: null});
    for (const path of ["/api/auth/login", "/api/users/register", "/api/auth/request-otp",
        "/api/auth/verify-otp", "/api/auth/forgot-password/request-otp", "/api/auth/forgot-password/reset",
        "/api/auth/host/email/login"]) {
        await assert.rejects(client.request(path, {auth: false, method: "POST", body: {}}));
    }
    assert.equal(calls, 0);
});

test("customer login rejects role hints and never reflects unexpected error payloads", async () => {
    for (const [status, body] of [[401, {message: "Host exists", role: "LANDLORD", accessToken: "not-a-customer-token"}],
        [404, {message: "No account"}], [403, {message: "Use landlord login"}]]) {
        const client = Core.createClient({fetch: async () => json(body, status), storage: null});
        await assert.rejects(client.request("/api/auth/customer/login", {auth: false, method: "POST", body: {}}),
            {message: Core.CUSTOMER_LOGIN_ERROR, status});
        assert.equal(client.getSession(), null);
    }
});

test("only the recognized contact verification message is preserved after valid customer credentials", async () => {
    const message = "Verify your email and phone before signing in.";
    const client = Core.createClient({fetch: async () => json({message}, 403), storage: null});
    await assert.rejects(client.request("/api/auth/customer/login", {auth: false, method: "POST", body: {}}), {status: 403, message});
    assert.equal(client.getSession(), null);
});
