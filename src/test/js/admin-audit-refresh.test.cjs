"use strict";

const {test} = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

const source = fs.readFileSync(path.join(__dirname, "../../main/resources/static/js/admin.js"), "utf8");

// Execute the real production functions with a small DOM/network harness;
// no copy of the request queue implementation lives in this test.
function section(start, end) {
    const from = source.indexOf(start);
    const to = source.indexOf(end, from + start.length);
    assert.ok(from >= 0 && to > from, "Production section is present: " + start);
    return source.slice(from, to);
}

class Element {
    constructor(fragment = false) { this.fragment = fragment; this.children = []; this._text = ""; this.hidden = false; this.disabled = false; }
    set textContent(value) { this._text = String(value); this.children = []; }
    get textContent() { return this._text + this.children.map(child => child.textContent).join(""); }
    appendChild(child) { this.children.push(child); return child; }
    replaceChildren(...children) {
        this._text = "";
        this.children = children.flatMap(child => child.fragment ? child.children : [child]);
    }
}

function response(label, page = 0, status = 200) {
    const body = status === 200 ? {page, totalPages: 8,
        items: [{action: label, outcome: "COMPLETED", occurredAt: "2026-12-10T12:00:00"}]} : {message: label};
    return {status, ok: status >= 200 && status < 300,
        headers: new Headers({"Content-Type": "application/json"}), json: async () => body};
}

const flush = async () => { for (let n = 0; n < 16; n++) await Promise.resolve(); };

function setup() {
    const calls = [], signIns = [], store = new Map([["access", "admin-a"]]);
    const el = Object.fromEntries(["auditList", "auditLoading", "auditEmpty", "auditPage", "auditPrevious", "auditNext"]
        .map(key => [key, new Element()]));
    const context = vm.createContext({Headers, AbortController, el,
        document: {createElement: () => new Element(), createDocumentFragment: () => new Element(true)},
        sessionStorage: {getItem: key => store.get(key) ?? null, removeItem: key => store.delete(key)},
        showLogin: value => signIns.push(value), date: value => value,
        fetch(url, options) {
            let resolve;
            const promise = new Promise(done => { resolve = done; });
            calls.push({url, options, resolve});
            return promise;
        }
    });
    const declarations = `
        const API = {audit: "/api/admin/audit-logs"};
        const TOKEN_KEY = "access", USER_KEY = "identity";
        let auditPage = 0, auditTotalPages = 0, auditLoading = false;
        let auditRead = null, auditQueuedPage = null, auditSessionToken = null, auditGeneration = 0;
    `;
    vm.runInContext(declarations +
        section("    function token()", "    function message(") +
        section("    async function readResponse(", "    // --------------------------------------------------\n    // DOM HELPERS") +
        section("    function text(", "    function button(") +
        section("    function auditIsCurrent(", "    // --------------------------------------------------\n    // DASHBOARD DATA SYNCHRONIZATION") +
        `globalThis.harness = {loadAudit, clearSession,
            state: () => ({page: auditPage, loading: auditLoading, queued: auditQueuedPage})};`, context);
    return {api: context.harness, calls, el, signIns,
        setToken: value => value === null ? store.delete("access") : store.set("access", value),
        token: () => store.get("access")};
}

test("audit changes arriving during a read coalesce into one awaited follow-up without polling", async () => {
    const f = setup();
    const first = f.api.loadAudit();
    const queued = f.api.loadAudit();
    for (let n = 0; n < 20; n++) f.api.loadAudit();
    assert.equal(queued, first);
    assert.equal(f.calls.length, 1);
    f.calls[0].resolve(response("Earlier audit")); await flush();
    assert.equal(f.calls.length, 2);
    assert.equal(f.api.state().loading, true);
    f.calls[1].resolve(response("Host approval")); await queued;
    assert.equal(f.calls.length, 2);
    assert.ok(f.el.auditList.textContent.includes("Host approval"));
    assert.equal(f.api.state().loading, false);
    assert.equal(f.calls[1].options.headers.get("Authorization"), "Bearer admin-a");
    assert.equal(f.calls[1].options.cache, "no-store");
    assert.equal(f.calls[1].options.credentials, "omit");
});

test("a refresh during page navigation preserves the requested page", async () => {
    const f = setup(); const work = f.api.loadAudit(2); f.api.loadAudit();
    f.calls[0].resolve(response("Page two", 2)); await flush();
    assert.equal(f.calls[1].url, "/api/admin/audit-logs?page=2&size=20");
    f.calls[1].resolve(response("Updated page two", 2)); await work;
    assert.equal(f.api.state().page, 2);
});

test("the latest explicit requested page survives later generic refreshes", async () => {
    const f = setup(); const work = f.api.loadAudit(2);
    f.api.loadAudit(4); f.api.loadAudit();
    f.calls[0].resolve(response("Page two", 2)); await flush();
    assert.equal(f.calls[1].url, "/api/admin/audit-logs?page=4&size=20");
    f.calls[1].resolve(response("Page four", 4)); await work;
    assert.equal(f.api.state().page, 4);
    assert.equal(f.el.auditPage.textContent, "Page 5 of 8");
});

test("an older unauthorized audit response cannot sign out a new administrator", async () => {
    const f = setup(); const old = f.api.loadAudit();
    f.setToken("admin-b"); const next = f.api.loadAudit();
    assert.equal(f.calls[0].options.signal.aborted, true);
    f.calls[1].resolve(response("New administrator data")); await next;
    f.calls[0].resolve(response("Old session expired", 0, 401)); await old;
    assert.equal(f.token(), "admin-b");
    assert.equal(f.signIns.length, 0);
    assert.ok(f.el.auditList.textContent.includes("New administrator data"));
    assert.equal(f.calls[1].options.headers.get("Authorization"), "Bearer admin-b");
});

test("logout and re-login with the same token cannot revive an old audit read", async () => {
    const f = setup(); const old = f.api.loadAudit();
    f.api.clearSession(); f.setToken("admin-a"); const next = f.api.loadAudit();
    f.calls[0].resolve(response("Old rows")); await old;
    assert.equal(f.el.auditList.textContent, "");
    assert.equal(f.api.state().loading, true, "old completion must not clear a new request's loading state");
    assert.equal(f.el.auditNext.disabled, true);
    f.calls[1].resolve(response("New rows")); await next;
    assert.ok(f.el.auditList.textContent.includes("New rows"));
    assert.equal(f.api.state().loading, false);
});

test("logout clears both visible audit data and a queued read", async () => {
    const f = setup(); const old = f.api.loadAudit(); const queued = f.api.loadAudit(3);
    f.api.clearSession();
    assert.equal(f.calls[0].options.signal.aborted, true);
    f.calls[0].resolve(response("Old audit")); await Promise.all([old, queued]);
    assert.equal(f.calls.length, 1);
    assert.equal(f.el.auditList.textContent, "");
    assert.equal(f.token(), undefined);
    assert.equal(f.api.state().queued, null);
});

test("a queued audit read is not lost when the current read fails", async () => {
    const f = setup(); const work = f.api.loadAudit(); f.api.loadAudit(1);
    f.calls[0].resolve(response("Temporary failure", 0, 500)); await flush();
    assert.equal(f.calls.length, 2);
    f.calls[1].resolve(response("Recovered audit", 1)); await work;
    assert.equal(f.api.state().page, 1);
    assert.ok(f.el.auditList.textContent.includes("Recovered audit"));
});

test("a failed unqueued refresh preserves existing rows and allows a subsequent retry", async () => {
    const f = setup(); const initial = f.api.loadAudit();
    f.calls[0].resolve(response("Saved audit")); await initial;
    const failing = f.api.loadAudit();
    const expectedFailure = assert.rejects(failing, /Read unavailable/);
    f.calls[1].resolve(response("Read unavailable", 0, 503)); await expectedFailure;
    assert.ok(f.el.auditList.textContent.includes("Saved audit"));
    assert.equal(f.api.state().loading, false);
    const retry = f.api.loadAudit(); f.calls[2].resolve(response("Fresh audit")); await retry;
    assert.ok(f.el.auditList.textContent.includes("Fresh audit"));
});
