"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const {webcrypto} = require("node:crypto");
const Core = require("../../main/resources/static/js/customer-core.js");
const source = fs.readFileSync(path.join(__dirname, "../../main/resources/static/js/customer-account.js"), "utf8");
const NOW = Date.parse("2026-12-10T10:00:00Z");
class FixedDate extends Date { constructor(...args) { super(...(args.length ? args : [NOW])); } static now() { return NOW; } }

// A small behavior-oriented DOM. It deliberately rejects innerHTML writes.
class Element {
    constructor(tag, doc) {
        this.tagName = tag.toUpperCase(); this.ownerDocument = doc;
        this.children = []; this.parentNode = null; this.events = new Map();
        this.attributes = new Map(); this.dataset = {}; this.className = ""; this.id = "";
        this._text = ""; this._value = ""; this.hidden = false; this.disabled = false; this.open = false;
        this.classList = {
            contains: name => this.className.split(/\s+/).includes(name),
            add: name => { this.className = [...new Set([...this.className.split(/\s+/).filter(Boolean), name])].join(" "); },
            remove: name => { this.className = this.className.split(/\s+/).filter(item => item !== name).join(" "); },
            toggle: (name, enabled) => { this.classList[enabled ? "add" : "remove"](name); }
        };
    }
    set innerHTML(value) { throw new Error("Unsafe HTML write: " + value); }
    set textContent(value) { this.replaceChildren(); this._text = String(value); }
    get textContent() { return this._text + this.children.map(child => child.textContent).join(""); }
    set value(value) { this._value = String(value); }
    get value() { return this.tagName === "SELECT" && !this._value ? (this.children[0]?.value || "") : this._value; }
    get isConnected() { return this === this.ownerDocument.body || Boolean(this.parentNode?.isConnected); }
    get elements() {
        const controls = this.querySelectorAll("input,select,textarea,button");
        controls.namedItem = name => controls.find(control => control.name === name) || null;
        return controls;
    }
    append(...nodes) { for (const node of nodes) this.appendChild(node); }
    appendChild(node) { node.remove(); node.parentNode = this; this.children.push(node); return node; }
    remove() {
        if (!this.parentNode) return;
        const siblings = this.parentNode.children;
        siblings.splice(siblings.indexOf(this), 1); this.parentNode = null;
    }
    replaceChildren(...nodes) { this.replaceCount = (this.replaceCount || 0) + 1; for (const child of [...this.children]) child.remove(); this._text = ""; this.append(...nodes); }
    setAttribute(name, value) { this.attributes.set(name, String(value)); }
    getAttribute(name) { return this.attributes.get(name) ?? null; }
    removeAttribute(name) { this.attributes.delete(name); }
    querySelectorAll(selector) {
        const matches = node => selector.split(",").some(part => {
            const clean = part.trim();
            if (clean.startsWith(".")) return node.classList.contains(clean.slice(1));
            if (clean.startsWith("#")) return node.id === clean.slice(1);
            if (clean === "input:not([readonly])") return node.tagName === "INPUT" && !node.readOnly;
            return node.tagName === clean.toUpperCase();
        });
        const results = [];
        for (const child of this.children) {
            if (matches(child)) results.push(child);
            results.push(...child.querySelectorAll(selector));
        }
        return results;
    }
    querySelector(selector) { return this.querySelectorAll(selector)[0] || null; }
    addEventListener(type, fn) { const all = this.events.get(type) || []; all.push(fn); this.events.set(type, all); }
    async fire(type, extra = {}) {
        const event = {target: this, preventDefault() {}, stopPropagation() {}, ...extra};
        await Promise.all((this.events.get(type) || []).map(fn => fn(event)));
    }
    async click() { if (!this.disabled) await this.fire("click"); }
    reportValidity() {
        if (this.tagName === "FORM") return this.elements.every(control => control.reportValidity());
        if (this.disabled) return true;
        if (this.required && !this.value) return false;
        if (this.pattern && this.value && !(new RegExp("^(?:" + this.pattern + ")$")).test(this.value)) return false;
        return true;
    }
    focus() { this.ownerDocument.activeElement = this; }
    showModal() { this.open = true; }
    close() { this.open = false; return this.fire("close"); }
    getBoundingClientRect() { return {left: 0, right: 500, top: 0, bottom: 600}; }
    insertAdjacentElement(position, node) {
        assert.equal(position, "afterend"); node.remove();
        const siblings = this.parentNode.children;
        siblings.splice(siblings.indexOf(this) + 1, 0, node); node.parentNode = this.parentNode;
    }
}

const challenge = {challengeId: "37ae2e92-629d-445c-a125-091a40d2d1ed", expiresIn: 300, resendAfter: 60, delivery: "CONSOLE"};
const login = (id = "tenant-1", role = "TENANT") => ({
    accessToken: "token-" + id, tokenType: "Bearer", expiresIn: 3600, userId: id, role, fullName: "Customer"
});
const profile = (id = "tenant-1") => ({id, role: "TENANT", fullName: "Customer " + id,
    email: id + "@example.test", phone: "9876543210", emailVerified: true, phoneVerified: true});
const property = {id: "property-1", propertyName: "OnlyRooms Hotel", address: "Park Street", city: "Kolkata",
    dailyStayAvailable: true, hourlyStayAvailable: true, nightlyPrice: 1800};
const json = (value, status = 200) => new Response(JSON.stringify(value), {status, headers: {"Content-Type": "application/json"}});
const tick = async () => { await new Promise(setImmediate); await new Promise(setImmediate); };

function fixture({signedIn = false, route} = {}) {
    const doc = {events: new Map(), hidden: false};
    doc.createElement = tag => new Element(tag, doc);
    doc.body = new Element("body", doc);
    doc.activeElement = doc.body;
    doc.addEventListener = (name, fn) => {
        const listeners = doc.events.get(name) || [];
        listeners.push(fn); doc.events.set(name, listeners);
    };
    doc.removeEventListener = (name, fn) => doc.events.set(name, (doc.events.get(name) || []).filter(value => value !== fn));
    doc.getElementById = id => doc.body.id === id ? doc.body : doc.body.querySelector("#" + id);
    const account = doc.createElement("button"); account.id = "accountBtn";
    const map = doc.createElement("div"); map.id = "map";
    const details = doc.createElement("button"); details.id = "viewHotelDetailsBtn";
    const bookingButton = doc.createElement("button"); bookingButton.id = "requestBookingBtn";
    doc.body.append(account, map, details, bookingButton);
    const calls = []; const broadcasts = []; const data = new Map();
    const timers = new Map();
    let timerId = 0;
    let elapsed = 0;
    const schedule = (fn, delay, interval = false) => {
        const id = ++timerId;
        timers.set(id, {fn, due: elapsed + delay, delay, interval});
        return id;
    };
    const storage = {getItem: key => data.get(key) || null, setItem: (key, value) => data.set(key, value), removeItem: key => data.delete(key)};
    let client;
    const browserCore = {...Core,
        createIdempotencyKeyStore: () => Core.createIdempotencyKeyStore({crypto: webcrypto}),
        createClient(options) {
            client = Core.createClient({...options, storage, now: () => NOW + elapsed,
                fetch: async (url, init) => {
                    const call = {url, method: init.method, body: init.body ? JSON.parse(init.body) : null, signal: init.signal};
                    calls.push(call);
                    if (route) {
                        const result = await route(call);
                        if (result !== undefined) return result;
                    }
                    if (url === "/api/auth/customer/phone/request") return json(challenge);
                    if (url === "/api/auth/customer/phone/verify") return json(login());
                    if (url === "/api/tenant/customer/logout") return new Response(null, {status: 204});
                    if (url === "/api/tenant/customer/profile") return json({fullName: "Customer", phone: "9876543210", contactEmail: "", whatsappOptIn: false});
                    if (url === "/api/tenant/customer/account") return json(profile());
                    if (url === "/api/properties/public/property-1") return json(property);
                    if (url.includes("?page=")) return json({items: [], totalPages: 0});
                    if (init.method === "POST" && url === "/api/tenant/customer/booking-requests") {
                        return json({id: "booking-1", propertyId: "property-1", status: "REQUESTED"});
                    }
                    return json({message: "Done"});
                }});
            if (signedIn) client.setSession(login());
            return client;
        }
    };
    const channels = new Set();
    class Channel {
        constructor(name) { this.name = name; this.listeners = []; this.closed = false; channels.add(this); }
        addEventListener(name, listener) { if (name === "message") this.listeners.push(listener); }
        postMessage(value) {
            broadcasts.push({channel: this.name, value});
            for (const other of channels) {
                if (other !== this && other.name === this.name) other.listeners.forEach(fn => fn({data: value}));
            }
        }
        close() { this.closed = true; channels.delete(this); }
    }
    const rootEvents = new Map();
    const root = {
        document: doc, OnlyRoomsCustomerCore: browserCore,
        addEventListener(name, fn) { rootEvents.set(name, fn); },
        setTimeout: (fn, delay) => schedule(fn, delay), clearTimeout: id => timers.delete(id),
        setInterval: (fn, delay) => schedule(fn, delay, true), clearInterval: id => timers.delete(id)
    };
    vm.runInNewContext(source, {window: root, globalThis: root, AbortController, BroadcastChannel: Channel,
        Date: class extends FixedDate { static now() { return NOW + elapsed; } }, Intl, console, setTimeout, clearTimeout});
    return {
        app: root.OnlyRoomsCustomerAccount, client, doc, calls, broadcasts, map, account, data, timers, channels,
        dialog: () => doc.getElementById("onlyroomsCustomerDialog"),
        title: () => doc.getElementById("onlyroomsCustomerTitle")?.textContent,
        notice: () => doc.body.querySelector(".or-notice")?.textContent,
        forms: () => doc.body.querySelectorAll("form"),
        buttons: () => doc.body.querySelectorAll("button"),
        findButton(text) { return this.buttons().find(button => button.textContent === text); },
        fill(form, values) { for (const [name, value] of Object.entries(values)) form.elements.namedItem(name).value = value; },
        async advance(ms) {
            const target = elapsed + ms;
            let count = 0;
            while (true) {
                const next = [...timers].filter(([, task]) => task.due <= target).sort((a, b) => a[1].due - b[1].due)[0];
                if (!next) break;
                if (++count > 1000) throw new Error("Unexpected timer loop");
                const [id, task] = next;
                elapsed = task.due;
                if (task.interval) task.due += task.delay;
                else timers.delete(id);
                task.fn(); await tick();
            }
            elapsed = target;
            await tick();
        },
        changed(value = "changed") { for (const channel of channels) channel.listeners.forEach(fn => fn({data: value})); },
        async visibility(hidden) { doc.hidden = hidden; for (const fn of doc.events.get("visibilitychange") || []) fn(); await tick(); },
        async pagehide() { rootEvents.get("pagehide")?.(); await tick(); },
        async signIn(id = "tenant-1") {
            // Re-authenticate explicitly without changing the current booking intent.
            this.client.clearSession(); this.app.open("signin"); await this.completePhone();
        },
        async completePhone() {
            const form = this.forms()[0];
            this.fill(form, {phone: "9876543210"}); await form.elements.namedItem("phone").fire("input");
            await form.fire("submit"); await tick();
            if (this.title() === "Verify OTP") {
                const otp = this.forms()[0].querySelectorAll("input").filter(n => n.getAttribute("aria-label")?.startsWith("OTP digit"));
                await otp[0].fire("paste", {clipboardData: {getData: () => "0123"}});
                await this.forms()[0].fire("submit"); await tick();
            }
        }
    };
}

test("booking from the map requires sign-in and then an explicit request submission", async () => {
    const f = fixture();
    f.app.setMapProperty(property);
    await f.doc.getElementById("onlyroomsMapBooking").click();
    assert.equal(f.title(), "Login/Signup");
    assert.equal(f.calls.length, 0);
    await f.completePhone();
    assert.equal(f.title(), "Request booking");
    assert.equal(f.calls.filter(call => call.url.endsWith("/booking-requests") && call.method === "POST").length, 0);
    assert.deepEqual(f.calls[0].body, {phone: "9876543210"});
    await f.forms()[0].fire("submit"); await tick();
    const write = f.calls.find(call => call.url.endsWith("/booking-requests") && call.method === "POST");
    assert.equal(write.body.propertyId, "property-1");
    assert.equal(write.body.guests, 1);
    assert.equal(Object.hasOwn(write.body, "customerId"), false);
    assert.equal(f.title(), "Booking history");
    assert.match(f.notice(), /submitted/);
    assert.deepEqual(f.broadcasts, [{channel: "onlyrooms-customer-requests", value: "changed"}]);
});

test("landlord/admin login responses cannot create a customer session", async () => {
    for (const role of ["LANDLORD", "ADMIN"]) {
        const f = fixture({route: call => call.url === "/api/auth/customer/phone/verify" ? json(login("other", role)) : undefined});
        await f.signIn();
        assert.equal(f.client.getSession(), null);
        assert.equal(f.title(), "Verify OTP");
        assert.equal(f.notice(), "Unable to sign in.");
        assert.equal(f.calls.length, 2);
        assert.ok(f.map.isConnected);
    }
});

test("failed booking request keeps the form usable and reuses its key on unchanged retry", async () => {
    let writes = 0;
    const f = fixture({signedIn: true, route: call => {
        if (call.method === "POST" && call.url.endsWith("/booking-requests") && ++writes === 1) throw new TypeError("offline");
    }});
    await f.app.requestBooking("property-1");
    const form = f.forms()[0];
    f.fill(form, {note: "Please arrange a late arrival", guests: "3"});
    await form.fire("submit");
    assert.equal(f.title(), "Request booking");
    assert.match(f.notice(), /connection/);
    assert.equal(form.elements.namedItem("note").value, "Please arrange a late arrival");
    assert.ok(form.elements.every(control => !control.disabled));
    await form.fire("submit"); await tick();
    const calls = f.calls.filter(call => call.url.endsWith("/booking-requests") && call.method === "POST");
    assert.equal(calls.length, 2);
    assert.equal(calls[0].body.requestId, calls[1].body.requestId);
    assert.equal(calls[1].body.guests, 3);
});

test("double submit performs one write and disables only the active form", async () => {
    let release;
    const f = fixture({signedIn: true, route: call => {
        if (call.method === "POST" && call.url.endsWith("/booking-requests")) {
            return new Promise(resolve => { release = () => resolve(json({id: "saved", propertyId: "property-1"})); });
        }
    }});
    await f.app.requestBooking("property-1");
    const form = f.forms()[0];
    const running = form.fire("submit");
    await form.fire("submit");
    assert.ok(form.elements.every(control => control.disabled));
    assert.equal(f.account.disabled, false);
    assert.equal(f.calls.filter(call => call.method === "POST").length, 1);
    release(); await running; await tick();
    assert.equal(f.title(), "Booking history");
});

test("closing during an API call aborts it and stale completion cannot replace a new view", async () => {
    let released;
    const f = fixture({signedIn: true, route: call => {
        if (call.url.startsWith("/api/properties/public/")) return new Promise(resolve => {
            released = () => resolve(json(property));
        });
    }});
    f.account.focus();
    const pending = f.app.requestBooking("property-1");
    const signal = f.calls[0].signal;
    await f.dialog().close();
    assert.ok(signal.aborted);
    assert.equal(f.doc.activeElement, f.account);
    f.app.open("help");
    released(); await pending;
    assert.equal(f.title(), "Customer service");
    assert.equal(f.forms()[0].elements.namedItem("subject").name, "subject");
});

test("401 during submit returns to sign-in, preserving booking intent without automatic writes", async () => {
    let writes = 0;
    const f = fixture({signedIn: true, route: call => {
        if (call.method === "POST" && call.url.endsWith("/booking-requests") && ++writes === 1) return json({message: "Expired"}, 401);
    }});
    await f.app.requestBooking("property-1");
    await f.forms()[0].fire("submit");
    assert.equal(f.title(), "Login/Signup");
    assert.equal(f.client.getSession(), null);
    await f.completePhone();
    assert.equal(f.title(), "Request booking");
    assert.equal(writes, 1);
});

test("unified phone entry validates numbers, uses four boxes and does not issue a session before OTP", async () => {
    const f = fixture(); f.app.open("register");
    assert.equal(f.title(), "Login/Signup");
    const form = f.forms()[0], phone = form.elements.namedItem("phone");
    assert.ok(f.findButton("Continue").disabled);
    phone.value = "1234567890"; await phone.fire("input"); assert.ok(f.findButton("Continue").disabled);
    phone.value = "9876543210"; await phone.fire("input"); assert.equal(f.findButton("Continue").disabled, false);
    await form.fire("submit"); assert.equal(f.title(), "Verify OTP"); assert.equal(f.client.getSession(), null);
    const boxes = f.forms()[0].querySelectorAll("input").filter(n => n.getAttribute("aria-label")?.startsWith("OTP digit"));
    assert.equal(boxes.length, 4); assert.ok(f.findButton("Verify").disabled);
    await boxes[0].fire("paste", {clipboardData: {getData: () => "0123"}});
    assert.equal(boxes.map(n => n.value).join(""), "0123");
    assert.equal(f.findButton("Verify").disabled, false);
    await f.forms()[0].fire("submit"); await tick();
    assert.ok(f.client.getSession()); assert.equal(f.title(), "Your account");
    assert.equal(f.calls.filter(c => c.url === "/api/tenant/customer/account").length, 1, "reuse the verified account response for the immediate menu");
});

test("server strings are rendered as text, including property names and support replies", async () => {
    const malicious = "<img src=x onerror=alert(1)>";
    const f = fixture({signedIn: true, route: call => {
        if (call.url.startsWith("/api/properties/public/")) return json({...property, propertyName: malicious});
        if (call.url.includes("/support-requests?page=")) return json({items: [{id: "s1", subject: malicious,
            message: malicious, replies: [{message: malicious, occurredAt: "2026-12-10T10:00:00Z"}], status: "OPEN"}], totalPages: 1});
    }});
    await f.app.requestBooking("property-1");
    assert.equal(f.doc.body.querySelector("h3").textContent, malicious);
    f.app.open("support"); await tick();
    assert.match(f.doc.body.textContent, /<img src=x/);
    assert.equal(f.doc.body.querySelectorAll("img").length, 0);
    assert.equal(f.doc.body.querySelectorAll("script").length, 0);
});

test("logout revokes the demo session endpoint and returns to phone entry", async () => {
    const f = fixture({signedIn: true}); f.app.open("menu"); await tick();
    await f.findButton("Sign out").click(); await tick();
    assert.ok(f.calls.some(call => call.url === "/api/tenant/customer/logout" && call.method === "POST"));
    assert.equal(f.client.getSession(), null); assert.equal(f.title(), "Login/Signup"); assert.equal(f.data.size, 0);
});

test("closing preserves unsent draft values but cancels the abandoned automatic continuation", async () => {
    const f = fixture({signedIn: true});
    await f.signIn();
    await f.app.requestBooking("property-1");
    f.fill(f.forms()[0], {note: "Keep this draft", guests: "4"});
    await f.forms()[0].fire("input");
    await f.dialog().close();
    await f.signIn();
    assert.equal(f.title(), "Your account");
    await f.app.requestBooking("property-1");
    assert.equal(f.forms()[0].elements.namedItem("note").value, "Keep this draft");
    assert.equal(f.forms()[0].elements.namedItem("guests").value, "4");
});

test("a different customer sign-in cannot inherit private notes from an earlier draft", async () => {
    let nextId = "tenant-1";
    const f = fixture({route: call => {
        if (call.url === "/api/auth/customer/phone/verify") return json(login(nextId));
        if (call.url === "/api/tenant/customer/account") return json(profile(nextId));
    }});
    await f.signIn();
    await f.app.requestBooking("property-1");
    f.fill(f.forms()[0], {note: "Private medical accommodation detail"});
    await f.forms()[0].fire("input"); await f.dialog().close();
    nextId = "tenant-2";
    await f.signIn("tenant-2");
    await f.app.requestBooking("property-1");
    assert.equal(f.forms()[0].elements.namedItem("note").value, "");
});

test("support draft remains after a local validation error and can be restored without submitting", async () => {
    const f = fixture({signedIn: true});
    f.app.open("help");
    const form = f.forms()[0];
    f.fill(form, {subject: "Booking assistance", message: "Please help with my arrival time."});
    await form.fire("input");
    await f.dialog().close();
    f.app.open("help");
    assert.equal(f.forms()[0].elements.namedItem("subject").value, "Booking assistance");
    assert.equal(f.calls.length, 0);
});

test("unavailable property results do not enable or submit a booking request", async () => {
    const f = fixture({signedIn: true, route: call => call.url.startsWith("/api/properties/public/")
        ? json({message: "Property not found"}, 404) : undefined});
    await f.app.requestBooking("property-1");
    assert.equal(f.forms().length, 0);
    assert.match(f.notice(), /not found/);
    assert.equal(f.calls.length, 1);
    f.app.setProperty(null);
    assert.equal(f.doc.getElementById("requestBookingBtn").disabled, true);
});

test("history refresh explicitly re-reads the same page without replacing the map", async () => {
    let reads = 0;
    const f = fixture({signedIn: true, route: call => {
        if (call.url.includes("/support-requests?page=")) {
            reads++;
            return json({items: [{id: "support-1", subject: "Booking support", message: "Please assist me.",
                status: reads > 1 ? "RESOLVED" : "OPEN", replies: reads > 1 ? [{message: "We have replied.", occurredAt: "2026-12-10T11:00:00Z"}] : []}], totalPages: 1});
        }
    }});
    f.app.open("support"); await tick();
    assert.equal(reads, 1);
    const map = f.map;
    await f.findButton("Refresh").click(); await tick();
    assert.equal(reads, 2);
    assert.equal(f.title(), "Support requests");
    assert.match(f.doc.body.textContent, /RESOLVED/);
    assert.match(f.doc.body.textContent, /We have replied/);
    assert.equal(f.doc.getElementById("map"), map);
    assert.equal(f.calls[0].url, f.calls[1].url);
});

test("unchanged history fallback preserves DOM nodes, focus and scroll", async () => {
    const item = {id: "b1", propertyName: "Hotel", status: "REQUESTED", revision: 0,
        stayType: "DAILY", guests: 2, startsAt: "2026-12-11T10:00:00Z", endsAt: "2026-12-12T10:00:00Z"};
    const f = fixture({signedIn: true, route: call => call.url.includes("/booking-requests?page=")
        ? json({items: [item], totalPages: 1}) : undefined});
    f.app.open("bookings"); await tick();
    const list = f.doc.body.querySelector(".or-history-list");
    const row = list.children[0];
    const replacements = list.replaceCount;
    const cancel = f.findButton("Cancel request"); cancel.focus();
    f.doc.body.querySelector(".or-dialog-body").scrollTop = 75;
    f.dialog().scrollTop = 120;
    await f.advance(20150);
    assert.equal(f.calls.length, 2);
    assert.equal(list.children[0], row);
    assert.equal(list.replaceCount, replacements);
    assert.equal(f.doc.activeElement, cancel);
    assert.equal(cancel.disabled, false);
    assert.equal(f.doc.body.querySelector(".or-dialog-body").scrollTop, 75);
    assert.equal(f.dialog().scrollTop, 120);
});

test("same-browser changes update replies and coalesce a burst during a read into one follow-up", async () => {
    let resolveInitial;
    let reads = 0;
    const f = fixture({signedIn: true, route: call => {
        if (!call.url.includes("/support-requests?page=")) return;
        reads++;
        const response = () => json({items: [{id: "s1", subject: "Support", message: "Please assist.", status: "OPEN",
            replies: reads > 1 ? [{message: "A new reply", occurredAt: "2026-12-10T11:00:00Z"}] : []}], totalPages: 1});
        if (reads === 1) return new Promise(resolve => { resolveInitial = () => resolve(response()); });
        return response();
    }});
    f.app.open("support");
    for (let index = 0; index < 30; index++) f.changed();
    assert.equal(reads, 1);
    resolveInitial(); await tick();
    assert.equal(reads, 1);
    await f.advance(150);
    assert.equal(reads, 2);
    assert.match(f.doc.body.textContent, /A new reply/);
    await f.advance(1000);
    assert.equal(reads, 2);
});

test("hidden and closed history views issue no repeated reads; foreground refreshes once", async () => {
    const f = fixture({signedIn: true});
    f.app.open("support"); await tick();
    assert.equal(f.calls.length, 1);
    await f.visibility(true);
    f.changed();
    await f.advance(60000);
    assert.equal(f.calls.length, 1);
    await f.visibility(false);
    assert.equal(f.calls.length, 2);
    await f.dialog().close();
    assert.equal(f.timers.size, 0);
    assert.equal(f.channels.size, 0);
    f.changed(); await f.advance(60000);
    assert.equal(f.calls.length, 2);
});

test("history cleanup prevents automatic refresh from replacing support or booking drafts", async () => {
    const f = fixture({signedIn: true});
    f.app.open("bookings"); await tick();
    f.app.open("help");
    const form = f.forms()[0];
    f.fill(form, {subject: "Keep my draft", message: "This message must remain here."});
    await form.fire("input");
    assert.equal(f.timers.size, 0);
    assert.equal(f.channels.size, 0);
    const before = f.calls.length;
    f.changed(); await f.advance(60000);
    assert.equal(f.calls.length, before);
    assert.equal(f.forms()[0], form);
    assert.equal(form.elements.namedItem("subject").value, "Keep my draft");
    await f.app.requestBooking("property-1");
    const bookingForm = f.forms()[0];
    f.fill(bookingForm, {note: "My booking draft"});
    await bookingForm.fire("input");
    const bookingReads = f.calls.length;
    f.changed(); await f.advance(60000);
    assert.equal(f.calls.length, bookingReads);
    assert.equal(f.forms()[0], bookingForm);
    assert.equal(bookingForm.elements.namedItem("note").value, "My booking draft");
});

test("cancel waits for an active history read and then revalidates without overlapping writes", async () => {
    let reads = 0;
    let releaseRead;
    let cancelled = false;
    const f = fixture({signedIn: true, route: call => {
        if (call.url.endsWith("/booking-requests/b1/cancel")) {
            cancelled = true;
            return json({id: "b1", status: "CANCELLED", revision: 1});
        }
        if (call.url.includes("/booking-requests?page=")) {
            reads++;
            const response = () => json({items: [{id: "b1", propertyName: "Hotel", status: cancelled ? "CANCELLED" : "REQUESTED",
                revision: cancelled ? 1 : 0, stayType: "DAILY", guests: 1}], totalPages: 1});
            if (reads === 2) return new Promise(resolve => { releaseRead = () => resolve(response()); });
            return response();
        }
    }});
    f.app.open("bookings"); await tick();
    await f.findButton("Refresh").click();
    await f.findButton("Cancel request").click();
    assert.equal(f.calls.filter(call => call.method === "PATCH").length, 0);
    releaseRead(); await tick();
    assert.equal(f.calls.filter(call => call.method === "PATCH").length, 1);
    assert.deepEqual(f.calls.map(call => call.method), ["GET", "GET", "PATCH", "GET"]);
    assert.equal(f.findButton("Cancel request"), undefined);
    assert.match(f.doc.body.textContent, /CANCELLED/);
});

test("pagehide closes the native dialog and returning can open an interactive new form", async () => {
    const f = fixture({signedIn: true});
    f.app.open("support"); await tick();
    await f.pagehide();
    assert.equal(f.dialog().open, false);
    assert.equal(f.timers.size, 0);
    assert.equal(f.channels.size, 0);
    f.app.open("help");
    assert.equal(f.dialog().open, true);
    const form = f.forms()[0];
    f.fill(form, {subject: "After navigation", message: "Please review this restored page."});
    await form.fire("submit");
    assert.ok(f.calls.some(call => call.url.endsWith("/support-requests") && call.method === "POST"));
});

test("an expired customer session routes an active history view back to sign-in", async () => {
    const f = fixture({signedIn: true});
    f.client.setSession({...login(), expiresIn: 1});
    f.app.open("bookings"); await tick();
    await f.advance(20150);
    assert.equal(f.title(), "Login/Signup");
    assert.equal(f.client.getSession(), null);
    assert.equal(f.timers.size, 0);
    assert.equal(f.channels.size, 0);
    assert.equal(f.calls.length, 1);
});

test("phone verification failure keeps generic red banner and never exposes a role hint", async () => {
    const f = fixture({route: call => call.url === "/api/auth/customer/phone/verify"
        ? json({message: "This account belongs to a host", role: "LANDLORD", userId: "host-id"}, 401) : undefined});
    await f.app.requestBooking("property-1"); await f.completePhone();
    assert.equal(f.calls.length, 2); assert.equal(f.calls[1].url, "/api/auth/customer/phone/verify");
    assert.equal(f.notice(), "Invalid or expired code. Request a new code if needed.");
    assert.ok(f.doc.body.querySelector(".or-notice").classList.contains("or-error"));
    assert.equal(f.client.getSession(), null); assert.equal(f.data.size, 0);
    assert.ok(!f.doc.body.textContent.includes("host-id")); assert.equal(f.title(), "Verify OTP");
});

test("resend cooldown and editing invalidate UI state without claiming SMS delivery", async () => {
    const f = fixture(); f.app.open("signin"); const form = f.forms()[0];
    f.fill(form, {phone: "9876543210"}); await form.elements.namedItem("phone").fire("input"); await form.fire("submit");
    assert.ok(f.findButton("SMS (unavailable)").disabled); assert.ok(f.findButton("WhatsApp (unavailable)").disabled);
    assert.ok(f.findButton("Resend demo code (60s)").disabled);
    await f.advance(60000); assert.equal(f.findButton("Resend demo code").disabled, false);
    await f.findButton("Resend demo code").click(); assert.equal(f.calls.filter(c => c.url.endsWith("/phone/request")).length, 2);
    await f.findButton("✎").click(); assert.equal(f.title(), "Login/Signup"); assert.equal(f.forms()[0].elements.namedItem("phone").value, "9876543210");
    assert.equal(f.timers.size, 0);
});

test("profile changes are sent only to the authenticated customer profile endpoint", async () => {
    const f = fixture({signedIn: true}); f.app.open("profile"); await tick();
    const form = f.forms()[0];
    assert.ok(form.elements.namedItem("phone").readOnly);
    f.fill(form, {fullName: "Demo customer", contactEmail: "contact@example.test"});
    const opt = form.querySelectorAll("input").find(n => n.type === "checkbox"); opt.checked = true;
    await form.fire("submit");
    const saved = f.calls.find(c => c.method === "PATCH");
    assert.equal(saved.url, "/api/tenant/customer/profile");
    assert.deepEqual(saved.body, {fullName: "Demo customer", contactEmail: "contact@example.test", whatsappOptIn: true});
    assert.match(f.notice(), /Profile saved/);
});

test("OTP input advances, backspaces, and expires without a verify request", async () => {
    const f = fixture(); f.app.open("signin"); const form = f.forms()[0];
    f.fill(form, {phone: "9876543210"}); await form.elements.namedItem("phone").fire("input"); await form.fire("submit");
    const boxes = f.forms()[0].querySelectorAll("input").filter(n => n.getAttribute("aria-label")?.startsWith("OTP digit"));
    boxes[0].value = "0"; await boxes[0].fire("input"); assert.equal(f.doc.activeElement, boxes[1]);
    await boxes[1].fire("keydown", {key: "Backspace"}); assert.equal(boxes[0].value, ""); assert.equal(f.doc.activeElement, boxes[0]);
    await boxes[0].fire("paste", {clipboardData: {getData: () => "0123"}});
    await f.advance(300001); assert.ok(f.findButton("Verify").disabled);
    await f.forms()[0].fire("submit"); assert.equal(f.calls.length, 1); assert.match(f.notice(), /expired/i);
    await f.dialog().close(); assert.equal(f.timers.size, 0);
});
