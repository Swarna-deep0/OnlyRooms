"use strict";
const {test} = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const {create, timestamp} = require("../../main/resources/static/js/landlord-session-history.js");
const State = require("../../main/resources/static/js/landlord-state.js");

class Element {
    constructor(tag, doc) {
        this.tagName = tag; this.ownerDocument = doc; this.children = [];
        this.attributes = new Map(); this.handlers = new Map();
        this.hidden = false; this.disabled = false; this._text = "";
    }
    set innerHTML(_) { throw new Error("Unsafe markup"); }
    set textContent(value) { this._text = String(value); this.children = []; }
    get textContent() { return this._text + this.children.map(c => c.textContent).join(""); }
    append(...children) { this.children.push(...children); }
    replaceChildren(...children) { this._text = ""; this.children = children; }
    setAttribute(name, value) { this.attributes.set(name, String(value)); }
    getAttribute(name) { return this.attributes.get(name); }
    addEventListener(name, handler) { this.handlers.set(name, handler); }
    click() { if (!this.disabled) this.handlers.get("click")?.(); }
    all(predicate) { return this.children.flatMap(child => [
        ...(predicate(child) ? [child] : []), ...child.all(predicate)
    ]); }
}

const verified = (id, fields = {}) => ({id, propertyName: "Property " + id,
    verificationStatus: "VERIFIED", status: "ACTIVE", archived: false, liveSession: false, ...fields});
const event = (id, live = true, occurredAt = "2026-12-10T05:23:53.123Z", revision = 1) => ({
    propertyId: id, newState: live, occurredAt, operationId: id + "-" + revision, transitionRevision: revision
});
const page = (id, items = [event(id)], number = 0, totalPages = 1) => ({page: number, size: 10, items, totalPages});
const settle = async () => { for (let i = 0; i < 10; i++) await Promise.resolve(); };

function fixture() {
    const doc = {createElement: tag => new Element(tag, doc)};
    const container = doc.createElement("div"), notice = doc.createElement("p");
    const calls = [];
    let now = 0, allowed = true;
    const history = create({container, notice,
        eligible: p => State.matches(p, "verified", ""),
        canRead: () => allowed,
        now: () => now,
        api: url => new Promise((resolve, reject) => calls.push({url, resolve, reject}))
    });
    const row = i => container.children[i];
    const summary = i => row(i).children[0];
    const content = i => row(i).children[1];
    const tbody = i => content(i).all(x => x.tagName === "tbody")[0];
    const control = (i, label) => content(i).all(x => x.tagName === "button" && x.textContent === label)[0];
    return {history, container, notice, calls, row, summary, content, tbody, control,
        allow: value => { allowed = value; }, tick: ms => { now += ms; }};
}

test("verified catalogue supplies exactly one history row per eligible property; zero eager reads", () => {
    const f = fixture();
    f.history.sync([verified("a"), verified("b"), verified("c"), verified("d"),
        verified("p", {verificationStatus: "PENDING"}), verified("x", {archived: true}),
        verified("i", {status: "INACTIVE"})], true);
    assert.equal(f.container.children.length, 4);
    assert.equal(f.calls.length, 0);
    assert.match(f.summary(0).textContent, /Property aOFF/);
    assert.match(f.summary(3).textContent, /Property dOFF/);
    for (let i = 0; i < 4; i++) assert.equal(f.content(i).hidden, true);
});

test("expansion requests only the chosen encoded property and preserves server event order", async () => {
    const f = fixture(); f.history.sync([verified("a"), verified("b/2")], true);
    f.summary(1).click();
    assert.equal(f.calls[0].url, "/api/properties/b%2F2/session-history?page=0&size=10");
    assert.equal(f.summary(1).getAttribute("aria-expanded"), "true");
    f.calls[0].resolve(page("b/2", [event("b/2", false, "2026-12-10T05:23:53.456Z", 2), event("b/2", true, "2026-12-10T05:23:53.123Z", 1)]));
    await settle();
    assert.match(f.tbody(1).children[0].textContent, /Turned OFF/);
    assert.match(f.tbody(1).children[1].textContent, /Turned ON/);
    assert.match(f.tbody(1).textContent, /10\/12\/2026, 10:53:53\.456/);
    assert.equal(f.content(0).hidden, true);
    assert.equal(f.tbody(0).children.length, 0);
});

test("timestamp rendering uses IST and stored milliseconds, rejects ambiguous or missing times", () => {
    assert.deepEqual(timestamp("2026-12-09T20:30:00.001Z"), {
        text: "10/12/2026, 02:00:00.001", iso: "2026-12-09T20:30:00.001Z"
    });
    assert.equal(timestamp("2026-12-10T10:00:00+05:30").text, "10/12/2026, 10:00:00.000");
    for (const value of [null, "badZ", "2026-12-10T10:00:00", undefined]) assert.equal(timestamp(value), null);
});

test("rapid selection coalesces requests and discards the previous property's response", async () => {
    const f = fixture(); f.history.sync([verified("a"), verified("b"), verified("c")], true);
    f.summary(0).click(); f.summary(1).click(); f.summary(2).click();
    assert.equal(f.calls.length, 1);
    f.calls[0].resolve(page("a")); await settle();
    assert.equal(f.calls.length, 2);
    assert.match(f.calls[1].url, /\/c\/session-history/);
    assert.equal(f.content(0).hidden, true); assert.equal(f.tbody(0).children.length, 0);
    assert.equal(f.content(1).hidden, true);
    f.calls[1].resolve(page("c")); await settle();
    assert.match(f.tbody(2).textContent, /Turned ON/);
});

test("unchanged refresh retains DOM nodes; closed and hidden histories issue no requests", async () => {
    const f = fixture(); f.history.sync([verified("a"), verified("b")], true);
    f.summary(0).click(); f.calls[0].resolve(page("a")); await settle();
    const row = f.row(0), entry = f.tbody(0).children[0];
    f.history.sync([verified("a"), verified("b")], true);
    f.history.refresh(); assert.equal(f.calls.length, 1);
    f.tick(15000); f.allow(false); f.history.refresh(); assert.equal(f.calls.length, 1);
    f.allow(true); f.history.refresh(); f.calls[1].resolve(page("a")); await settle();
    assert.equal(f.row(0), row); assert.equal(f.tbody(0).children[0], entry);
    f.summary(0).click(); f.tick(30000); f.history.refresh(); assert.equal(f.calls.length, 2);
});

test("confirmed change reloads the open property immediately without reloading the other rows", async () => {
    const f = fixture(); f.history.sync([verified("a"), verified("b")], true);
    f.summary(0).click(); f.calls[0].resolve(page("a")); await settle();
    f.allow(false); f.history.invalidate("a"); f.history.refresh(); assert.equal(f.calls.length, 1);
    f.history.sync([verified("a", {liveSession: true, liveSessionUpdatedAt: "2026-12-10T05:24:00Z"}), verified("b")], true);
    f.allow(true); f.history.refresh(); assert.equal(f.calls.length, 2);
    f.calls[1].resolve(page("a", [event("a", true, "2026-12-10T05:24:00Z", 2)])); await settle();
    assert.match(f.summary(0).textContent, /ON/); assert.match(f.tbody(0).textContent, /10:54:00/);
    assert.equal(f.content(1).hidden, true);
});

test("an in-flight response cannot overwrite a newly invalidated view", async () => {
    const f = fixture(); f.history.sync([verified("a")], true); f.summary(0).click();
    f.history.invalidate("a"); f.history.refresh();
    f.calls[0].resolve(page("a", [event("a", false)])); await settle();
    assert.equal(f.calls.length, 2); assert.equal(f.tbody(0).children.length, 0);
    f.calls[1].resolve(page("a")); await settle(); assert.match(f.tbody(0).textContent, /Turned ON/);
});

test("pagination remains property-specific and a transition returns the view to the newest page", async () => {
    const f = fixture(); f.history.sync([verified("a"), verified("b")], true);
    f.summary(0).click(); f.calls[0].resolve(page("a", [event("a")], 0, 3)); await settle();
    f.control(0, "Next").click(); assert.match(f.calls[1].url, /page=1&size=10/);
    f.calls[1].resolve(page("a", [event("a", false)], 1, 3)); await settle();
    assert.match(f.tbody(0).textContent, /Turned OFF/);
    f.history.invalidate("a"); f.history.refresh(); assert.match(f.calls[2].url, /page=0&size=10/);
    f.calls[2].resolve(page("a")); await settle();
    f.summary(1).click(); assert.match(f.calls[3].url, /\/b\/session-history\?page=0/);
});

test("empty history and errors have distinct safe states; retry is explicit", async () => {
    const f = fixture(); f.history.sync([verified("a")], true); f.summary(0).click();
    f.calls[0].reject(new Error("private exception with details")); await settle();
    assert.match(f.content(0).textContent, /Unable to load history/);
    assert.doesNotMatch(f.content(0).textContent, /private exception/);
    f.control(0, "Retry").click(); assert.equal(f.calls.length, 2);
    f.calls[1].resolve(page("a", [], 0, 0)); await settle();
    assert.match(f.content(0).textContent, /No recorded activity yet/);
    assert.equal(f.control(0, "Retry").hidden, true);
});

test("wrong-property payload is rejected and explicit denial clears previously visible history", async () => {
    const f = fixture(); f.history.sync([verified("a")], true); f.summary(0).click();
    f.calls[0].resolve(page("a", [event("foreign")])); await settle();
    assert.equal(f.tbody(0).children.length, 0); assert.match(f.content(0).textContent, /Unable to load history/);
    f.control(0, "Retry").click(); f.calls[1].resolve(page("a")); await settle();
    f.tick(15000); f.history.refresh(); f.calls[2].reject(Object.assign(new Error("Denied"), {status: 403})); await settle();
    assert.equal(f.tbody(0).children.length, 0); assert.match(f.content(0).textContent, /Unable to load history/);
});

test("removed property or logout ignores old responses and clears rendered records", async () => {
    const f = fixture(); f.history.sync([verified("a"), verified("b")], true); f.summary(0).click();
    const removed = f.content(0);
    f.history.sync([verified("b")], true);
    f.calls[0].resolve(page("a")); await settle();
    assert.equal(removed.hidden, true); assert.equal(removed.all(x => x.tagName === "tbody")[0].children.length, 0);
    f.summary(0).click(); const prior = f.content(0);
    f.history.reset(); f.calls[1].resolve(page("b")); await settle();
    assert.equal(f.container.children.length, 0); assert.equal(prior.hidden, true);
    assert.equal(prior.all(x => x.tagName === "tbody")[0].children.length, 0);
});

test("feature disabled or unavailable never fetches; displayed state is not inferred", () => {
    const f = fixture(); f.history.sync([verified("a")], false, false);
    assert.match(f.notice.textContent, /Unable to confirm/);
    assert.match(f.summary(0).textContent, /Unavailable/);
    f.summary(0).click(); assert.equal(f.calls.length, 0);
    f.history.sync([], true); assert.match(f.notice.textContent, /No verified properties/);
});

test("integration places history outside selected property, reuses lifecycle, and keeps authorization transport", () => {
    const staticDir = path.join(__dirname, "../../main/resources/static");
    const html = fs.readFileSync(path.join(staticDir, "landlord.html"), "utf8");
    const js = fs.readFileSync(path.join(staticDir, "js/landlord.js"), "utf8");
    assert.ok(html.indexOf("/js/landlord-session-history.js") < html.indexOf("/js/landlord.js"));
    assert.match(html, /<\/div>\s*<section class="panel property-history-panel"/);
    assert.equal((html.match(/id="sessionHistory"/g) || []).length, 1);
    assert.doesNotMatch(js, /function loadHistory|historyPage|historySnapshot/);
    assert.match(js, /propertyHistory\.sync\(properties, sessionEnabled && capabilityKnown, capabilityKnown\)/);
    assert.match(js, /propertyHistory\.invalidate\(id\)/);
    assert.match(js, /propertyHistory\.reset\(\)/);
    assert.match(js, /headers\.Authorization = "Bearer " \+ token/);
    assert.match(js, /credentials: "omit"/);
});

test("a committed state newer than the exported event is identified without fabricating history", async () => {
    const f = fixture();
    f.history.sync([verified("a", {liveSession: true, liveSessionUpdatedAt: "2026-12-10T05:24:00.000Z"})], true);
    f.summary(0).click(); f.calls[0].resolve(page("a", [event("a", false)])); await settle();
    assert.match(f.content(0).textContent, /Latest session change is not in the recorded history yet/);
    assert.equal(f.tbody(0).children.length, 1);
    assert.match(f.tbody(0).textContent, /Turned OFF/);
    f.tick(15000); f.history.refresh();
    f.calls[1].resolve(page("a", [event("a", true, "2026-12-10T05:24:00.000Z", 2), event("a", false)]));
    await settle();
    assert.doesNotMatch(f.content(0).textContent, /not in the recorded history/);
    assert.equal(f.tbody(0).children.length, 2);
});
