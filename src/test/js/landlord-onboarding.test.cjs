"use strict";
const {test} = require("node:test");
const assert = require("node:assert/strict");
const Core = require("../../main/resources/static/js/landlord-onboarding-core.js");
const {create} = require("../../main/resources/static/js/landlord-onboarding.js");

// Behavior-oriented DOM: unsafe HTML is rejected and async event.currentTarget
// has browser semantics, so handlers must capture forms before awaiting APIs.
class Element {
    constructor(tag, doc) {
        this.tagName = tag.toUpperCase(); this.ownerDocument = doc; this.children = [];
        this.events = new Map(); this.attributes = new Map(); this.dataset = {};
        this.hidden = false; this.disabled = false; this.checked = false;
        this.className = ""; this._text = ""; this._value = "";
        this.classList = {toggle: (name, state) => {
            const names = new Set(this.className.split(/\s+/).filter(Boolean));
            if (state) names.add(name); else names.delete(name); this.className = [...names].join(" ");
        }};
    }
    set innerHTML(value) { throw new Error("Unsafe HTML: " + value); }
    set textContent(value) { this.children = []; this._text = String(value); }
    get textContent() { return this._text + this.children.map(child => child.textContent).join(""); }
    set value(value) { this._value = String(value); }
    get value() { return this.tagName === "SELECT" && !this._value ? this.children[0]?.value || "" : this._value; }
    append(...children) { for (const child of children) { child.parentNode = this; this.children.push(child); } }
    replaceChildren(...children) { this.children = []; this._text = ""; this.append(...children); }
    setAttribute(key, value) { this.attributes.set(key, String(value)); }
    getAttribute(key) { return this.attributes.get(key) ?? null; }
    removeAttribute(key) { this.attributes.delete(key); }
    matches(selector) {
        if (selector === "[data-host-route]") return Boolean(this.dataset.hostRoute);
        if (selector === "button:not(:disabled)") return this.tagName === "BUTTON" && !this.disabled;
        if (selector.startsWith("#")) return this.id === selector.slice(1);
        return this.tagName === selector.toUpperCase();
    }
    querySelectorAll(selector) {
        const result = [];
        for (const child of this.children) {
            if (selector.split(",").some(part => child.matches(part.trim()))) result.push(child);
            result.push(...child.querySelectorAll(selector));
        }
        return result;
    }
    querySelector(selector) { return this.querySelectorAll(selector)[0] || null; }
    get elements() {
        const controls = this.querySelectorAll("input,select,textarea,button");
        controls.namedItem = name => controls.find(control => control.name === name) || null;
        return controls;
    }
    reset() { for (const field of this.elements) { if (field.tagName !== "BUTTON") { field.value = ""; field.checked = false; } } }
    reportValidity() {
        if (this.tagName === "FORM") return this.elements.every(field => field.reportValidity());
        if (this.disabled) return true;
        if (this.required && !this.value) return false;
        return !(this.pattern && this.value && !new RegExp("^(?:" + this.pattern + ")$").test(this.value));
    }
    focus() { this.ownerDocument.activeElement = this; }
    addEventListener(type, listener) { this.events.set(type, [...(this.events.get(type) || []), listener]); }
    async fire(type, extra = {}) {
        const event = {target: this, currentTarget: this, preventDefault() {}, ...extra};
        const work = (this.events.get(type) || []).map(listener => listener(event));
        event.currentTarget = null;
        await Promise.all(work);
    }
    click() { return this.disabled ? Promise.resolve() : this.fire("click"); }
}

const user = {id: "host-1", role: "LANDLORD", email: "owner@example.test", phone: "9876543210", emailVerified: true, phoneVerified: true};
const savedProfile = {id: "profile-1", userId: user.id, landlordType: "HOTEL_OWNER", address: "Park Street",
    city: "Kolkata", state: "West Bengal", postalCode: "700016", profileLocked: false, verificationStatus: "PENDING"};
const fail = (status, message) => Object.assign(new Error(message), {status});
const tick = async () => { await new Promise(setImmediate); await new Promise(setImmediate); };

function fixture({pathname = "/dashboard", initialProfile = null, initialApplication = null, route, authenticate, quick = false} = {}) {
    const doc = {};
    doc.createElement = tag => new Element(tag, doc);
    doc.body = doc.createElement("body");
    doc.getElementById = id => doc.body.querySelector("#" + id);
    doc.querySelectorAll = selector => doc.body.querySelectorAll(selector);
    const add = (tag, id, parent = doc.body) => { const result = doc.createElement(tag); result.id = id; parent.append(result); return result; };
    for (const id of ["loginView", "dashboard", "hostWorkspace", "hostVerifySection", "hostVerifyCodeSection"]) add("section", id);
    for (const id of ["hostAuthIntro", "loginMessage", "hostVerifyDestination", "message", "hostActivationNotice"]) add("p", id);
    const navigation = add("nav", "hostNavigation");
    for (const [name, id] of [["signin", "hostSignInTab"], ["register", "hostRegisterTab"], ["profile", "profileLink"], ["create", "createLink"], ["properties", "propertiesLink"]]) {
        const link = add("a", id, navigation); link.dataset.hostRoute = name;
    }
    const forms = {
        loginForm: [["email", "email"], ["password", "password"]],
        hostRegisterForm: [["fullName"], ["email"], ["phone"], ["password"], ["confirmPassword"]],
        hostVerifyCodeForm: [["otp"]]
    };
    for (const [id, fields] of Object.entries(forms)) {
        const form = add("form", id);
        for (const [name, inputId] of fields) { const input = add("input", inputId || "", form); input.name = name; }
    }
    for (const id of ["loginButton", "hostRegisterSubmit", "hostVerifyCodeSubmit", "hostVerifyChange", "hostVerifyResend", "editPropertyButton"]) add("button", id);
    const win = {document: doc, location: {pathname}, events: new Map(), addEventListener(type, callback) { this.events.set(type, callback); }};
    win.history = {pushState: (_state, _unused, path) => { win.location.pathname = path; }, replaceState: (_state, _unused, path) => { win.location.pathname = path; }};
    const quickTransitions = [];
    if (quick) {
        const root = add("section", "hostQuickAuth");
        const emailOption = add("button", "hostUseLegacy", root);
        add("button", "hostReturnQuick");
        add("button", "hostRegisterReturnQuick");
        win.OnlyRoomsQuickHostAuth = {create({onLegacy}) {
            let visible = false, busy = false;
            emailOption.addEventListener("click", () => { if (!busy && visible) onLegacy(); });
            return {
                setVisible(value) {
                    root.hidden = !value;
                    if (value !== visible) quickTransitions.push(value);
                    visible = value;
                },
                setBusy(value) { busy = value; emailOption.disabled = value; }
            };
        }};
    }
    const state = {profile: initialProfile, application: initialApplication, calls: [], logins: [], saves: [], reconciles: 0, changes: 0, selected: null, views: []};
    const api = async (url, options = {}) => {
        state.calls.push({url, ...options});
        if (route) { const answer = await route(url, options, state); if (answer !== undefined) return answer; }
        if (url === "/api/landlord/host-application/capabilities") return {enabled: true, mode: "DEMO_MANUAL_REVIEW"};
        if (url === "/api/landlord/profile") {
            if (options.method) state.profile = {...savedProfile, ...options.body};
            if (!state.profile) throw fail(404, "Landlord profile not found");
            return {...state.profile};
        }
        if (url === "/api/landlord/host-application") {
            if (options.method) state.application = {id: "app-1", landlordId: user.id, status: "PENDING"};
            if (!state.application) throw fail(404, "Application not found");
            return {...state.application};
        }
        if (url === "/api/properties" && options.method === "POST") return {id: "property-1", landlordId: user.id, ...options.body, verificationStatus: "PENDING", liveSession: false};
        return {message: "Success"};
    };
    const component = create({window: win, document: doc, core: Core, api,
        acceptLogin: quick ? async () => component.authenticated(user) : undefined,
        authenticate: async (email, password, check) => {
            state.logins.push({email, password});
            if (authenticate) {
                const response = await authenticate(email, password, state);
                check?.();
                if (response) return response;
            }
            await component.authenticated(user);
        },
        getSelectedProperty: () => state.selected,
        onViewChange: (view, focus) => state.views.push({view, focus}),
        onPropertySaved: async (property, action) => state.saves.push({property, action}),
        onProfileChanged: () => state.changes++,
        reconcileProperties: async () => { state.reconciles++; }
    });
    const set = (id, data) => { const form = doc.getElementById(id); for (const [name, value] of Object.entries(data)) {
        const field = form.elements.namedItem(name); assert.ok(field, name); if (field.type === "checkbox") field.checked = value; else field.value = value;
    }};
    return {component, doc, win, state, $: doc.getElementById, set, quickTransitions};
}

test("direct register route shows the registration tab and existing private route resumes after sign-in", async t => {
    const f = fixture({pathname: "/dashboard/register"}); t.after(() => f.component.reset());
    assert.equal(f.$("hostRegisterForm").hidden, false);
    assert.equal(f.$("loginForm").hidden, true);
    f.component.navigate("create");
    assert.equal(f.$("loginForm").hidden, false);
    f.state.profile = {...savedProfile};
    await f.component.authenticated(user);
    assert.equal(f.win.location.pathname, "/dashboard/properties/new");
    assert.ok(f.$("hostPropertyForm"));
});

test("registration, email OTP, phone OTP and automatic sign-in use one ordered auth flow", async t => {
    const f = fixture({pathname: "/dashboard/register"}); t.after(() => f.component.reset());
    f.set("hostRegisterForm", {fullName: "Demo Host", email: user.email, phone: user.phone, password: "Password123", confirmPassword: "Password123"});
    await f.$("hostRegisterForm").fire("submit");
    assert.equal(f.state.calls[0].url, "/api/users/register");
    assert.equal(f.state.calls[0].body.role, "LANDLORD");
    assert.equal(f.$("hostRegisterForm").elements.namedItem("password").value, "");
    f.set("hostVerifyCodeForm", {otp: "123456"});
    await f.$("hostVerifyCodeForm").fire("submit");
    assert.equal(f.state.logins.length, 0);
    await f.$("hostVerifyResend").click();
    f.set("hostVerifyCodeForm", {otp: "654321"});
    await f.$("hostVerifyCodeForm").fire("submit");
    assert.deepEqual(f.state.logins, [{email: user.email, password: "Password123"}]);
    assert.equal(f.win.location.pathname, "/dashboard/profile");
    assert.equal(f.$("loginView").hidden, true);
    assert.ok(f.$("hostProfileForm"));
    assert.equal(f.$("loginButton").disabled, false);
});

test("missing profile is normal onboarding, then save and application submission share the existing APIs", async t => {
    const f = fixture(); t.after(() => f.component.reset());
    await f.component.authenticated(user);
    assert.equal(f.$("hostWorkspace").hidden, false);
    assert.equal(f.component.canActivate(), false);
    f.set("hostProfileForm", {landlordType: savedProfile.landlordType, address: savedProfile.address,
        city: savedProfile.city, state: savedProfile.state, postalCode: savedProfile.postalCode});
    await f.$("hostProfileForm").fire("submit");
    assert.equal(f.state.calls.find(call => call.url === "/api/landlord/profile" && call.method).method, "POST");
    assert.equal(f.$("hostProfileSave").textContent, "Save profile");
    await f.$("hostApplicationSubmit").click();
    assert.equal(f.state.application.status, "PENDING");
    assert.equal(f.$("hostProfileSave").disabled, true);
    assert.equal(f.$("hostProfileForm").elements.namedItem("address").disabled, true);
    assert.equal(f.component.canActivate(), false);
});

test("stream-driven host approval changes eligibility and controls without replacing dirty form input", async t => {
    const f = fixture({pathname: "/dashboard/profile", initialProfile: {...savedProfile}}); t.after(() => f.component.reset());
    await f.component.authenticated(user);
    const form = f.$("hostProfileForm");
    f.set("hostProfileForm", {address: "Unsaved address draft"});
    await form.fire("input");
    assert.equal(f.$("hostApplicationSubmit").disabled, true);
    f.state.profile.verificationStatus = "VERIFIED";
    f.component.invalidate(); await f.component.refresh();
    assert.equal(f.$("hostProfileForm"), form);
    assert.equal(form.elements.namedItem("address").value, "Unsaved address draft");
    assert.equal(f.component.canActivate(), true);
    assert.ok(f.state.changes >= 2);
});

test("saving a new property returns the server DTO, stays pending/offline and preserves stay filters", async t => {
    const f = fixture({pathname: "/dashboard/properties/new", initialProfile: {...savedProfile}}); t.after(() => f.component.reset());
    await f.component.authenticated(user);
    f.set("hostPropertyForm", {propertyName: "New hotel", propertyType: "HOTEL", address: "Park Street", city: "Kolkata", state: "West Bengal", postalCode: "700016", latitude: "22.55", longitude: "88.36", nightlyPrice: "1800", dailyStayAvailable: true, hourlyStayAvailable: true});
    await f.$("hostPropertyForm").fire("submit");
    assert.equal(f.state.saves.length, 1);
    assert.equal(f.state.saves[0].property.liveSession, false);
    assert.equal(f.state.saves[0].property.verificationStatus, "PENDING");
    assert.equal(f.state.saves[0].property.hourlyStayAvailable, true);
    assert.equal(f.win.location.pathname, "/dashboard/properties");
    assert.equal(f.$("dashboard").hidden, false);
});

test("ambiguous property creation cannot be resubmitted until the catalogue is reconciled", async t => {
    const f = fixture({pathname: "/dashboard/properties/new", initialProfile: {...savedProfile},
        route: async (url, options) => { if (url === "/api/properties" && options.method === "POST") throw new Error("Network timeout"); }});
    t.after(() => f.component.reset());
    await f.component.authenticated(user);
    f.set("hostPropertyForm", {propertyName: "New hotel", propertyType: "HOTEL", address: "Park Street", city: "Kolkata", state: "West Bengal", postalCode: "700016", latitude: "22.55", longitude: "88.36"});
    await f.$("hostPropertyForm").fire("submit");
    assert.match(f.$("hostWorkspaceMessage").textContent, /not confirmed/);
    const submits = f.$("hostPropertyForm").elements.filter(field => field.type === "submit");
    assert.equal(submits[0].disabled, true);
    f.component.navigate("create");
    assert.equal(f.$("hostPropertyForm"), null);
    await f.$("hostCheckSubmission").click();
    assert.equal(f.state.reconciles, 1);
    f.component.navigate("create");
    assert.ok(f.$("hostPropertyForm"));
});

test("late profile reads cannot restore logged-out UI or another account's eligibility", async t => {
    let resolve;
    const f = fixture({pathname: "/dashboard/profile", route: async url => {
        if (url === "/api/landlord/profile") return new Promise(done => { resolve = done; });
    }}); t.after(() => f.component.reset());
    const pending = f.component.authenticated(user);
    await tick();
    assert.equal(f.component.canActivate(), false);
    f.component.reset(); resolve({...savedProfile, verificationStatus: "VERIFIED"});
    await pending;
    assert.equal(f.$("loginView").hidden, false);
    assert.equal(f.$("dashboard").hidden, true);
    assert.equal(f.component.canActivate(), false);
});

test("session restoration locks every auth action until its backend check settles", async t => {
    const f = fixture({pathname: "/dashboard/register"}); t.after(() => f.component.reset());
    f.component.setRestoring(true);
    assert.equal(f.$("loginButton").disabled, true);
    assert.equal(f.$("hostRegisterSubmit").disabled, true);
    f.component.navigate("signin");
    assert.equal(f.$("hostRegisterForm").hidden, false);
    f.component.setRestoring(false);
    assert.equal(f.$("hostRegisterSubmit").disabled, false);
});

test("passwordless host completes name after authentication before existing profile submission", async t => {
    const f = fixture({route: async (url, options) => {
        if (url === "/api/landlord/account/name") return {fullName: options.body.fullName};
    }});
    t.after(() => f.component.reset());
    await f.component.authenticated({...user, fullName: "", hostAuthMode: "DEMO_PHONE", hostIdentityReady: true,
        emailVerified: false, phoneVerified: false});
    assert.equal(f.win.location.pathname, "/dashboard/profile");
    f.set("hostProfileForm", {fullName: "New Demo Host", landlordType: savedProfile.landlordType, address: savedProfile.address,
        city: savedProfile.city, state: savedProfile.state, postalCode: savedProfile.postalCode});
    await f.$("hostProfileForm").fire("submit");
    const name = f.state.calls.findIndex(call => call.url === "/api/landlord/account/name");
    const profile = f.state.calls.findIndex(call => call.url === "/api/landlord/profile" && call.method === "POST");
    assert.ok(name >= 0 && profile > name);
    assert.deepEqual(f.state.calls[name].body, {fullName: "New Demo Host"});
    assert.equal(f.$("hostProfileForm").elements.namedItem("fullName").readOnly, true);
});


test("verified legacy email sign-in does not request an OTP", async t => {
    const f = fixture({initialProfile: savedProfile}); t.after(() => f.component.reset());
    f.set("loginForm", {email: user.email, password: "Password123"});
    await f.$("loginForm").fire("submit");
    assert.equal(f.$("loginView").hidden, true);
    assert.equal(f.state.calls.filter(c => c.url.includes("otp")).length, 0);
});

test("credential-checked incomplete account opens only its missing phone verification", async t => {
    const f = fixture({authenticate: async (_email, _secret, state) => state.logins.length === 1
        ? {email: user.email, phone: user.phone, emailVerified: true, phoneVerified: false} : null});
    t.after(() => f.component.reset());
    f.set("loginForm", {email: user.email, password: "Password123"});
    await f.$("loginForm").fire("submit");
    assert.equal(f.$("loginForm").hidden, true);
    assert.equal(f.$("hostVerifySection").hidden, false);
    assert.equal(f.$("dashboard").hidden, true);
    assert.equal(f.$("password").value, "");
    assert.equal(f.$("hostVerifyDestination").textContent, "Mobile ending 3210");
    assert.deepEqual(f.state.calls[0].body, {destination: user.phone, purpose: "PHONE_VERIFICATION"});
    f.set("hostVerifyCodeForm", {otp: "123456"});
    await f.$("hostVerifyCodeForm").fire("submit");
    assert.equal(f.state.logins.length, 2);
    assert.equal(f.$("loginView").hidden, true);
    assert.equal(f.state.calls.filter(c => c.url.endsWith("request-otp")).length, 1);
});

test("wrong credentials stay on sign-in and never request verification", async t => {
    const f = fixture({authenticate: async () => { throw fail(401, "RAW_SERVER_DETAILS"); }});
    t.after(() => f.component.reset());
    f.set("loginForm", {email: user.email, password: "Incorrect"});
    await f.$("loginForm").fire("submit");
    assert.equal(f.$("hostVerifySection").hidden, true);
    assert.equal(f.$("loginMessage").textContent, "Sign-in details are incorrect.");
    assert.equal(f.state.calls.length, 0);
});

test("verification cancellation clears the draft and requires a fresh password check", async t => {
    const f = fixture({authenticate: async () => ({email: user.email, phone: user.phone, emailVerified: false, phoneVerified: false})});
    t.after(() => f.component.reset());
    f.set("loginForm", {email: user.email, password: "Password123"});
    await f.$("loginForm").fire("submit");
    await f.$("hostVerifyChange").click();
    assert.equal(f.$("loginForm").hidden, false);
    assert.equal(f.$("hostVerifySection").hidden, true);
    assert.equal(f.$("password").value, "");
    assert.equal(f.$("hostVerifyCodeForm").elements.namedItem("otp").value, "");
    assert.equal(f.state.logins.length, 1);
});

test("a mismatched verification response never sends an OTP", async t => {
    const f = fixture({authenticate: async () => ({email: "other@example.test", phone: user.phone, emailVerified: false, phoneVerified: false})});
    t.after(() => f.component.reset());
    f.set("loginForm", {email: user.email, password: "Password123"});
    await f.$("loginForm").fire("submit");
    assert.equal(f.$("hostVerifySection").hidden, true);
    assert.equal(f.state.calls.length, 0);
});

test("a delayed password response after navigating back cannot start contact verification", async t => {
    let release;
    const f = fixture({authenticate: () => new Promise(done => { release = done; })});
    t.after(() => f.component.reset());
    f.set("loginForm", {email: user.email, password: "Password123"});
    const pending = f.$("loginForm").fire("submit");
    await tick();
    f.win.location.pathname = "/dashboard/register";
    f.win.events.get("popstate")();
    release({email: user.email, phone: user.phone, emailVerified: false, phoneVerified: false});
    await pending;
    assert.equal(f.$("hostVerifySection").hidden, true);
    assert.equal(f.state.calls.length, 0);
});


test("incorrect verification code gets a concise retry message without a session", async t => {
    const f = fixture({authenticate: async () => ({email: user.email, phone: user.phone, emailVerified: true, phoneVerified: false}),
        route: async url => { if (url.endsWith("verify-otp")) throw fail(400, "Incorrect OTP."); }});
    t.after(() => f.component.reset());
    f.set("loginForm", {email: user.email, password: "Password123"});
    await f.$("loginForm").fire("submit");
    f.set("hostVerifyCodeForm", {otp: "123456"});
    await f.$("hostVerifyCodeForm").fire("submit");
    assert.equal(f.$("loginMessage").textContent, "Incorrect verification code.");
    assert.equal(f.$("hostVerifySection").hidden, false);
    assert.equal(f.$("dashboard").hidden, true);
    assert.equal(f.state.logins.length, 1);
});


const registration = {fullName: "Demo Host", email: user.email, phone: user.phone,
    password: "Password123", confirmPassword: "Password123"};

test("register tab offers registration, opens its own form and returns to its own quick options", async t => {
    const f = fixture({pathname: "/dashboard/register", quick: true}); t.after(() => f.component.reset());
    assert.equal(f.$("hostUseLegacy").textContent, "Register with email and password");
    assert.equal(f.$("hostRegisterForm").hidden, true);
    await f.$("hostUseLegacy").click();
    assert.equal(f.$("hostQuickAuth").hidden, true);
    assert.equal(f.$("hostRegisterForm").hidden, false);
    assert.equal(f.$("loginForm").hidden, true);
    assert.equal(f.win.location.pathname, "/dashboard/register");
    f.set("hostRegisterForm", registration);
    await f.$("hostRegisterReturnQuick").click();
    assert.equal(f.$("hostQuickAuth").hidden, false);
    assert.equal(f.$("hostUseLegacy").textContent, "Register with email and password");
    assert.equal(f.$("hostRegisterForm").elements.namedItem("password").value, "");
    assert.equal(f.$("hostRegisterForm").elements.namedItem("confirmPassword").value, "");
    assert.deepEqual(f.state.calls, []);
});

test("sign-in and register tabs share a visible quick component without restarting it", async t => {
    const f = fixture({pathname: "/dashboard/sign-in", quick: true}); t.after(() => f.component.reset());
    assert.equal(f.$("hostUseLegacy").textContent, "Sign in with email and password");
    await f.$("hostRegisterTab").click();
    assert.equal(f.$("hostUseLegacy").textContent, "Register with email and password");
    await f.$("hostSignInTab").click();
    assert.equal(f.$("hostUseLegacy").textContent, "Sign in with email and password");
    assert.deepEqual(f.quickTransitions, [true]);
    await f.$("hostUseLegacy").click();
    assert.equal(f.$("loginForm").hidden, false);
    assert.equal(f.$("hostRegisterForm").hidden, true);
    f.set("loginForm", {email: user.email, password: "Password123"});
    await f.$("hostRegisterTab").click();
    assert.equal(f.$("password").value, "");
    assert.equal(f.$("hostUseLegacy").textContent, "Register with email and password");
    assert.deepEqual(f.state.calls, []);
});

test("email registration reachable with quick auth installed creates only one pending landlord and verifies contacts", async t => {
    let release;
    const f = fixture({pathname: "/dashboard/register", quick: true,
        route: url => url === "/api/users/register" ? new Promise(resolve => { release = resolve; }) : undefined});
    t.after(() => f.component.reset());
    await f.$("hostUseLegacy").click();
    f.set("hostRegisterForm", registration);
    const pending = f.$("hostRegisterForm").fire("submit");
    await tick();
    await f.$("hostRegisterForm").fire("submit");
    await f.$("hostSignInTab").click();
    assert.equal(f.win.location.pathname, "/dashboard/register");
    assert.equal(f.$("hostRegisterReturnQuick").disabled, true);
    assert.equal(f.state.calls.length, 1);
    assert.deepEqual(f.state.calls[0].body, {fullName: registration.fullName, email: user.email, phone: user.phone, password: registration.password, role: "LANDLORD"});
    release({id: user.id, role: "LANDLORD", emailVerified: false, phoneVerified: false});
    await pending;
    assert.equal(f.$("hostVerifySection").hidden, false);
    assert.equal(f.$("hostRegisterForm").hidden, true);
    assert.equal(f.$("hostRegisterForm").elements.namedItem("password").value, "");
    assert.equal(f.state.logins.length, 0);
    assert.equal(f.state.calls[1].body.purpose, "EMAIL_VERIFICATION");
    f.set("hostVerifyCodeForm", {otp: "123456"}); await f.$("hostVerifyCodeForm").fire("submit");
    assert.equal(f.state.logins.length, 0);
    await f.$("hostVerifyResend").click();
    assert.equal(f.state.calls.at(-1).body.purpose, "PHONE_VERIFICATION");
    f.set("hostVerifyCodeForm", {otp: "654321"}); await f.$("hostVerifyCodeForm").fire("submit");
    assert.equal(f.state.logins.length, 1);
    assert.equal(f.win.location.pathname, "/dashboard/profile");
    assert.equal(f.state.calls.filter(c => c.url === "/api/users/register").length, 1);
});

test("hidden legacy forms cannot submit and local password mismatch never reaches the API", async t => {
    const f = fixture({pathname: "/dashboard/register", quick: true}); t.after(() => f.component.reset());
    f.set("hostRegisterForm", registration);
    await f.$("hostRegisterForm").fire("submit");
    f.set("loginForm", {email: user.email, password: "Password123"});
    await f.$("loginForm").fire("submit");
    await f.$("hostUseLegacy").click();
    f.set("hostRegisterForm", {...registration, confirmPassword: "WrongPassword"});
    await f.$("hostRegisterForm").fire("submit");
    assert.equal(f.$("loginMessage").textContent, "Passwords do not match.");
    assert.deepEqual(f.state.calls, []);
    assert.deepEqual(f.state.logins, []);
});

test("failed email registration keeps the form, releases controls and hides technical errors", async t => {
    const f = fixture({pathname: "/dashboard/register", quick: true,
        route: url => { if (url === "/api/users/register") throw fail(409, "private database index detail"); }});
    t.after(() => f.component.reset());
    await f.$("hostUseLegacy").click();
    f.set("hostRegisterForm", registration);
    await f.$("hostRegisterForm").fire("submit");
    assert.equal(f.$("hostRegisterForm").hidden, false);
    assert.equal(f.$("hostVerifySection").hidden, true);
    assert.equal(f.$("hostRegisterSubmit").disabled, false);
    assert.equal(f.state.calls.length, 1);
    assert.equal(f.state.logins.length, 0);
    assert.doesNotMatch(f.$("loginMessage").textContent, /database|index|private/);
});

test("cancelling registration verification routes to sign-in without creating a session", async t => {
    const f = fixture({pathname: "/dashboard/register", quick: true}); t.after(() => f.component.reset());
    await f.$("hostUseLegacy").click();
    f.set("hostRegisterForm", registration);
    await f.$("hostRegisterForm").fire("submit");
    await f.$("hostVerifyChange").click();
    assert.equal(f.win.location.pathname, "/dashboard/sign-in");
    assert.equal(f.$("loginForm").hidden, false);
    assert.equal(f.$("hostVerifySection").hidden, true);
    assert.equal(f.state.logins.length, 0);
    assert.equal(f.$("password").value, "");
});


test("email back arrows appear only for the active email form and return locally", async t => {
    const f = fixture({pathname: "/dashboard/sign-in", quick: true});
    t.after(() => f.component.reset());
    const assertArrows = (signin, register) => {
        assert.equal(f.$("hostReturnQuick").hidden, !signin);
        assert.equal(f.$("hostRegisterReturnQuick").hidden, !register);
    };
    assertArrows(false, false);
    await f.$("hostUseLegacy").click();
    assertArrows(true, false);
    f.set("loginForm", {email: user.email, password: "Password123"});
    await f.$("hostReturnQuick").click();
    assertArrows(false, false);
    assert.equal(f.$("hostQuickAuth").hidden, false);
    assert.equal(f.$("password").value, "");
    await f.$("hostRegisterTab").click();
    await f.$("hostUseLegacy").click();
    assertArrows(false, true);
    await f.$("hostRegisterReturnQuick").click();
    assertArrows(false, false);
    assert.equal(f.win.location.pathname, "/dashboard/register");
    assert.deepEqual(f.state.calls, []);
});

test("established landlord default login opens Customer Request while private destinations remain intact", async t => {
    const f = fixture({initialProfile: {...savedProfile}}); t.after(() => f.component.reset());
    await f.component.authenticated(user);
    assert.equal(f.win.location.pathname, "/dashboard");
    assert.equal(f.state.views.at(-1).view, "requests");
    assert.equal(f.$("dashboard").hidden, true);
    f.component.navigate("properties");
    assert.equal(f.win.location.pathname, "/dashboard/properties");
    assert.equal(f.$("dashboard").hidden, false);
    assert.equal(f.state.views.at(-1).view, "properties");
    f.component.navigate("overview");
    assert.equal(f.win.location.pathname, "/dashboard/summary");
    assert.equal(f.state.views.at(-1).view, "overview");
    assert.equal(f.$("dashboard").hidden, true);
    f.component.navigate("terms");
    assert.equal(f.win.location.pathname, "/dashboard/terms");
    assert.equal(f.state.views.at(-1).view, "terms");
    f.component.reset();
    assert.equal(f.state.views.at(-1).view, "auth");
});

test("direct properties URL retains catalogue after login and new-host profile guard remains", async t => {
    const direct = fixture({pathname: "/dashboard/properties", initialProfile: {...savedProfile}});
    t.after(() => direct.component.reset());
    await direct.component.authenticated(user);
    assert.equal(direct.state.views.at(-1).view, "properties");
    assert.equal(direct.$("dashboard").hidden, false);
    const fresh = fixture(); t.after(() => fresh.component.reset());
    await fresh.component.authenticated(user);
    assert.equal(fresh.state.views.at(-1).view, "profile");
    assert.equal(fresh.win.location.pathname, "/dashboard/profile");
});

test("browser back navigation restores summary and terms without reauthentication", async t => {
    const f = fixture({initialProfile: {...savedProfile}}); t.after(() => f.component.reset());
    await f.component.authenticated(user);
    f.win.location.pathname = "/dashboard/summary";
    f.win.events.get("popstate")();
    assert.equal(f.state.views.at(-1).view, "overview");
    f.win.location.pathname = "/dashboard/terms";
    f.win.events.get("popstate")();
    assert.equal(f.state.views.at(-1).view, "terms");
    assert.equal(f.state.logins.length, 0);
});
