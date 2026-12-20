(function (root, factory) {
    "use strict";
    const api = factory();
    if (typeof module === "object" && module.exports) module.exports = api;
    else root.OnlyRoomsQuickHostAuth = api;
})(typeof globalThis === "object" ? globalThis : this, function () {
    "use strict";
    const PHONE = /^[0-9]{10}$/;
    const OTP = /^[0-9]{6}$/;
    function validPhone(value) { return PHONE.test(String(value || "").trim()); }
    function validOtp(value) { return OTP.test(String(value || "").trim()); }
    function create({window: win, document: doc, api, work, onSession, onLegacy, note}) {
        const $ = id => doc.getElementById(id);
        const root = $("hostQuickAuth");
        if (!root) return null;
        let visible = false, busy = false, epoch = 0, config = null, challenge = null;
        let retryAt = 0, timer = null, googlePromise = null, googleVersion = 0;
        let configPromise = null;
        const googleSlot = $("hostGoogleSlot");
        const googleMount = $("hostGoogleButton");
        let googleState = "loading", preparing = false, activeGoogle = null;
        let renderCleanup = null, resizeTimer = null, expiryTimer = null, resizeObserver = null;
        const now = () => win.performance?.now?.() ?? Date.now();
        const current = version => visible && epoch === version;
        function check(version) {
            if (!current(version)) throw new DOMException("Sign-in view changed", "AbortError");
        }
        function render() {
            win.clearTimeout(timer); timer = null;
            const enabled = config?.enabled === true;
            const remaining = Math.max(0, Math.ceil((retryAt - Date.now()) / 1000));
            $("hostPhoneInput").disabled = busy || !enabled || Boolean(challenge);
            $("hostPhoneSend").disabled = busy || !enabled;
            $("hostPhoneForm").hidden = Boolean(challenge);
            $("hostPhoneCodeForm").hidden = !challenge;
            $("hostPhoneCode").disabled = busy || !challenge;
            $("hostPhoneVerify").disabled = busy || !challenge;
            $("hostPhoneResend").disabled = busy || !challenge || remaining > 0;
            $("hostPhoneResend").textContent = remaining > 0 ? `Resend in ${remaining}s` : "Resend code";
            $("hostPhoneChange").disabled = busy;
            $("hostUseLegacy").disabled = busy;
            $("hostGoogleRetry").disabled = busy || !config?.googleEnabled;
            googleMount.classList.toggle("host-google-busy", busy);
            googleMount.inert = busy || googleState !== "ready";
            googleMount.setAttribute("aria-hidden", String(googleMount.inert));
            if (remaining > 0 && visible && challenge) timer = win.setTimeout(render, 1000);
        }
        function googleSdk() {
            if (win.google?.accounts?.id) return Promise.resolve(win.google.accounts.id);
            if (googlePromise) return googlePromise;
            googlePromise = new Promise((resolve, reject) => {
                const script = doc.createElement("script");
                script.src = "https://accounts.google.com/gsi/client";
                script.async = true;
                let settled = false;
                const timeout = win.setTimeout(() => finish(new Error("Google sign-in timed out.")), 12000);
                function finish(error) {
                    if (settled) return;
                    settled = true; win.clearTimeout(timeout);
                    if (error) { script.remove(); reject(error); }
                    else if (win.google?.accounts?.id) resolve(win.google.accounts.id);
                    else { script.remove(); reject(new Error("Google sign-in is unavailable.")); }
                }
                script.onload = () => finish();
                script.onerror = () => finish(new Error("Google sign-in could not load."));
                doc.head.append(script);
            }).catch(error => { googlePromise = null; throw error; });
            return googlePromise;
        }
        function googleStateTo(state, message = "") {
            googleState = state;
            googleSlot.dataset.state = state;
            googleSlot.setAttribute("aria-busy", String(state === "loading"));
            googleMount.inert = busy || state !== "ready";
            googleMount.setAttribute("aria-hidden", String(googleMount.inert));
            $("hostGoogleStatus").textContent = message;
            $("hostGoogleRetry").hidden = state !== "error";
            $("hostGoogleRetry").disabled = busy || !config?.googleEnabled;
        }
        function stopGoogleRender() {
            renderCleanup?.();
            renderCleanup = null;
            if (resizeTimer !== null) win.clearTimeout(resizeTimer);
            resizeTimer = null;
        }
        function stopGoogleAttempt() {
            stopGoogleRender();
            if (expiryTimer !== null) win.clearTimeout(expiryTimer);
            expiryTimer = null;
            activeGoogle = null;
            preparing = false;
            googleMount.replaceChildren();
        }
        function googleFailed(message = "Google sign-in unavailable. Try again.") {
            ++googleVersion;
            stopGoogleAttempt();
            googleStateTo("error", message);
        }
        function googleWidth() { return Math.floor(Math.min(400, googleSlot.clientWidth)); }
        function mountGoogle(active) {
            if (activeGoogle !== active || !current(active.version) || active.attempt !== googleVersion) return;
            stopGoogleRender();
            // A detached render target isolates late DOM writes from a superseded SDK render.
            const target = doc.createElement("div");
            target.className = "host-google-render-target";
            googleMount.replaceChildren(target);
            googleStateTo("loading", "Loading Google sign-in…");
            active.width = googleWidth();
            const width = active.width;
            if (width < 44) { googleFailed(); return; }
            const options = width >= 200
                ? {type: "standard", theme: "filled_blue", size: "large", text: "continue_with",
                    shape: "rectangular", width, logo_alignment: "left"}
                : {type: "icon", theme: "filled_blue", size: "large", shape: "square"};
            const loaded = new WeakSet();
            let timerId = null, stableFrame = null, stable = 0, stopped = false;
            const deadline = now() + 8000;
            function onLoad(event) {
                const frame = event.target;
                if (frame?.tagName === "IFRAME" && target.contains(frame)) loaded.add(frame);
            }
            function cleanup() {
                stopped = true;
                if (timerId !== null) win.clearTimeout(timerId);
                timerId = null;
                target.removeEventListener("load", onLoad, true);
            }
            renderCleanup = cleanup;
            // Observe before renderButton: an SDK call completing is not a paint/readiness signal.
            target.addEventListener("load", onLoad, true);
            function inspect() {
                timerId = null;
                if (stopped || activeGoogle !== active || !current(active.version) || active.attempt !== googleVersion) return;
                try {
                    const frame = target.querySelector("iframe");
                    let valid = false;
                    if (frame && loaded.has(frame)) {
                        const bounds = frame.getBoundingClientRect();
                        const style = win.getComputedStyle(frame);
                        valid = bounds.width >= 32 && bounds.width <= width + 24 &&
                            bounds.height >= 32 && bounds.height <= 48 &&
                            style.display !== "none" && style.visibility !== "hidden" && Number(style.opacity) >= .99;
                    }
                    if (valid) {
                        stable = stableFrame === frame ? stable + 1 : 1;
                        stableFrame = frame;
                        if (stable >= 2) {
                            cleanup(); renderCleanup = null;
                            googleStateTo("ready");
                            return;
                        }
                    } else { stable = 0; stableFrame = null; }
                    if (now() >= deadline) { googleFailed(); return; }
                    timerId = win.setTimeout(inspect, 50);
                } catch (_) { googleFailed(); }
            }
            try {
                active.sdk.renderButton(target, options);
                inspect();
            } catch (_) { googleFailed(); }
        }
        function resizeGoogle() {
            const active = activeGoogle;
            if (!active || busy || !current(active.version) || active.attempt !== googleVersion ||
                    Math.abs(googleWidth() - active.width) < 4) return;
            if (resizeTimer !== null) win.clearTimeout(resizeTimer);
            resizeTimer = win.setTimeout(() => {
                resizeTimer = null;
                if (activeGoogle === active && current(active.version) && !busy &&
                        Math.abs(googleWidth() - active.width) >= 4) mountGoogle(active);
            }, 150);
        }
        async function prepareGoogle(version) {
            if (!current(version) || !config?.googleEnabled || preparing) return;
            const attempt = ++googleVersion;
            stopGoogleAttempt();
            preparing = true;
            googleStateTo("loading", "Loading Google sign-in…");
            try {
                const sdk = await googleSdk();
                if (!current(version) || attempt !== googleVersion) return;
                const result = await api("/api/auth/host/google/challenge", {method: "POST"});
                if (!current(version) || attempt !== googleVersion) return;
                if (typeof result?.nonce !== "string" || !/^[0-9a-f-]{72}$/.test(result.nonce) ||
                        !Number.isInteger(result.expiresIn) || result.expiresIn <= 0 || result.expiresIn > 600)
                    throw new Error("Invalid Google sign-in challenge.");
                const nonce = result.nonce;
                const active = {sdk, version, attempt, width: 0, expiresAt: now() + result.expiresIn * 1000};
                activeGoogle = active;
                sdk.initialize({client_id: config.googleClientId, nonce, ux_mode: "popup",
                    auto_select: false, callback: response => {
                        if (!current(version) || attempt !== googleVersion || busy || activeGoogle !== active) return;
                        if (typeof response?.credential !== "string" || !response.credential) return;
                        if (now() >= active.expiresAt) { googleFailed("Google sign-in expired. Try again."); return; }
                        ++googleVersion;
                        stopGoogleAttempt();
                        googleStateTo("loading", "Signing in…");
                        return work(async guard => {
                            const login = await api("/api/auth/host/google/verify", {method: "POST", body: {credential: response.credential, nonce}});
                            guard(); check(version); await onSession(login);
                        }, "Signing in…").finally(() => {
                            if (current(version)) googleFailed("Try Google sign-in again.");
                        });
                    }});
                expiryTimer = win.setTimeout(() => {
                    if (activeGoogle === active && current(version)) googleFailed("Google sign-in expired. Try again.");
                }, result.expiresIn * 1000);
                mountGoogle(active);
            } catch (_) {
                if (current(version) && attempt === googleVersion) googleFailed();
            } finally {
                if (current(version) && attempt === googleVersion) preparing = false;
            }
        }
        async function loadConfig(version) {
            try {
                if (!config) {
                    if (!configPromise) configPromise = api("/api/auth/host/capabilities")
                        .finally(() => { configPromise = null; });
                    const result = await configPromise;
                    if (typeof result?.enabled !== "boolean" || typeof result?.googleEnabled !== "boolean") throw new Error("Invalid auth configuration.");
                    config = result;
                }
                if (!current(version)) return;
                $("hostQuickStatus").textContent = config.enabled ? "" : "Mobile sign-in is unavailable.";
                $("hostQuickStatus").classList.toggle("error", !config.enabled);
                render();
                if (config.googleEnabled) void prepareGoogle(version);
                else googleStateTo("unavailable", "Google sign-in is unavailable.");
            } catch (_) {
                if (current(version)) {
                    $("hostQuickStatus").textContent = "Unable to load sign-in options. Reload or use email sign-in.";
                    $("hostQuickStatus").classList.toggle("error", true);
                    googleStateTo("unavailable", "Google sign-in is unavailable.");
                }
            }
        }
        async function send(phone) {
            if (!visible || busy || !config?.enabled) return;
            if (!validPhone(phone)) { note("Enter a 10-digit mobile number.", true); return; }
            const version = epoch;
            return work(async guard => {
                const result = await api("/api/auth/host/phone/request", {method: "POST", body: {phone}});
                guard(); check(version);
                if (typeof result?.challengeId !== "string" || !/^[0-9a-f-]{36}$/.test(result.challengeId) ||
                        !Number.isInteger(result.resendAfter) || result.resendAfter < 0 || result.resendAfter > 600) throw new Error("Invalid verification response.");
                challenge = {phone, id: result.challengeId};
                retryAt = Date.now() + result.resendAfter * 1000;
                $("hostPhoneDestination").textContent = "+91 " + phone;
                $("hostPhoneCode").value = "";
                note("Enter your verification code.");
                render();
            }, "Requesting verification code…");
        }
        $("hostPhoneForm").addEventListener("submit", event => {
            event.preventDefault();
            if (!event.currentTarget.reportValidity()) return;
            return send($("hostPhoneInput").value.trim());
        });
        $("hostPhoneCodeForm").addEventListener("submit", event => {
            event.preventDefault();
            if (!visible || busy || !challenge || !event.currentTarget.reportValidity()) return;
            const code = $("hostPhoneCode").value.trim();
            if (!validOtp(code)) { note("Enter a six-digit code.", true); return; }
            const version = epoch, selected = challenge;
            $("hostPhoneCode").value = "";
            return work(async guard => {
                const login = await api("/api/auth/host/phone/verify", {method: "POST", body: {phone: selected.phone, challengeId: selected.id, otp: code}});
                guard(); check(version); await onSession(login);
            }, "Verifying code…");
        });
        $("hostPhoneChange").addEventListener("click", () => {
            if (busy) return;
            challenge = null; retryAt = 0;
            $("hostPhoneCode").value = "";
            render(); note("");
        });
        $("hostPhoneResend").addEventListener("click", () => {
            if (challenge && Date.now() >= retryAt) return send(challenge.phone);
        });
        $("hostUseLegacy").addEventListener("click", () => { if (!busy) onLegacy(); });
        $("hostGoogleRetry").addEventListener("click", () => { if (!busy) void prepareGoogle(epoch); });
        function setVisible(value) {
            root.hidden = !value;
            if (value === visible) return;
            visible = value; epoch++; googleVersion++;
            challenge = null; retryAt = 0;
            $("hostPhoneInput").value = "";
            $("hostPhoneCode").value = "";
            stopGoogleAttempt();
            resizeObserver?.disconnect(); resizeObserver = null;
            $("hostQuickStatus").textContent = "";
            $("hostQuickStatus").classList.toggle("error", false);
            googleStateTo("loading", "Loading Google sign-in…");
            win.clearTimeout(timer); timer = null;
            render();
            if (visible) {
                if (typeof win.ResizeObserver === "function") {
                    resizeObserver = new win.ResizeObserver(resizeGoogle);
                    resizeObserver.observe(googleSlot);
                }
                void loadConfig(epoch);
            }
        }
        function setBusy(value) { busy = Boolean(value); render(); if (!busy) resizeGoogle(); }
        return Object.freeze({setVisible, setBusy});
    }
    return Object.freeze({create, validPhone, validOtp});
});
