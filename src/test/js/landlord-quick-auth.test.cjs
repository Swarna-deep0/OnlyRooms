"use strict";
const {test} = require("node:test");
const assert = require("node:assert/strict");
const Quick = require("../../main/resources/static/js/landlord-quick-auth.js");
const Core = require("../../main/resources/static/js/landlord-onboarding-core.js");
const tick = () => new Promise(setImmediate);
const challenge = "12345678-1234-1234-1234-123456789abc";
const nonce = challenge + challenge;
function fixture({enabled = true, googleEnabled = false, override, delayedFrame = false, failRender = false} = {}) {
    const elements = new Map(), calls = [], sessions = [], notes = [];
    const makeElement = id => ({id, hidden: false, disabled: false, value: "", textContent: "", clientWidth: 270,
            events: new Map(), dataset: {}, attributes: {}, frame: null, children: [],
            classList: {toggle() {}}, replaceChildren(...children) {this.frame = null; this.children=children;}, reportValidity() {return true;},
            setAttribute(name, value) {this.attributes[name] = value;},
            addEventListener(name, callback) {this.events.set(name, callback);},
            removeEventListener(name) {this.events.delete(name);},
            contains(target) {return this.frame === target;},
            querySelector(selector) {return selector === "iframe" ? this.frame : null;},
            fire(name, extra={}) {return this.events.get(name)?.({preventDefault() {}, currentTarget: this, ...extra});}});
    const element = id => {if (!elements.has(id)) elements.set(id, makeElement(id));return elements.get(id);};
    const sdk = {config: null, button: null, initializeCount: 0, renderCount: 0,
        initialize(config) {this.config = config; this.initializeCount++;},
        renderButton(el, opts) {
            this.button = opts; this.renderCount++;
            if (failRender) throw new Error("SDK render failed");
            el.frame = {tagName:"IFRAME", rect:{width: opts.width || 40, height:40},
                style:{display:"block", visibility:"visible", opacity:"1"},
                getBoundingClientRect() {return this.rect;}};
            if (!delayedFrame) el.fire("load", {target:el.frame});
        }};
    let timerId=0, busy=false, legacy=0, time=0, observer=null;
    const timers = new Map();
    const win = {setTimeout(fn, delay) {const id=++timerId; timers.set(id,{fn, at:time+delay});return id;},
        clearTimeout(id) {timers.delete(id);}, performance:{now:()=>time},
        getComputedStyle: el=>el.style,
        ResizeObserver: class {constructor(fn){this.fn=fn; observer=this;} observe(){} disconnect(){observer=null;}},
        google: {accounts: {id: sdk}}};
    async function advance(ms) {
        const until=time+ms;
        let guard=0;
        while (true) {
            const next=[...timers].filter(([,entry])=>entry.at<=until).sort((a,b)=>a[1].at-b[1].at)[0];
            if (!next) break;
            if (++guard>1000) throw new Error("Timer loop");
            const [id,entry]=next; timers.delete(id); time=entry.at; entry.fn(); await tick();
        }
        time=until; await tick();
    }
    const api = async (url, options={}) => {
        calls.push({url, ...options});
        const result = override?.(url, options);
        if (result !== undefined) return result;
        if (url.endsWith("capabilities")) return {enabled, googleEnabled, googleClientId: "test.apps.googleusercontent.com"};
        if (url.endsWith("phone/request")) return {challengeId: challenge, expiresIn:300, resendAfter:60};
        if (url.endsWith("google/challenge")) return {nonce, expiresIn:600};
        if (url.endsWith("verify")) return {role: "LANDLORD", accessToken: "fake-token"};
        throw new Error("Unexpected endpoint " + url);
    };
    let component;
    component = Quick.create({window:win, document:{getElementById:element,createElement:()=>makeElement("render-target")}, api,
        work:async fn => {if (busy) return; busy=true;component.setBusy(true);try {await fn(()=>{});} catch(err) {notes.push(err.message);} finally {busy=false;component.setBusy(false);}},
        onSession:async login=>sessions.push(login), onLegacy:()=>legacy++, note:(message)=>notes.push(message)});
    component.setVisible(true);
    return {component, element, calls, sessions, notes, sdk, legacy:()=>legacy, advance, timers,
        resize(width){element("hostGoogleSlot").clientWidth=width;observer?.fn();}};
}

test("mobile numbers and OTP codes are constrained to the existing India demo format", () => {
    assert.equal(Quick.validPhone("9876543210"), true);
    for (const bad of ["1234", "98765432100", "+919876543210", "abcdef1234"]) assert.equal(Quick.validPhone(bad), false);
    assert.equal(Quick.validOtp("000001"), true); assert.equal(Quick.validOtp("12345"), false);
});
test("phone registration requires one number then one code and passes only the issued session to the existing owner", async () => {
    const f=fixture(); await tick();
    f.element("hostPhoneInput").value="9876543210";
    await f.element("hostPhoneForm").fire("submit");
    assert.deepEqual(f.calls[1].body,{phone:"9876543210"});
    assert.equal(f.element("hostPhoneForm").hidden,true);
    assert.equal(f.element("hostPhoneResend").disabled,true);
    f.element("hostPhoneCode").value="001234";
    await f.element("hostPhoneCodeForm").fire("submit");
    assert.deepEqual(f.calls[2].body,{phone:"9876543210",challengeId:challenge,otp:"001234"});
    assert.equal(f.sessions.length,1); assert.equal(f.element("hostPhoneCode").value,"");
});
test("a disabled demo does not send a challenge, and legacy email is still available", async () => {
    const f=fixture({enabled:false}); await tick();
    f.element("hostPhoneInput").value="9876543210";
    await f.element("hostPhoneForm").fire("submit");
    assert.equal(f.calls.length,1); assert.equal(f.element("hostPhoneSend").disabled,true);
    f.element("hostUseLegacy").fire("click"); assert.equal(f.legacy(),1);
});
test("switching away while verification is pending cannot apply the stale session", async () => {
    let finish;
    const f=fixture({override:url=>url.endsWith("phone/verify")?new Promise(resolve=>{finish=resolve;}):undefined});
    await tick(); f.element("hostPhoneInput").value="9876543210"; await f.element("hostPhoneForm").fire("submit");
    f.element("hostPhoneCode").value="123456"; const active=f.element("hostPhoneCodeForm").fire("submit");
    f.component.setVisible(false); finish({role:"LANDLORD",accessToken:"obsolete"}); await active;
    assert.equal(f.sessions.length,0);
});
test("Google SDK renders its official blue button and exchanges the credential and matching nonce", async () => {
    const f=fixture({googleEnabled:true}); await tick();
    assert.equal(f.sdk.button.theme,"filled_blue"); assert.equal(f.sdk.config.nonce,nonce);
    await f.sdk.config.callback({credential:"signed-google-id-token"});
    assert.deepEqual(f.calls.at(-1).body,{credential:"signed-google-id-token",nonce}); assert.equal(f.sessions.length,1);
});
test("Google callback from a hidden auth view is ignored", async () => {
    const f=fixture({googleEnabled:true}); await tick(); const callback=f.sdk.config.callback;
    f.component.setVisible(false); callback({credential:"obsolete"}); await tick();
    assert.equal(f.calls.filter(x=>x.url.endsWith("verify")).length,0); assert.equal(f.sessions.length,0);
});
test("only server-confirmed host methods restore a landlord session", () => {
    const base={id:"user-1",role:"LANDLORD",emailVerified:false,phoneVerified:false};
    assert.equal(Core.verifiedLandlord(base),false);
    assert.equal(Core.verifiedLandlord({...base,hostAuthMode:"DEMO_PHONE",hostIdentityReady:true}),true);
    assert.equal(Core.verifiedLandlord({...base,hostAuthMode:"GOOGLE",hostIdentityReady:true}),true);
    assert.equal(Core.verifiedLandlord({...base,hostAuthMode:"GOOGLE",hostIdentityReady:false}),false);
    assert.equal(Core.verifiedLandlord({...base,role:"TENANT",hostAuthMode:"GOOGLE",hostIdentityReady:true}),false);
    assert.equal(Core.verifiedLandlord({...base,hostAuthMode:"UNKNOWN",hostIdentityReady:true}),false);
});


test("demo console instructions are not exposed in the host login view", async () => {
    const f = fixture(); await tick();
    assert.equal(f.element("hostQuickStatus").textContent, "");
    f.element("hostPhoneInput").value = "9876543210";
    await f.element("hostPhoneForm").fire("submit");
    assert.equal(f.notes.at(-1), "Enter your verification code.");
});

const state = f => f.element("hostGoogleSlot").dataset.state;
const mount = f => f.element("hostGoogleButton");
const target = f => mount(f).children[0];
const challengeCalls = f => f.calls.filter(x=>x.url.endsWith("google/challenge")).length;
test("the Google slot is inert until a loaded and correctly sized frame is stable", async () => {
    const f=fixture({googleEnabled:true,delayedFrame:true}); await tick();
    assert.equal(state(f),"loading"); assert.equal(mount(f).inert,true);
    const frame=target(f).frame;
    frame.rect.height=150; target(f).fire("load",{target:frame});
    await f.advance(150); assert.equal(state(f),"loading");
    frame.rect.height=44; frame.rect.width=290; frame.style.opacity="0";
    await f.advance(100); assert.equal(state(f),"loading");
    frame.style.opacity="1"; await f.advance(100);
    assert.equal(state(f),"ready"); assert.equal(mount(f).inert,false);
    assert.equal(f.element("hostGoogleSlot").attributes["aria-busy"],"false");
    assert.equal(challengeCalls(f),1);
});
test("a stalled widget becomes a retry state without repeated backend requests", async () => {
    const f=fixture({googleEnabled:true,delayedFrame:true}); await tick();
    await f.advance(8050);
    assert.equal(state(f),"error"); assert.equal(f.element("hostGoogleRetry").hidden,false);
    assert.equal(mount(f).inert,true); assert.equal(mount(f).children.length,0);
    assert.equal(f.element("hostPhoneSend").disabled,false);
    assert.equal(challengeCalls(f),1); assert.equal(f.timers.size,0);
    f.element("hostGoogleRetry").fire("click"); f.element("hostGoogleRetry").fire("click");
    await tick(); assert.equal(challengeCalls(f),2);
});
test("a viewport resize rerenders the widget using the existing challenge", async () => {
    const f=fixture({googleEnabled:true}); await tick(); await f.advance(100);
    assert.equal(state(f),"ready");
    f.resize(240); f.resize(225); f.resize(210);
    await f.advance(300);
    assert.equal(state(f),"ready"); assert.equal(f.sdk.button.width,210);
    assert.equal(f.sdk.initializeCount,1); assert.equal(f.sdk.renderCount,2); assert.equal(challengeCalls(f),1);
    f.resize(180); await f.advance(300);
    assert.equal(f.sdk.button.type,"icon"); assert.equal(state(f),"ready"); assert.equal(challengeCalls(f),1);
});
test("a hidden view cancels widget checks and ignores a detached iframe", async () => {
    const f=fixture({googleEnabled:true,delayedFrame:true}); await tick();
    const oldTarget=target(f), frame=oldTarget.frame;
    const stale=f.sdk.config.callback;
    f.component.setVisible(false);
    oldTarget.fire("load",{target:frame}); await f.advance(9000);
    await stale({credential:"obsolete"});
    assert.equal(f.timers.size,0); assert.equal(f.sessions.length,0);
    assert.equal(f.calls.filter(x=>x.url.endsWith("google/verify")).length,0);
});
test("a rendering exception leaves phone and legacy sign-in operational", async () => {
    const f=fixture({googleEnabled:true,failRender:true}); await tick();
    assert.equal(state(f),"error"); assert.equal(challengeCalls(f),1);
    assert.equal(f.element("hostPhoneSend").disabled,false);
    f.element("hostUseLegacy").fire("click"); assert.equal(f.legacy(),1);
});
test("an expired challenge requires explicit retry instead of background renewal", async () => {
    const f=fixture({googleEnabled:true,override:url=>url.endsWith("google/challenge")?{nonce,expiresIn:1}:undefined});
    await tick(); await f.advance(100);
    assert.equal(state(f),"ready"); const stale=f.sdk.config.callback;
    await f.advance(1000); assert.equal(state(f),"error"); assert.equal(challengeCalls(f),1);
    await stale({credential:"expired"}); assert.equal(f.calls.filter(x=>x.url.endsWith("google/verify")).length,0);
});
test("failed capability reads settle both loading states without exposing exceptions", async () => {
    const f=fixture({override:url=>url.endsWith("capabilities")?Promise.reject(new Error("internal stack detail")):undefined}); await tick();
    assert.equal(state(f),"unavailable"); assert.equal(f.element("hostGoogleRetry").hidden,true);
    assert.doesNotMatch(f.element("hostQuickStatus").textContent,/internal|stack/);
    assert.equal(challengeCalls(f),0); f.element("hostUseLegacy").fire("click"); assert.equal(f.legacy(),1);
});

test("a late SDK render into the detached target cannot replace the resized widget", async () => {
    const f=fixture({googleEnabled:true,delayedFrame:true}); await tick();
    const oldTarget=target(f), oldFrame=oldTarget.frame;
    f.resize(220); await f.advance(150);
    const nextTarget=target(f);
    assert.notEqual(oldTarget,nextTarget);
    oldTarget.fire("load",{target:oldFrame}); await f.advance(100);
    assert.equal(state(f),"loading");
    nextTarget.fire("load",{target:nextTarget.frame}); await f.advance(100);
    assert.equal(state(f),"ready"); assert.equal(challengeCalls(f),1);
});
