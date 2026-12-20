"use strict";

const {test} = require("node:test");
const assert = require("node:assert/strict");
const {mount} = require("../../main/resources/static/js/customer-shell.js");

// Minimal DOM for behavioral tests. Browser layout remains a separate check.
class Node {
    constructor(tag, className = "", id = "") {
        this.tagName = tag.toUpperCase();
        this.children = [];
        this.parentNode = null;
        this.attributes = new Map();
        this.events = new Map();
        this.className = className;
        this.id = id;
        this.textContent = "";
        this.hidden = false;
        this.classList = {
            add: value => {
                this.className = [...new Set([...this.classes(), value])].join(" ");
            },
            remove: value => {
                this.className = this.classes().filter(item => item !== value).join(" ");
            },
            contains: value => this.classes().includes(value)
        };
    }
    classes() { return this.className.split(/\s+/).filter(Boolean); }
    setAttribute(name, value) { this.attributes.set(name, String(value)); }
    getAttribute(name) { return this.attributes.get(name) ?? null; }
    appendChild(node) { return this.insertBefore(node, null); }
    insertBefore(node, before) {
        node.remove();
        const index = before ? this.children.indexOf(before) : this.children.length;
        assert.notEqual(index, -1);
        this.children.splice(index, 0, node);
        node.parentNode = this;
        return node;
    }
    remove() {
        if (this.parentNode) {
            const siblings = this.parentNode.children;
            siblings.splice(siblings.indexOf(this), 1);
            this.parentNode = null;
        }
    }
    replaceChildren(...nodes) {
        for (const child of [...this.children]) child.remove();
        this.textContent = "";
        for (const child of nodes) this.appendChild(child);
    }
    contains(node) { return this === node || this.children.some(child => child.contains(node)); }
    querySelectorAll(selector) {
        const result = [];
        for (const child of this.children) {
            if ((selector.startsWith(".") && child.classes().includes(selector.slice(1))) ||
                    (!selector.startsWith(".") && child.tagName === selector.toUpperCase())) {
                result.push(child);
            }
            result.push(...child.querySelectorAll(selector));
        }
        return result;
    }
    querySelector(selector) { return this.querySelectorAll(selector)[0] || null; }
    addEventListener(type, callback) {
        const listeners = this.events.get(type) || [];
        listeners.push(callback);
        this.events.set(type, listeners);
    }
    click() {
        const event = {preventDefault() {}};
        for (const callback of this.events.get("click") || []) callback(event);
    }
}

function fixture({details = false, hostAnchor = false} = {}) {
    const body = new Node("body");
    const header = new Node("header", details ? "hotel-topbar" : "topbar");
    const brand = new Node("a", "brand");
    const actions = new Node("div", "topbar-actions");
    const host = new Node(hostAnchor ? "a" : "button", "host-button", "becomeHostBtn");
    const account = new Node("button", "account-button", "accountBtn");
    const forgotten = new Node("a");
    forgotten.setAttribute("href", "/forgot-password.html?role=TENANT");
    const outsideRecovery = new Node("a");
    outsideRecovery.setAttribute("href", "/forgot-password.html");
    const terms = new Node("a");
    terms.setAttribute("href", "/terms.html");
    for (const node of [host, account, forgotten, terms]) actions.appendChild(node);
    header.appendChild(brand);
    header.appendChild(actions);
    body.appendChild(header);
    body.appendChild(outsideRecovery);

    const map = new Node("section", "map-section");
    const controls = new Node("div", "map-controls");
    const input = new Node("input", "", "locationSearch");
    input.value = "Kolkata";
    const search = new Node("button", "", "searchLocationBtn");
    const locate = new Node("button", "locate-button", "locateMeBtn");
    for (const node of [input, search, locate]) controls.appendChild(node);
    if (!details) {
        map.appendChild(controls);
        body.appendChild(map);
    }
    const document = {
        body,
        querySelector: selector => body.querySelector(selector),
        createElement: tag => new Node(tag),
        createElementNS: (_namespace, tag) => new Node(tag),
        getElementById(id) {
            const walk = node => node.id === id ? node :
                node.children.map(walk).find(Boolean) || null;
            return walk(body);
        }
    };
    const navigation = [];
    const window = {
        location: {
            href: "http://localhost:8081/",
            assign: path => navigation.push(path)
        },
        fetch() { throw new Error("The header must not issue network requests."); },
        setInterval() { throw new Error("The header must not introduce polling."); }
    };
    return {body, header, actions, host, account, forgotten, outsideRecovery, terms,
        map, controls, input, search, locate, document, window, navigation};
}

test("moving search into the header retains original nodes, input and listeners", () => {
    const f = fixture();
    let searches = 0;
    let locations = 0;
    f.search.addEventListener("click", () => searches++);
    f.locate.addEventListener("click", () => locations++);

    assert.equal(mount(f.document, f.window), true);
    assert.equal(f.controls.parentNode, f.header);
    assert.equal(f.header.children.indexOf(f.controls) + 1, f.header.children.indexOf(f.actions));
    assert.equal(f.document.getElementById("locationSearch"), f.input);
    assert.equal(f.input.value, "Kolkata");
    assert.equal(f.controls.classList.contains("map-controls"), false);
    assert.equal(f.map.contains(f.controls), false);
    f.search.click();
    f.locate.click();
    assert.equal(searches, 1);
    assert.equal(locations, 1);
    assert.equal(f.locate.getAttribute("aria-label"), "Find current location");
    assert.equal(f.locate.children[0].tagName, "SVG");
});

test("recovery removal is confined to header links; other links stay available", () => {
    const f = fixture();
    mount(f.document, f.window);
    assert.equal(f.forgotten.parentNode, null);
    assert.equal(f.outsideRecovery.parentNode, f.body);
    assert.equal(f.terms.parentNode, f.actions);
});

test("host navigation is same-origin and mounting twice does not duplicate actions", () => {
    const f = fixture();
    assert.equal(mount(f.document, f.window), true);
    assert.equal(mount(f.document, f.window), false);
    f.host.click();
    assert.deepEqual(f.navigation, ["/dashboard"]);
});

test("native host anchors remain anchors with their landlord destination", () => {
    const f = fixture({hostAnchor: true});
    mount(f.document, f.window);
    assert.equal(f.host.tagName, "A");
    assert.equal(f.host.getAttribute("href"), "/dashboard");
    assert.equal(f.host.events.has("click"), false);
});

test("account opens the shared account menu and remains keyboard-addressable", () => {
    const f = fixture();
    const opened = [];
    f.window.OnlyRoomsCustomerAccount = {open: view => opened.push(view)};
    mount(f.document, f.window);
    f.account.click();
    assert.deepEqual(opened, ["menu"]);
    assert.equal(f.account.getAttribute("aria-haspopup"), "dialog");
    assert.equal(f.header.querySelector(".customer-header-notice").hidden, true);
});

test("unavailable account module reports a local error and recovers on retry", () => {
    const f = fixture();
    mount(f.document, f.window);
    assert.doesNotThrow(() => f.account.click());
    const notice = f.header.querySelector(".customer-header-notice");
    assert.equal(notice.hidden, false);
    assert.equal(notice.getAttribute("role"), "status");
    let opened = false;
    f.window.OnlyRoomsCustomerAccount = {open: () => { opened = true; }};
    f.account.click();
    assert.equal(opened, true);
    assert.equal(notice.hidden, true);
});

test("hotel details get the account header without manufacturing another map search", () => {
    const f = fixture({details: true});
    mount(f.document, f.window);
    assert.equal(f.body.classList.contains("or-customer-shell"), true);
    assert.equal(f.header.querySelector(".customer-search"), null);
    assert.equal(f.account.getAttribute("aria-haspopup"), "dialog");
});

test("an incomplete map control group stays intact instead of moving partial controls", () => {
    const f = fixture();
    f.locate.remove();
    mount(f.document, f.window);
    assert.equal(f.controls.parentNode, f.map);
    assert.equal(f.controls.classList.contains("map-controls"), true);
    assert.equal(f.header.classList.contains("customer-header-with-search"), false);
});
