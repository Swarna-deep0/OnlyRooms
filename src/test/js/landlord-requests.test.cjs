"use strict";
const {test} = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const Requests = require("../../main/resources/static/js/landlord-requests.js");

class Node {
    constructor(tag, document) {
        this.tagName = tag.toUpperCase(); this.ownerDocument = document;
        this.children = []; this.dataset = {}; this.attributes = new Map(); this.events = new Map();
        this.hidden = false; this.disabled = false; this.className = ""; this._text = "";
        this.classList = {toggle: (name, on) => {
            const names = new Set(this.className.split(/\s+/).filter(Boolean));
            if (on) names.add(name); else names.delete(name);
            this.className = [...names].join(" ");
        }};
    }
    set innerHTML(_) { throw new Error("Unsafe HTML"); }
    set textContent(value) { this.replaceChildren(); this._text = String(value); }
    get textContent() { return this._text + this.children.map(child => child.textContent).join(""); }
    append(...children) { for (const child of children) { child.remove(); child.parentNode = this; this.children.push(child); } }
    replaceChildren(...children) { for (const child of this.children) child.parentNode = null; this.children = []; this._text = ""; this.append(...children); }
    remove() { if (this.parentNode) { this.parentNode.children = this.parentNode.children.filter(item => item !== this); this.parentNode = null; } }
    replaceWith(node) { const parent = this.parentNode; if (!parent) return; const i = parent.children.indexOf(this); node.remove(); parent.children[i] = node; node.parentNode = parent; this.parentNode = null; }
    setAttribute(name, value) { this.attributes.set(name, String(value)); }
    getAttribute(name) { return this.attributes.get(name); }
    addEventListener(name, callback) { const events = this.events.get(name) || []; events.push(callback); this.events.set(name, events); }
    click() { if (!this.disabled) for (const callback of this.events.get("click") || []) callback({target: this, currentTarget: this}); }
    focus() { this.ownerDocument.activeElement = this; }
    descendants() { return this.children.flatMap(child => [child, ...child.descendants()]); }
}
const flush = async () => { for (let i = 0; i < 5; i++) await new Promise(setImmediate); };
const deferred = () => { let resolve, reject; const promise = new Promise((yes, no) => { resolve = yes; reject = no; }); return {promise, resolve, reject}; };
const fail = status => Object.assign(new Error("Sensitive internal exception must not be printed"), {status});
const booking = (patch = {}) => ({id: "request-1", propertyId: "property-1", propertyName: "OnlyRooms Hotel",
    requesterId: "customer-1", requesterName: "Guest", stayType: "DAILY", startsAt: "2026-12-20T06:30:00Z",
    endsAt: "2026-12-21T06:30:00Z", guests: 2, note: "Arrival at noon", status: "REQUESTED",
    createdAt: "2026-12-10T15:00:00Z", updatedAt: "2026-12-10T15:00:00Z", revision: 0,
    history: [{status: "REQUESTED", occurredAt: "2026-12-10T15:00:00Z"}], ...patch});
const summary = {verifiedProperties: 3, totalProperties: 5, pendingReview: 1, archivedProperties: 1, incomingVerifiedRequests: 2};

function fixture({initial = [booking(), booking({id: "request-2", propertyId: "property-2", propertyName: "Apartment"})]} = {}) {
    const ids = new Map(), listeners = new Map();
    const document = {hidden: false, getElementById: id => ids.get(id),
        createElement: tag => new Node(tag, document),
        addEventListener: (name, fn) => listeners.set(name, [...(listeners.get(name) || []), fn]),
        removeEventListener: (name, fn) => listeners.set(name, (listeners.get(name) || []).filter(item => item !== fn))};
    const buttonIds = new Set(["requestsRefresh", "summaryRefresh", "requestsPrevious", "requestsNext"]);
    for (const id of ["landlordRequestsView", "landlordSummaryView", "landlordTermsView", "incomingRequestBadge",
        "landlordRequestList", "requestDetail", "requestsStatus", "summaryStatus", "requestsRadarLabel", "requestsEmpty",
        "requestsRefresh", "requestsPrevious", "requestsNext", "requestsPage", "summaryRefresh", "verifiedProperties",
        "totalProperties", "pendingProperties", "archivedProperties", "summaryIncomingRequests"]) {
        const node = document.createElement(buttonIds.has(id) ? "button" : "div"); node.id = id; ids.set(id, node);
    }
    let time = 0, sequence = 0, token = "owner-token";
    const timers = new Map(), calls = [], queues = {list: [], detail: [], write: [], summary: []};
    const state = {items: initial, page: 0, totalPages: initial.length ? 1 : 0, count: initial.filter(item => item.status === "REQUESTED").length};
    const page = (changes = {}) => ({items: state.items, page: state.page, size: 20,
        totalElements: state.items.length, totalPages: state.totalPages, verifiedRequestCount: state.count, ...changes});
    const channels = [], broadcasts = [];
    const env = {performance: {now: () => time},
        setTimeout: (fn, delay) => { const id = ++sequence; timers.set(id, {fn, at: time + delay}); return id; },
        clearTimeout: id => timers.delete(id),
        BroadcastChannel: class {
            constructor(name) { this.name = name; this.listeners = []; this.closed = false; channels.push(this); }
            addEventListener(_, fn) { this.listeners.push(fn); }
            postMessage(value) { broadcasts.push(value); }
            close() { this.closed = true; }
        }};
    const api = async (url, options = {}) => {
        const kind = options.method === "PATCH" ? "write" : url.includes("?page=") ? "list" : url.endsWith("/summary") ? "summary" : "detail";
        calls.push({kind, url, ...options});
        if (queues[kind].length) { const reply = queues[kind].shift(); return typeof reply === "function" ? reply(url, options) : reply; }
        if (kind === "list") return page();
        if (kind === "summary") return {...summary, incomingVerifiedRequests: state.count};
        const id = url.split("/").at(-1);
        const item = state.items.find(item => item.id === id);
        if (!item) throw fail(404);
        if (kind === "write") {
            const result = {...item, status: "CANCELLED", revision: item.revision + 1};
            state.items = state.items.map(item => item.id === id ? result : item);
            state.count--;
            return result;
        }
        return item;
    };
    const component = Requests.create({api, getToken: () => token, document, env});
    async function tick(ms) {
        const target = time + ms;
        for (let i = 0; i < 100; i++) {
            const next = [...timers].filter(([, item]) => item.at <= target).sort((a, b) => a[1].at - b[1].at)[0];
            if (!next) { time = target; await flush(); return; }
            time = next[1].at; timers.delete(next[0]); next[1].fn(); await flush();
        }
        throw new Error("Unbounded timer loop");
    }
    const $ = id => ids.get(id);
    const findButton = label => $("requestDetail").descendants().find(node => node.tagName === "BUTTON" && node.textContent === label);
    function notify() { for (const channel of channels) if (!channel.closed) for (const fn of channel.listeners) fn({data: "changed"}); }
    async function start(view = "requests") { component.setView(view); component.start(); await tick(120); }
    function hidden(value) { document.hidden = value; for (const fn of listeners.get("visibilitychange") || []) fn(); }
    return {component, document, env, $, calls, queues, state, page, tick, start, findButton, notify, hidden,
        broadcasts, channels, setToken: value => { token = value; }};
}

test("request view loads owned DB page, uses its incoming count and selects one detail", async () => {
    const f = fixture();
    assert.equal(f.calls.length, 0);
    await f.start();
    assert.equal(f.calls[0].url, "/api/landlord/requests?page=0&size=20");
    assert.equal(f.calls[1].url, "/api/landlord/requests/request-1");
    assert.equal(f.$("incomingRequestBadge").textContent, "2");
    assert.equal(f.$("landlordRequestList").children.length, 2);
    assert.match(f.$("requestDetail").textContent, /OnlyRooms Hotel/);
    assert.match(f.$("requestDetail").textContent, /IST/);
    f.component.stop();
});

test("summary and hidden catalogue views only read the summary; menu view navigation is stable", async () => {
    const f = fixture(); await f.start("overview");
    assert.equal(f.calls.length, 1); assert.equal(f.calls[0].kind, "summary");
    assert.equal(f.$("totalProperties").textContent, "5");
    assert.equal(f.$("landlordSummaryView").hidden, false);
    assert.equal(f.$("landlordRequestsView").hidden, true);
    f.component.setView("terms", true); await f.tick(500);
    assert.equal(f.document.activeElement, f.$("landlordTermsView"));
    assert.equal(f.calls.some(call => call.kind === "list" || call.kind === "detail"), false);
    f.component.stop();
});

test("unchanged polls retain row and detail nodes without repeating detail reads", async () => {
    const f = fixture(); await f.start();
    const row = f.$("landlordRequestList").children[0];
    const detail = f.$("requestDetail").children[0];
    await f.tick(15120);
    assert.equal(f.calls.filter(call => call.kind === "list").length, 2);
    assert.equal(f.calls.filter(call => call.kind === "detail").length, 1);
    assert.equal(f.$("landlordRequestList").children[0], row);
    assert.equal(f.$("requestDetail").children[0], detail);
    f.component.stop();
});

test("hidden tabs stop polling and burst invalidations coalesce to one bounded read", async () => {
    const f = fixture(); await f.start();
    f.hidden(true); await f.tick(120000); assert.equal(f.calls.length, 2);
    f.hidden(false); for (let i = 0; i < 100; i++) f.notify();
    await f.tick(120);
    assert.equal(f.calls.filter(call => call.kind === "list").length, 2);
    assert.equal(f.calls.filter(call => call.kind === "detail").length <= 2, true);
    f.component.stop();
});

test("an in-flight read keeps one pending invalidation and never overlaps another list read", async () => {
    const f = fixture(); const slow = deferred(); f.queues.list.push(slow.promise);
    await f.start(); for (let i = 0; i < 100; i++) f.notify(); await f.tick(10000);
    assert.equal(f.calls.length, 1);
    slow.resolve(f.page()); await flush(); await f.tick(120);
    assert.equal(f.calls.filter(call => call.kind === "list").length, 2);
    f.component.stop();
});

test("rapid row selection ignores the old response and fetches only latest selected detail", async () => {
    const f = fixture(); const slow = deferred(); f.queues.detail.push(slow.promise);
    await f.start();
    f.$("landlordRequestList").children[1].click();
    assert.equal(f.calls.filter(call => call.kind === "detail").length, 1);
    slow.resolve(booking({note: "OLD PRIVATE DETAIL"})); await flush();
    assert.equal(f.calls.filter(call => call.kind === "detail").length, 2);
    assert.match(f.$("requestDetail").textContent, /Apartment/);
    assert.equal(f.$("requestDetail").textContent.includes("OLD PRIVATE DETAIL"), false);
    f.component.stop();
});

test("cancellation uses confirmed revision and only one write, then updates row and count", async () => {
    const f = fixture(); await f.start();
    f.findButton("Cancel request").click();
    const confirm = f.findButton("Confirm cancellation"); confirm.click(); confirm.click(); await flush();
    const writes = f.calls.filter(call => call.kind === "write");
    assert.equal(writes.length, 1);
    assert.deepEqual(writes[0].body, {status: "CANCELLED", expectedRevision: 0});
    assert.equal(f.$("incomingRequestBadge").textContent, "1");
    assert.match(f.$("landlordRequestList").children[0].textContent, /Cancelled/);
    assert.equal(f.findButton("Cancel request"), undefined);
    assert.deepEqual(f.broadcasts, ["changed"]);
    f.component.stop();
});

test("an old list response cannot restore requested state or count after confirmed cancellation", async () => {
    const f = fixture(); await f.start();
    const old = f.page({items: [...f.state.items]});
    const slow = deferred(); f.queues.list.push(slow.promise);
    f.component.refresh(); await f.tick(500);
    f.findButton("Cancel request").click(); f.findButton("Confirm cancellation").click(); await flush();
    slow.resolve(old); await flush();
    assert.equal(f.$("incomingRequestBadge").textContent, "1");
    assert.match(f.$("requestDetail").textContent, /Cancelled/);
    await f.tick(500);
    assert.equal(f.calls.filter(call => call.kind === "write").length, 1);
    f.component.stop();
});

test("a conflicting or uncertain write reconciles by GET without retrying PATCH", async () => {
    const f = fixture(); await f.start();
    f.queues.write.push(async () => { throw fail(409); });
    f.findButton("Cancel request").click(); f.findButton("Confirm cancellation").click(); await flush();
    assert.equal(f.calls.filter(call => call.kind === "write").length, 1);
    assert.equal(f.calls.filter(call => call.kind === "detail").length, 2);
    assert.ok(f.findButton("Cancel request"));
    f.component.stop();
});

test("background failure keeps last confirmed records, marks stale count and exposes no internal error", async () => {
    const f = fixture(); await f.start();
    const row = f.$("landlordRequestList").children[0];
    f.queues.list.push(async () => { throw fail(500); });
    f.component.refresh(); await f.tick(500);
    assert.equal(f.$("landlordRequestList").children[0], row);
    assert.equal(f.$("incomingRequestBadge").dataset.stale, "true");
    assert.match(f.$("requestsStatus").textContent, /Unable to refresh/);
    assert.equal(f.$("requestsStatus").textContent.includes("Sensitive"), false);
    f.component.stop();
});

test("detail read failure keeps last good detail but disables mutation until explicit fresh data", async () => {
    const f = fixture(); await f.start();
    f.queues.detail.push(async () => { throw fail(500); });
    f.$("requestsRefresh").click(); await flush();
    assert.match(f.$("requestDetail").textContent, /OnlyRooms Hotel/);
    assert.equal(f.findButton("Cancel request"), undefined);
    assert.ok(f.findButton("Refresh details"));
    f.component.stop();
});

test("403 list denial clears private request details, rows and badge", async () => {
    const f = fixture(); await f.start();
    f.queues.list.push(async () => { throw fail(403); });
    f.component.refresh(); await f.tick(500);
    assert.equal(f.$("landlordRequestList").children.length, 0);
    assert.equal(f.$("requestDetail").textContent.includes("OnlyRooms Hotel"), false);
    assert.equal(f.$("incomingRequestBadge").textContent, "—");
    f.component.stop();
});

test("404 detail denial clears private data without a repeated immediate request loop", async () => {
    const f = fixture(); f.queues.detail.push(async () => { throw fail(404); });
    await f.start(); await f.tick(5000);
    assert.equal(f.calls.filter(call => call.kind === "detail").length, 1);
    assert.equal(f.$("requestDetail").textContent.includes("Arrival at noon"), false);
    assert.match(f.$("requestDetail").textContent, /no longer available/);
    f.component.stop();
});

test("logout or different token invalidates old requests and clears selected private records", async () => {
    const f = fixture(); const slow = deferred(); f.queues.detail.push(slow.promise);
    await f.start(); f.component.stop(); f.setToken("different-owner");
    slow.resolve(booking({note: "PRIVATE PREVIOUS ACCOUNT"})); await flush();
    assert.equal(f.$("requestDetail").textContent.includes("PRIVATE PREVIOUS ACCOUNT"), false);
    assert.equal(f.$("landlordRequestsView").hidden, true);
    assert.equal(f.$("incomingRequestBadge").textContent, "—");
    assert.equal(f.channels.every(channel => channel.closed), true);
});

test("wrong detail identity and invalid counts cannot populate the interface", async () => {
    const f = fixture(); f.queues.detail.push(booking({id: "wrong-owner", note: "WRONG REQUEST"}));
    await f.start();
    assert.equal(f.$("requestDetail").textContent.includes("WRONG REQUEST"), false);
    assert.throws(() => Requests.validatePage(f.page({verifiedRequestCount: -1}), 0));
    assert.throws(() => Requests.validatePage(f.page({items: [booking(), booking()]}), 0));
    assert.throws(() => Requests.validateSummary({...summary, totalProperties: NaN}));
    assert.throws(() => Requests.validateRequest(booking({status: "CONFIRMED"})));
    f.component.stop();
});

test("server names are text only; date rendering requires an explicit timestamp timezone", async () => {
    const f = fixture({initial: [booking({propertyName: '<img src=x onerror="boom()">'})]});
    await f.start(); assert.match(f.$("requestDetail").textContent, /<img src=/);
    assert.match(Requests.date("2026-12-10T20:00:00Z"), /11 Dec 2026.*01:30 IST/);
    assert.equal(Requests.date("2026-12-10T20:00:00"), "Not recorded");
    f.component.stop();
});

test("landlord integration retains property controls and moves only landlord navigation", () => {
    const root = path.resolve(__dirname, "../../main/resources/static");
    const html = fs.readFileSync(path.join(root, "landlord.html"), "utf8");
    const js = fs.readFileSync(path.join(root, "js/landlord.js"), "utf8");
    const menu = html.slice(html.indexOf('<details id="managementMenu"'), html.indexOf('</details>'));
    assert.deepEqual([...menu.matchAll(/data-host-route="[^"]+">([^<]+)</g)].map(match => match[1]),
        ["Dashboard", "Terms &amp; Conditions", "Account", "Add Property"]);
    assert.equal(html.includes('<span class="subtitle">Landlord dashboard</span>'), false);
    assert.equal(html.includes('id="dashboardTitle">Verified properties'), false);
    assert.equal(html.includes('src="/js/customer-request-inbox.js"'), false);
    for (const id of ["propertyCatalogue", "propertyPanel", "sessionHistory", "locationForm", "logout"]) assert.match(html, new RegExp('id="' + id + '"'));
    assert.match(js, /if \(isBackgroundRead\(\) && \$\("dashboard"\)\.hidden\)/);
    assert.match(js, /backgroundNextAt = 0;\s+requestBackgroundRefresh\(\);/);
    assert.match(js, /propertyHistory\.sync\(properties/);
    assert.match(js, /createCardVisibilitySwitch\(property\)/);
});

test("catalogue validates sessionActive alias and retains one unchanged canonical session flag", () => {
    const property = {id: "property-1", liveSession: false, verificationStatus: "VERIFIED", locationVerified: true};
    const source = {...property, sessionActive: false};
    assert.deepEqual(Requests.catalogue([source]), [property]);
    assert.equal(source.sessionActive, false);
    assert.throws(() => Requests.catalogue([{...source, sessionActive: true}]), /session state/);
    assert.throws(() => Requests.catalogue([property]), /session state/);
    assert.throws(() => Requests.catalogue({items: []}), /catalogue/);
});

function backgroundHarness({hidden = true, profileWork = async () => {}} = {}) {
    const vm = require("node:vm");
    const source = fs.readFileSync(path.resolve(__dirname, "../../main/resources/static/js/landlord.js"), "utf8");
    const start = source.indexOf("    async function executeBackgroundRefresh(");
    const end = source.indexOf("\n    const propertyPath", start);
    assert.ok(start >= 0 && end > start);
    const dashboard = {hidden, dataset: {}, querySelectorAll: () => []};
    const summaryButton = {disabled: false};
    const observations = {runs: 0, catalogueReads: 0, profileReads: 0, schedules: [], notes: []};
    const context = vm.createContext({dashboard, summaryButton, observations,
        document: {hidden: false}, profileWork, Date: {now: () => 1000}});
    vm.runInContext(`
        let generation = 1, token = "landlord", busy = false;
        let backgroundRequested = true, backgroundEpoch = null;
        let catalogueFresh = true, backgroundFailures = 0, backgroundNextAt = 60000, lastRefresh = 0;
        const pendingVisibilityWrites = new Map();
        const REFRESH_MIN_MS = 5000;
        const $ = () => dashboard;
        const isBackgroundRead = () => backgroundEpoch === generation;
        const setChangedText = (...args) => observations.notes.push(args);
        const hostOnboarding = {refresh: async () => { observations.profileReads++; await profileWork(); }};
        const refresh = async () => { observations.catalogueReads++; catalogueFresh = true; };
        const run = async work => {
            observations.runs++; busy = true; summaryButton.disabled = true;
            try { await work(); } finally { busy = false; summaryButton.disabled = false; }
        };
        const scheduleBackgroundRefresh = () => observations.schedules.push({
            requested: backgroundRequested, nextAt: backgroundNextAt, lastRefresh, busy, backgroundEpoch
        });
        ${source.slice(start, end)}
        globalThis.harness = {
            execute: () => executeBackgroundRefresh(generation),
            navigate: () => {
                dashboard.hidden = false; catalogueFresh = false;
                backgroundRequested = true; backgroundNextAt = 0; lastRefresh = 0;
            },
            setBusy: value => { busy = value; },
            setWriting: value => { if (value) pendingVisibilityWrites.set("property-1", true); else pendingVisibilityWrites.clear(); },
            logout: () => { generation++; token = null; backgroundEpoch = null; },
            state: () => ({busy, catalogueFresh, backgroundFailures, backgroundNextAt, lastRefresh, backgroundEpoch})
        };
    `, context);
    return {component: context.harness, dashboard, summaryButton, observations};
}

test("hidden catalogue profile refresh never acquires global busy or disables summary controls", async () => {
    const pending = deferred();
    const f = backgroundHarness({profileWork: () => pending.promise});
    const work = f.component.execute(); await flush();
    assert.equal(f.observations.profileReads, 1);
    assert.equal(f.observations.runs, 0);
    assert.equal(f.observations.catalogueReads, 0);
    assert.equal(f.component.state().busy, false);
    assert.equal(f.summaryButton.disabled, false);
    assert.equal(f.dashboard.dataset.backgroundSync, undefined);
    pending.resolve(); await work;
    assert.equal(f.component.state().backgroundFailures, 0);
    assert.equal(f.component.state().catalogueFresh, true);
});

test("entering My Properties during a hidden profile read preserves immediate queued refresh", async () => {
    const pending = deferred();
    const f = backgroundHarness({profileWork: () => pending.promise});
    const work = f.component.execute(); await flush();
    f.component.navigate();
    pending.resolve(); await work;
    const queued = f.observations.schedules.at(-1);
    assert.equal(queued.requested, true);
    assert.equal(queued.nextAt, 0);
    assert.equal(queued.lastRefresh, 0);
    assert.equal(queued.backgroundEpoch, null);
    assert.equal(f.component.state().backgroundFailures, 0);
    await f.component.execute();
    assert.equal(f.observations.runs, 1);
    assert.equal(f.observations.catalogueReads, 1);
});

test("failed hidden profile read does not lock controls or turn catalogue navigation into backoff", async () => {
    const pending = deferred();
    const f = backgroundHarness({profileWork: () => pending.promise});
    const work = f.component.execute(); await flush(); f.component.navigate();
    pending.reject(new Error("Temporary profile error")); await work;
    assert.equal(f.summaryButton.disabled, false);
    assert.equal(f.component.state().backgroundFailures, 0);
    assert.equal(f.observations.schedules.at(-1).nextAt, 0);
    assert.equal(f.observations.notes.length, 1);
});

test("background entry still respects current mutations and ignores a departed session", async () => {
    const pending = deferred();
    const f = backgroundHarness({profileWork: () => pending.promise});
    f.component.setBusy(true); await f.component.execute();
    f.component.setBusy(false); f.component.setWriting(true); await f.component.execute();
    assert.equal(f.observations.profileReads, 0);
    f.component.setWriting(false);
    const work = f.component.execute(); await flush();
    f.component.logout(); pending.resolve(); await work;
    assert.equal(f.observations.schedules.length, 0);
    assert.equal(f.summaryButton.disabled, false);
});
