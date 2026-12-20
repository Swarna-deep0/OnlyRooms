"use strict";
const {test} = require("node:test");
const assert = require("node:assert/strict");
const Applications = require("../../main/resources/static/js/admin-host-applications.js");

class Element {
    constructor(tag, document) {
        this.tagName = tag.toUpperCase(); this.ownerDocument = document;
        this.children = []; this.parentNode = null; this.events = new Map();
        this.attributes = new Map(); this.className = ""; this._text = "";
        this.hidden = false; this.disabled = false; this.open = false; this.value = "";
        this.classList = {toggle: (name, enabled) => {
            const classes = new Set(this.className.split(/\s+/).filter(Boolean));
            if (enabled) classes.add(name); else classes.delete(name);
            this.className = [...classes].join(" ");
        }};
    }
    set textContent(value) { this._text = String(value); this.replaceChildren(); }
    get textContent() { return this._text + this.children.map(child => child.textContent).join(""); }
    setAttribute(name, value) { this.attributes.set(name, String(value)); }
    appendChild(child) { child.remove(); child.parentNode = this; this.children.push(child); return child; }
    insertBefore(child, before) {
        child.remove(); child.parentNode = this;
        const index = before ? this.children.indexOf(before) : this.children.length;
        this.children.splice(index, 0, child); return child;
    }
    remove() {
        if (this.parentNode) this.parentNode.children.splice(this.parentNode.children.indexOf(this), 1);
        this.parentNode = null;
    }
    replaceChildren(...children) { for (const child of [...this.children]) child.remove(); children.forEach(child => this.appendChild(child)); }
    addEventListener(type, fn) { const values = this.events.get(type) || []; values.push(fn); this.events.set(type, values); }
    emit(type) { for (const fn of this.events.get(type) || []) fn({preventDefault() {}}); }
    click() { if (!this.disabled) this.emit("click"); }
    focus() { this.ownerDocument.activeElement = this; }
    querySelectorAll(selector) {
        return this.children.flatMap(child => [
            ...((selector.startsWith(".") ? child.className.split(/\s+/).includes(selector.slice(1)) :
                child.tagName === selector.toUpperCase()) ? [child] : []), ...child.querySelectorAll(selector)
        ]);
    }
    querySelector(selector) { return this.querySelectorAll(selector)[0] || null; }
}

const item = (overrides = {}) => ({id: "application-1", revision: 0, landlordId: "owner-1",
    fullName: "Host One", landlordType: "HOTEL_OWNER", address: "12 Main Road", city: "Kolkata",
    state: "West Bengal", postalCode: "700001", status: "PENDING", submittedAt: "2026-12-10T12:00:00Z", ...overrides});
const page = (items = [item()], overrides = {}) => ({items, page: 0, size: 10, totalElements: items.length,
    totalPages: items.length ? 1 : 0, ...overrides});
const response = (data, status = 200) => ({status, ok: status >= 200 && status < 300, json: async () => data});
const flush = async () => { for (let n = 0; n < 16; n++) await Promise.resolve(); };

function setup(options = {}) {
    const calls = [], replies = [], timers = new Map();
    let clock = 0, serial = 0, token = "admin-token", expired = 0, reviewed = 0, callback = null;
    const document = {hidden: false, createElement: tag => new Element(tag, document)};
    const container = document.createElement("section");
    const env = {document, AbortController,
        setTimeout(fn, delay) { const id = ++serial; timers.set(id, {fn, due: clock + delay}); return id; },
        clearTimeout(id) { timers.delete(id); },
        fetch(url, init) {
            calls.push({url, init});
            const next = replies.shift();
            return typeof next === "function" ? next(url, init) : Promise.resolve(next ||
                response(url.endsWith("/capabilities") ? {enabled: true, mode: "DEMO_MANUAL_REVIEW"} : page()));
        },
        OnlyRoomsDiscoveryRefresh: {subscribe(fn) { callback = fn; return () => { callback = null; }; }}
    };
    const api = Applications.create({container, getToken: () => token,
        onAuthExpired: () => expired++, onReviewed: () => reviewed++, ...options}, env);
    async function tick(ms = 100) {
        const end = clock + ms;
        for (let i = 0; i < 1000; i++) {
            const next = [...timers].filter(([, t]) => t.due <= end).sort((a, b) => a[1].due - b[1].due)[0];
            if (!next) { clock = end; await flush(); return; }
            clock = next[1].due; timers.delete(next[0]); next[1].fn(); await flush();
        }
        throw new Error("Timer failed to settle");
    }
    const button = label => container.querySelectorAll("button").find(node => node.textContent === label);
    return {api, calls, replies, container, document, button, tick,
        notify() { callback?.(); }, setToken(value) { token = value; },
        expired: () => expired, reviewed: () => reviewed};
}

test("host review is protected by bearer requests and no credentials or token URLs", async () => {
    const f = setup(); await f.api.start(); await f.tick();
    assert.equal(f.calls.length, 2);
    assert.equal(f.calls[1].url, "/api/admin/host-applications?page=0&size=10");
    for (const {url, init} of f.calls) {
        assert.equal(init.headers.Authorization, "Bearer admin-token");
        assert.equal(init.credentials, "omit"); assert.equal(init.cache, "no-store");
        assert.equal(init.redirect, "error"); assert.ok(!url.includes("admin-token"));
    }
    assert.ok(f.container.textContent.includes("Host One"));
});

test("disabled demo capabilities do not display or fetch a host review queue", async () => {
    const f = setup(); f.replies.push(response({enabled: false}));
    await f.api.start(); await f.tick(100000);
    assert.equal(f.calls.length, 1); assert.equal(f.container.children.length, 0);
});

test("repeated refresh notifications coalesce and identical results preserve card nodes", async () => {
    const f = setup(); await f.api.start(); await f.tick();
    const card = f.container.querySelector("article");
    for (let n = 0; n < 30; n++) f.notify();
    await f.tick(); assert.equal(f.calls.length, 3);
    assert.equal(f.container.querySelector("article"), card);
    await f.tick(60000); assert.equal(f.calls.length, 3, "no extra independent polling interval");
});

test("hidden dashboard and collapsed queue make no background reads", async () => {
    const f = setup(); await f.api.start(); await f.tick();
    f.document.hidden = true; f.notify(); await f.tick(); assert.equal(f.calls.length, 2);
    f.document.hidden = false; const panel = f.container.querySelector("details");
    panel.open = false; f.notify(); await f.tick(); assert.equal(f.calls.length, 2);
    panel.open = true; panel.emit("toggle"); await f.tick(); assert.equal(f.calls.length, 3);
});

test("approval sends captured revision and waits for confirmed application response", async () => {
    const f = setup(); await f.api.start(); await f.tick();
    f.replies.push(response(item({revision: 1, status: "APPROVED"})), response(page([])));
    const approve = f.button("Approve host"); approve.click();
    assert.equal(approve.disabled, true);
    await flush(); assert.equal(f.reviewed(), 1);
    assert.deepEqual(JSON.parse(f.calls[2].init.body), {expectedRevision: 0});
    assert.equal(f.calls[2].url, "/api/admin/host-applications/application-1/approve");
    assert.equal(f.calls[2].init.method, "PATCH");
    await f.tick(); assert.equal(f.container.querySelector("article"), null);
});

test("rejection preserves its draft during external invalidations and submits a reason", async () => {
    const f = setup(); await f.api.start(); await f.tick();
    f.button("Reject").click(); const input = f.container.querySelector("textarea"); input.value = "Incorrect host address";
    f.notify(); await f.tick(); assert.equal(f.calls.length, 2);
    assert.equal(f.container.querySelector("textarea"), input);
    f.replies.push(response(item({revision: 1, status: "REJECTED"})), response(page([])));
    f.container.querySelector("form").emit("submit"); await flush();
    assert.deepEqual(JSON.parse(f.calls[2].init.body), {expectedRevision: 0, reason: "Incorrect host address"});
    await f.tick(); assert.equal(f.container.querySelector("textarea"), null);
});

test("invalid rejection makes no write; a conflicting decision must be reloaded", async () => {
    const f = setup(); await f.api.start(); await f.tick(); f.button("Reject").click();
    const input = f.container.querySelector("textarea"); input.value = "bad";
    f.container.querySelector("form").emit("submit"); await flush(); assert.equal(f.calls.length, 2);
    input.value = "Incorrect address"; f.replies.push(response({message: "Application changed. Cancel and reload."}, 409));
    f.container.querySelector("form").emit("submit"); await flush();
    assert.equal(f.button("Confirm rejection").disabled, true);
    assert.equal(f.button("Cancel").disabled, false);
    f.replies.push(response(page([]))); f.button("Cancel").click(); await f.tick();
    assert.equal(f.container.querySelector("article"), null);
});

test("conflicting and unconfirmed approvals stay disabled until an authoritative read completes", async () => {
    for (const decision of [
        response({message: "Already reviewed"}, 409),
        response(item({revision: 0, status: "APPROVED"})),
        response({message: "Review storage unavailable"}, 503)
    ]) {
        const f = setup(); await f.api.start(); await f.tick();
        let finishRead;
        f.replies.push(decision, () => new Promise(resolve => { finishRead = resolve; }));
        const approve = f.button("Approve host");
        approve.click(); await flush();
        assert.equal(approve.disabled, true, "old decision must not be retried before the queued read");
        assert.equal(f.button("Reject").disabled, true);
        approve.click(); assert.equal(f.calls.length, 3);
        await f.tick();
        assert.equal(approve.disabled, true, "an in-flight read is not confirmation");
        finishRead(response(page())); await flush();
        assert.equal(f.button("Approve host").disabled, false);
        assert.equal(f.reviewed(), 0);
    }
});

test("an unconfirmed approval stays blocked when reconciliation fails and can be refreshed", async () => {
    const f = setup(); await f.api.start(); await f.tick();
    f.replies.push(() => Promise.reject(new Error("Connection lost during review")),
        () => Promise.reject(new Error("Read unavailable")));
    f.button("Approve host").click(); await flush(); await f.tick();
    assert.equal(f.button("Approve host").disabled, true);
    assert.equal(f.button("Reject").disabled, true);
    assert.equal(f.button("Refresh applications").disabled, false);
    f.replies.push(response(page([]))); f.button("Refresh applications").click(); await f.tick();
    assert.equal(f.container.querySelector("article"), null);
    assert.equal(f.reviewed(), 0);
});

test("a target host validation denial does not expire the administrator session", async () => {
    const f = setup(); await f.api.start(); await f.tick();
    f.replies.push(response({message: "Verify the host email and phone before approval."}, 403));
    f.button("Approve host").click(); await flush();
    assert.equal(f.expired(), 0);
    assert.equal(f.reviewed(), 0);
    assert.equal(f.container.querySelector("details").hidden, false);
    assert.ok(f.container.textContent.includes("Verify the host email and phone"));
    await f.tick();
    assert.equal(f.calls.at(-1).init.headers.Authorization, "Bearer admin-token");
    assert.equal(f.container.querySelector("details").hidden, false);
});

test("an async audit refresh failure does not undo a confirmed review or create an unhandled rejection", async () => {
    const f = setup({onReviewed: () => Promise.reject(new Error("Audit read failed"))});
    await f.api.start(); await f.tick();
    f.replies.push(response(item({revision: 1, status: "APPROVED"})), response(page([])));
    f.button("Approve host").click(); await flush();
    assert.equal(f.container.querySelector("article"), null);
    assert.ok(f.container.textContent.includes("Host review saved."));
    await f.tick();
    assert.equal(f.calls.filter(call => call.init.method === "PATCH").length, 1);
    assert.equal(f.container.querySelector("article"), null);
});

test("switching administrator sessions aborts an old write without replacing the new queue", async () => {
    const f = setup(); await f.api.start(); await f.tick();
    let finishWrite;
    f.replies.push(() => new Promise(resolve => { finishWrite = resolve; }));
    f.button("Approve host").click(); const pendingWrite = f.calls.at(-1);
    f.setToken("second-admin-token");
    f.replies.push(response({enabled: true}), response(page([item({id: "application-2", fullName: "New queue"})])));
    await f.api.start(); await f.tick();
    assert.equal(pendingWrite.init.signal.aborted, true);
    finishWrite(response(item({revision: 1, status: "APPROVED"}))); await flush();
    assert.ok(f.container.textContent.includes("New queue"));
    assert.ok(!f.container.textContent.includes("Host One"));
    assert.equal(f.button("Approve host").disabled, false);
    assert.equal(f.reviewed(), 0);
    assert.equal(f.calls.at(-1).init.headers.Authorization, "Bearer second-admin-token");
});

test("opening a rejection draft aborts and ignores an older read without replacing its fields", async () => {
    const f = setup(); await f.api.start(); await f.tick();
    let finishRead;
    f.replies.push(() => new Promise(resolve => { finishRead = resolve; }));
    f.notify(); await f.tick(); const pendingRead = f.calls.at(-1);
    f.button("Reject").click(); const input = f.container.querySelector("textarea");
    input.value = "Keep this review draft";
    assert.equal(pendingRead.init.signal.aborted, true);
    f.notify(); finishRead(response(page([item({revision: 1, fullName: "Changed host"})])));
    await flush(); await f.tick();
    assert.equal(f.container.querySelector("textarea"), input);
    assert.equal(input.value, "Keep this review draft");
    assert.ok(!f.container.textContent.includes("Changed host"));
    assert.equal(f.calls.length, 3);
});

test("untrusted host strings are inserted as text, never HTML", async () => {
    const f = setup(); f.replies.push(response({enabled: true}), response(page([item({fullName: "<img src=x onerror=alert(1)>"})])));
    await f.api.start(); await f.tick();
    assert.ok(f.container.textContent.includes("<img src=x onerror=alert(1)>"));
    assert.equal(f.container.querySelector("img"), null);
});

test("logout aborts outstanding reads and ignores responses from the old session", async () => {
    const f = setup(); await f.api.start(); await f.tick();
    let finish;
    f.replies.push(() => new Promise(resolve => { finish = resolve; }));
    f.notify(); await f.tick(); const request = f.calls.at(-1);
    f.api.stop(); assert.equal(request.init.signal.aborted, true);
    finish(response(page([item({fullName: "Stale host"})]))); await flush();
    assert.ok(!f.container.textContent.includes("Stale host"));
    assert.equal(f.container.querySelector("details").hidden, true);
});

test("403 ends host review session instead of retaining unauthorized data", async () => {
    const f = setup(); await f.api.start(); await f.tick();
    f.replies.push(response({message: "Forbidden"}, 403)); f.notify(); await f.tick();
    assert.equal(f.expired(), 1); assert.equal(f.container.querySelector("details").hidden, true);
    assert.equal(f.container.querySelector("article"), null);
});

test("network failure retains current cards and an explicit refresh recovers", async () => {
    const f = setup(); await f.api.start(); await f.tick(); const card = f.container.querySelector("article");
    f.replies.push(() => Promise.reject(new Error("Network unavailable"))); f.notify(); await f.tick();
    assert.equal(f.container.querySelector("article"), card);
    assert.ok(f.container.textContent.includes("Network unavailable"));
    f.button("Refresh applications").click(); await f.tick();
    assert.equal(f.container.querySelector("article"), card);
    assert.ok(!f.container.textContent.includes("Network unavailable"));
});

test("capability read failure can be retried without reloading the page", async () => {
    const f = setup(); f.replies.push(() => Promise.reject(new Error("Offline")));
    await f.api.start(); f.button("Refresh applications").click(); await flush(); await f.tick();
    assert.equal(f.container.querySelector("details").hidden, false);
    assert.ok(f.container.textContent.includes("Host One"));
});

test("page validation rejects duplicate applications and unsafe decision identifiers", () => {
    assert.throws(() => Applications.validatePage(page([item(), item()]), 0));
    assert.throws(() => Applications.validatePage(page([item({id: "../other"})]), 0));
    assert.throws(() => Applications.validatePage(page([item({revision: -1})]), 0));
    assert.throws(() => Applications.validatePage(page([item({status: "APPROVED"})]), 0));
    assert.throws(() => Applications.validatePage(page([], {page: 1}), 0));
});
