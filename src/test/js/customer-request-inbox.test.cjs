"use strict";

const {test} = require("node:test");
const assert = require("node:assert/strict");
const Inbox = require("../../main/resources/static/js/customer-request-inbox.js");

class Element {
    constructor(tag, document) {
        this.tagName = tag.toUpperCase();
        this.ownerDocument = document;
        this.children = [];
        this.parentNode = null;
        this.events = new Map();
        this.attributes = new Map();
        this.className = "";
        this.hidden = false;
        this.disabled = false;
        this.value = "";
        this.open = false;
        this._text = "";
        this.classList = {toggle: (value, enabled) => {
            const values = new Set(this.className.split(/\s+/).filter(Boolean));
            if (enabled) values.add(value); else values.delete(value);
            this.className = [...values].join(" ");
        }};
    }
    set textContent(value) { this._text = String(value); this.replaceChildren(); }
    get textContent() { return this._text + this.children.map(item => item.textContent).join(""); }
    setAttribute(name, value) { this.attributes.set(name, String(value)); }
    getAttribute(name) { return this.attributes.get(name) ?? null; }
    appendChild(node) { node.remove(); this.children.push(node); node.parentNode = this; return node; }
    remove() {
        if (!this.parentNode) return;
        const siblings = this.parentNode.children;
        siblings.splice(siblings.indexOf(this), 1);
        this.parentNode = null;
    }
    replaceChildren(...nodes) {
        for (const child of [...this.children]) child.remove();
        for (const child of nodes) this.appendChild(child);
    }
    replaceWith(node) {
        const parent = this.parentNode;
        const index = parent.children.indexOf(this);
        node.remove();
        parent.children[index] = node;
        node.parentNode = parent;
        this.parentNode = null;
    }
    contains(node) { return node === this || this.children.some(child => child.contains(node)); }
    querySelectorAll(selector) {
        const result = [];
        for (const child of this.children) {
            if ((selector.startsWith(".") && child.className.split(/\s+/).includes(selector.slice(1))) ||
                    (!selector.startsWith(".") && child.tagName === selector.toUpperCase())) result.push(child);
            result.push(...child.querySelectorAll(selector));
        }
        return result;
    }
    querySelector(selector) { return this.querySelectorAll(selector)[0] || null; }
    addEventListener(type, handler) {
        const values = this.events.get(type) || [];
        values.push(handler);
        this.events.set(type, values);
    }
    removeEventListener(type, handler) {
        this.events.set(type, (this.events.get(type) || []).filter(item => item !== handler));
    }
    emit(type, data = {}) {
        for (const handler of this.events.get(type) || []) handler({preventDefault() {}, ...data});
    }
    click() { if (!this.disabled) this.emit("click"); }
    focus() { this.ownerDocument.activeElement = this; }
}

const booking = (overrides = {}) => ({id: "request-1", revision: 0,
    status: "REQUESTED", requesterName: "Customer A", propertyName: "OnlyRooms Hotel",
    stayType: "DAILY", startsAt: "2027-01-10T12:00:00Z", endsAt: "2027-01-11T12:00:00Z",
    createdAt: "2027-01-01T12:00:00Z", guests: 2, note: "Arrival after noon", ...overrides});
const support = (overrides = {}) => ({id: "support-1", revision: 0, status: "OPEN",
    requesterName: "Customer A", subject: "Booking help", message: "Please help with the request.",
    createdAt: "2027-01-01T12:00:00Z", replies: [], ...overrides});
const page = (items = [], number = 0, total = items.length) => ({items, page: number,
    size: 10, totalElements: total, totalPages: total ? Math.ceil(total / 10) : 0});
const response = (data, status = 200) => ({ok: status >= 200 && status < 300, status,
    json: async () => data});
const flush = async () => { for (let i = 0; i < 12; i++) await Promise.resolve(); };

function setup(role = "ADMIN") {
    let time = 0;
    let serial = 0;
    const timers = new Map();
    const calls = [];
    const replies = [];
    const broadcasts = [];
    let token = "own-token";
    let expired = 0;
    const events = new Element("document", null);
    const document = {hidden: false,
        createElement: tag => new Element(tag, document),
        addEventListener: events.addEventListener.bind(events),
        removeEventListener: events.removeEventListener.bind(events)};
    const container = document.createElement("section");
    const channels = [];
    const env = {
        document, AbortController,
        performance: {now: () => time},
        setTimeout(callback, delay) {
            const id = ++serial;
            timers.set(id, {callback, at: time + delay});
            return id;
        },
        clearTimeout(id) { timers.delete(id); },
        fetch: (url, init) => {
            calls.push({url, init});
            const reply = replies.shift();
            return typeof reply === "function" ? reply(url, init) :
                Promise.resolve(reply || response(page()));
        },
        BroadcastChannel: class {
            constructor(name) { this.name = name; this.listeners = []; this.closed = false; channels.push(this); }
            addEventListener(type, callback) { if (type === "message") this.listeners.push(callback); }
            postMessage(data) { broadcasts.push(data); }
            close() { this.closed = true; }
        }
    };
    const api = Inbox.create({container, getToken: () => token, role,
        onAuthExpired: () => expired++}, env);
    async function tick(ms) {
        const target = time + ms;
        for (let count = 0; count < 1000; count++) {
            const next = [...timers].filter(([, value]) => value.at <= target)
                .sort((a, b) => a[1].at - b[1].at)[0];
            if (!next) { time = target; await flush(); return; }
            time = next[1].at;
            timers.delete(next[0]);
            next[1].callback();
            await flush();
        }
        throw new Error("Timer loop did not settle.");
    }
    const findButton = text => container.querySelectorAll("button").find(item => item.textContent === text);
    function open() { const node = container.querySelector("details"); node.open = true; node.emit("toggle"); return node; }
    function notify(data = "changed") {
        for (const channel of channels) if (!channel.closed) for (const callback of channel.listeners) callback({data});
    }
    function hidden(value) { document.hidden = value; events.emit("visibilitychange"); }
    return {api, container, document, env, calls, replies, broadcasts, channels, tick, open,
        findButton, notify, hidden, setToken: value => { token = value; }, expired: () => expired};
}

test("collapsed inbox makes no requests; fallback runs only while open and visible", async () => {
    const f = setup();
    f.api.start();
    await f.tick(60000);
    assert.equal(f.calls.length, 0);
    const panel = f.open();
    await f.tick(100);
    assert.equal(f.calls.length, 1);
    await f.tick(20100);
    assert.equal(f.calls.length, 2);
    f.hidden(true);
    await f.tick(60000);
    assert.equal(f.calls.length, 2);
    f.hidden(false);
    await f.tick(100);
    assert.equal(f.calls.length, 3);
    panel.open = false;
    panel.emit("toggle");
    await f.tick(60000);
    assert.equal(f.calls.length, 3);
    f.api.stop();
});

test("notifications coalesce and keep one follow-up when a read is already running", async () => {
    const f = setup();
    let finish;
    f.replies.push(() => new Promise(resolve => { finish = resolve; }));
    f.api.start();
    f.open();
    await f.tick(100);
    for (let i = 0; i < 50; i++) f.notify();
    await f.tick(1000);
    assert.equal(f.calls.length, 1);
    finish(response(page()));
    await flush();
    await f.tick(100);
    assert.equal(f.calls.length, 2);
    await f.tick(1000);
    assert.equal(f.calls.length, 2);
    f.api.stop();
});

test("unchanged payloads keep card DOM identity and start is idempotent", async () => {
    const f = setup();
    f.replies.push(response(page([booking()])), response(page([booking()])));
    f.api.start();
    f.open();
    await f.tick(100);
    const card = f.container.querySelector(".or-inbox-card");
    f.api.start();
    f.notify();
    await f.tick(500);
    assert.equal(f.calls.length, 2);
    assert.equal(f.container.querySelector(".or-inbox-card"), card);
    assert.equal(f.container.querySelectorAll(".or-request-inbox").length, 1);
    f.api.stop();
});

test("landlord requests use their supplied bearer token and cannot access support UI", async () => {
    const f = setup("LANDLORD");
    f.api.start();
    f.open();
    await f.tick(100);
    assert.equal(f.findButton("Support"), undefined);
    assert.equal(f.calls[0].url, "/api/landlord/customer-requests/booking-requests?page=0&size=10");
    assert.equal(f.calls[0].init.headers.Authorization, "Bearer own-token");
    assert.equal(f.calls[0].init.credentials, "omit");
    assert.equal(f.calls[0].init.redirect, "error");
    assert.equal(f.calls[0].init.cache, "no-store");
    f.api.stop();
});

test("an old session response cannot populate a newly started inbox", async () => {
    const f = setup();
    let finish;
    f.replies.push(() => new Promise(resolve => { finish = resolve; }));
    f.api.start();
    f.open();
    await f.tick(100);
    f.setToken("new-token");
    f.api.start();
    finish(response(page([booking({propertyName: "PRIVATE OLD SESSION"})])));
    await flush();
    assert.equal(f.container.textContent.includes("PRIVATE OLD SESSION"), false);
    assert.equal(f.calls[0].init.signal.aborted, true);
    f.api.stop();
    assert.equal(f.channels.every(item => item.closed), true);
});

test("support reply drafts survive notifications and polling until explicitly cancelled", async () => {
    const f = setup();
    f.replies.push(response(page()), response(page([support()])), response(page([support({revision: 1})])));
    f.api.start();
    f.open();
    await f.tick(100);
    f.findButton("Support").click();
    await f.tick(500);
    f.findButton("Reply").click();
    const input = f.container.querySelector("textarea");
    input.value = "Reply in progress";
    f.notify();
    await f.tick(65000);
    assert.equal(f.calls.length, 2);
    assert.equal(f.container.querySelector("textarea"), input);
    assert.equal(input.value, "Reply in progress");
    f.findButton("Cancel").click();
    await f.tick(100);
    assert.equal(f.calls.length, 3);
    assert.equal(f.container.querySelector("textarea"), null);
    f.api.stop();
});

test("support writes include expectedRevision and broadcast only invalidation after confirmation", async () => {
    const f = setup();
    f.replies.push(response(page()), response(page([support({revision: 4})])),
        response(support({revision: 5, status: "RESOLVED", replies: [
            {message: "Please check your request history.", occurredAt: "2027-01-02T12:00:00Z", status: "RESOLVED"}
        ]})));
    f.api.start();
    f.open();
    await f.tick(100);
    f.findButton("Support").click();
    await f.tick(500);
    f.findButton("Reply").click();
    f.container.querySelector("textarea").value = " Please check your request history. ";
    f.container.querySelector("form").emit("submit");
    await flush();
    const write = f.calls[2];
    assert.equal(write.url, "/api/admin/customer-requests/support-requests/support-1");
    assert.equal(write.init.method, "PATCH");
    assert.deepEqual(JSON.parse(write.init.body), {expectedRevision: 4, status: "RESOLVED",
        reply: "Please check your request history."});
    assert.deepEqual(f.broadcasts, ["changed"]);
    assert.equal(f.container.querySelector("textarea"), null);
    assert.match(f.container.textContent, /Resolved/);
    f.api.stop();
});

test("conflicting support updates keep the draft but prevent blind resubmission", async () => {
    const f = setup();
    f.replies.push(response(page()), response(page([support()])), response({message: "Changed."}, 409));
    f.api.start();
    f.open();
    await f.tick(100);
    f.findButton("Support").click();
    await f.tick(500);
    f.findButton("Reply").click();
    const input = f.container.querySelector("textarea");
    input.value = "Keep my reply";
    f.container.querySelector("form").emit("submit");
    await flush();
    assert.equal(f.container.querySelector("textarea"), input);
    assert.equal(input.value, "Keep my reply");
    assert.equal(f.findButton("Send reply").disabled, true);
    assert.equal(f.findButton("Cancel").disabled, false);
    assert.deepEqual(f.broadcasts, []);
    f.api.stop();
});

test("401 clears private rows, stops polling, and reports auth expiry once", async () => {
    const f = setup();
    f.replies.push(response({message: "Unauthorized"}, 401));
    f.api.start();
    f.open();
    await f.tick(100);
    assert.equal(f.expired(), 1);
    assert.equal(f.container.children.length, 0);
    await f.tick(60000);
    assert.equal(f.calls.length, 1);
});

test("customer-supplied names and notes stay text and malformed pages are rejected", async () => {
    const f = setup();
    const unsafe = "<img src=x onerror=alert(1)>";
    f.replies.push(response(page([booking({propertyName: unsafe, note: unsafe})])));
    f.api.start();
    f.open();
    await f.tick(100);
    assert.equal(f.container.querySelectorAll("img").length, 0);
    assert.equal(f.container.querySelector("h4").textContent, unsafe);
    assert.throws(() => Inbox.validatePage(page([booking(), booking()]), 0, "bookings"));
    assert.throws(() => Inbox.validatePage(page([booking({id: undefined})]), 0, "bookings"));
    assert.throws(() => Inbox.validatePage({...page(), page: 1}, 0, "bookings"));
    f.api.stop();
});
