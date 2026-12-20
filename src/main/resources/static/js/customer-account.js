(function (root) {
    "use strict";
    const Core = root.OnlyRoomsCustomerCore;
    if (!Core || !root.document) return;
    const doc = root.document;
    const API = "/api/tenant/customer";
    let account = null;
    let dialog, title, body, notice;
    let epoch = 0;
    let controller = null;
    let opener = null;
    let intent = null;
    let selectedProperty = null;
    let previewProperty = null;
    let phoneDraft = "";
    const bookingKeys = Core.createIdempotencyKeyStore();
    const supportKeys = Core.createIdempotencyKeyStore();
    let bookingDraft = null;
    let supportDraft = null;
    let fieldSequence = 0;
    let lastCustomerId = null;
    let disposeHistory = null;

    const client = Core.createClient({
        onUnauthorized() {
            account = null;
            updateAccountLabel();
            if (dialog?.open) {
                open("signin");
                feedback("Please sign in again to continue.", true);
            }
        }
    });

    function element(tag, text, className) {
        const node = doc.createElement(tag);
        if (text !== undefined) node.textContent = String(text);
        if (className) node.className = className;
        return node;
    }

    function button(text, action, secondary = false) {
        const node = element("button", text, secondary ? "or-button or-secondary" : "or-button");
        node.type = "button";
        node.addEventListener("click", action);
        return node;
    }

    function feedback(text, error = false) {
        if (!notice) return;
        notice.textContent = text || "";
        notice.classList.toggle("or-error", error);
        notice.hidden = !text;
    }

    function updateAccountLabel() {
        const entry = doc.getElementById("accountBtn");
        if (!entry) return;
        entry.textContent = "Account";
        entry.setAttribute("aria-label", account ? "Account for " + account.fullName : "Account and sign in");
        entry.setAttribute("aria-haspopup", "dialog");
    }

    function mount() {
        if (dialog) return;
        dialog = element("dialog", undefined, "or-account-dialog");
        dialog.id = "onlyroomsCustomerDialog";
        dialog.setAttribute("aria-labelledby", "onlyroomsCustomerTitle");
        const heading = element("header", undefined, "or-dialog-heading");
        title = element("h2", "Account");
        title.id = "onlyroomsCustomerTitle";
        const close = button("×", () => dialog.close(), true);
        close.classList.add("or-dialog-close");
        close.setAttribute("aria-label", "Close account panel");
        heading.append(title, close);
        body = element("div", undefined, "or-dialog-body");
        notice = element("p", "", "or-notice");
        notice.setAttribute("role", "status");
        notice.setAttribute("aria-live", "polite");
        notice.hidden = true;
        dialog.append(heading, notice, body);
        dialog.addEventListener("close", () => {
            stopHistory();
            epoch += 1;
            controller?.abort();
            controller = null;
            intent = null;
            phoneDraft = "";
            if (opener?.isConnected) opener.focus();
        });
        dialog.addEventListener("click", event => {
            if (event.target !== dialog) return;
            const bounds = dialog.getBoundingClientRect();
            if (event.clientX < bounds.left || event.clientX > bounds.right ||
                event.clientY < bounds.top || event.clientY > bounds.bottom) dialog.close();
        });
        doc.body.append(dialog);
    }

    function page(heading) {
        mount();
        stopHistory();
        epoch += 1;
        controller?.abort();
        controller = new AbortController();
        title.textContent = heading;
        body.replaceChildren();
        feedback("");
        if (!dialog.open) {
            opener = doc.activeElement;
            dialog.showModal();
        }
        const version = epoch;
        return {signal: controller.signal, current: () => epoch === version && dialog.open};
    }

    function stopHistory() {
        const dispose = disposeHistory;
        disposeHistory = null;
        if (dispose) dispose();
    }

    function focusFirst() {
        body.querySelector("input:not([readonly]),select,textarea,button")?.focus();
    }

    function field(form, name, label, options = {}) {
        const wrapper = element("label", undefined, "or-field");
        wrapper.append(element("span", label));
        const input = element(options.textarea ? "textarea" : "input");
        input.name = name;
        input.id = "or-field-" + name + "-" + (++fieldSequence);
        if (!options.textarea) input.type = options.type || "text";
        for (const key of ["required", "minLength", "maxLength", "min", "max", "step", "autocomplete", "inputMode", "pattern", "readOnly"]) {
            if (options[key] !== undefined) input[key] = options[key];
        }
        input.value = options.value ?? "";
        wrapper.append(input);
        form.append(wrapper);
        return input;
    }

    function read(form, name) {
        return form.elements.namedItem(name)?.value || "";
    }

    function formFor(context, label, action) {
        const form = element("form", undefined, "or-form");
        let submitting = false;
        form.addEventListener("submit", async event => {
            event.preventDefault();
            if (submitting || !context.current() || !form.reportValidity()) return;
            submitting = true;
            feedback("");
            const controls = Array.from(form.elements);
            const previous = controls.map(control => control.disabled);
            controls.forEach(control => { control.disabled = true; });
            form.setAttribute("aria-busy", "true");
            try {
                await action(form, context);
            } catch (error) {
                if (context.current() && error.name !== "AbortError") feedback(error.message || "Please try again.", true);
            } finally {
                submitting = false;
                if (form.isConnected) {
                    controls.forEach((control, index) => { control.disabled = previous[index]; });
                    form.removeAttribute("aria-busy");
                }
            }
        });
        const submit = element("button", label, "or-button");
        submit.type = "submit";
        return {form, submit, finish() { form.append(submit); body.append(form); focusFirst(); }};
    }

    function navigation(items) {
        const row = element("nav", undefined, "or-form-links");
        for (const [label, view] of items) row.append(button(label, () => open(view), true));
        body.append(row);
    }

    function clearDrafts() {
        bookingDraft = null;
        supportDraft = null;
        bookingKeys.clear();
        supportKeys.clear();
    }

    async function loadAccount(context) {
        const profile = await client.request(API + "/account", {signal: context?.signal});
        if (!profile || profile.role !== "TENANT" || !profile.id || typeof profile.fullName !== "string") {
            throw new Error("Unable to verify this customer account.");
        }
        if (!context || context.current()) {
            if (lastCustomerId && lastCustomerId !== profile.id) clearDrafts();
            lastCustomerId = profile.id;
            account = profile;
            updateAccountLabel();
        }
        return profile;
    }

    function menu(verifiedProfile = null) {
        intent = null;
        if (!client.getSession()) { signIn(); return; }
        const context = page("Your account");
        const greeting = element("p", verifiedProfile ? (verifiedProfile.fullName || "Your account") : "Loading your account…", "or-intro");
        body.append(greeting);
        const list = element("div", undefined, "or-account-options");
        for (const [label, view] of [["My profile", "profile"], ["Booking history", "bookings"], ["Customer service", "help"]]) {
            list.append(button(label, () => open(view), true));
        }
        body.append(list);
        const signout = button("Sign out", async () => {
            if (signout.disabled) return;
            signout.disabled = true;
            const signingOut = client.getSession()?.accessToken;
            let failed = false;
            try { await client.request(API + "/logout", {method: "POST", signal: context.signal}); }
            catch (error) { if (error.status !== 401) failed = true; }
            finally {
                // A superseded operation must never clear a newly signed-in session.
                if (client.getSession()?.accessToken === signingOut) {
                    client.clearSession(); account = null; intent = null; clearDrafts();
                    lastCustomerId = null; phoneDraft = ""; updateAccountLabel();
                    if (context.current()) {
                        signIn();
                        if (failed) feedback("Signed out on this browser. Server sign-out could not be confirmed.", true);
                    }
                }
            }
        }, true);
        body.append(signout);
        if (!verifiedProfile) void loadAccount(context).then(profile => {
            if (context.current()) greeting.textContent = profile.fullName || "Your account";
        }).catch(error => {
            if (context.current() && error.name !== "AbortError") feedback(error.message, true);
        });
        focusFirst();
    }

    function signIn() {
        const context = page("Login/Signup");
        const view = formFor(context, "Continue", async form => {
            const phone = read(form, "phone");
            if (!/^[6-9][0-9]{9}$/.test(phone)) throw new Error("Enter a valid 10-digit mobile number.");
            const challenge = await client.request("/api/auth/customer/phone/request", {
                method: "POST", auth: false, signal: context.signal, body: {phone}
            });
            if (!context.current()) return;
            validateChallenge(challenge);
            phoneDraft = phone;
            verifyPhone(phone, challenge, false);
        });
        const label = element("label", undefined, "or-phone-field");
        label.append(element("span", "Enter your Mobile Number", "or-phone-label"));
        const row = element("div", undefined, "or-phone-row");
        const flag = element("span", "🇮🇳", "or-phone-flag"); flag.setAttribute("aria-hidden", "true");
        row.append(flag, element("span", "+91", "or-phone-prefix"));
        const input = element("input"); input.name = "phone"; input.type = "tel";
        input.autocomplete = "tel-national"; input.inputMode = "numeric"; input.maxLength = 10;
        input.required = true; input.pattern = "[6-9][0-9]{9}"; input.value = phoneDraft;
        input.setAttribute("aria-label", "Enter your Mobile Number, India +91");
        row.append(input); label.append(row); view.form.append(label);
        function validity() {
            input.value = input.value.replace(/[^0-9]/g, "").slice(0, 10);
            phoneDraft = input.value;
            view.submit.disabled = !/^[6-9][0-9]{9}$/.test(input.value);
        }
        input.addEventListener("input", validity);
        validity(); view.finish();
        body.append(element("p", "Demo sign-in: the verification code is available in the application console.", "or-muted"));
        const terms = element("details", undefined, "or-demo-terms");
        terms.append(element("summary", "By continuing, you accept the demo terms and privacy notice."),
            element("p", "OnlyRooms uses your number to create or access your demo account. Do not enter real personal data. Booking requests are not confirmed reservations. No payment or real SMS/WhatsApp delivery is provided."));
        body.append(terms);
    }

    function validateChallenge(challenge) {
        if (!challenge || !/^[0-9a-f-]{36}$/.test(challenge.challengeId || "") || challenge.delivery !== "CONSOLE" ||
                !Number.isFinite(challenge.expiresIn) || challenge.expiresIn <= 0 || challenge.expiresIn > 300 ||
                !Number.isFinite(challenge.resendAfter) || challenge.resendAfter < 1 || challenge.resendAfter > 300)
            throw new Error("Unable to start verification. Please try again.");
    }

    function verifyPhone(phone, initialChallenge, initialPreference) {
        const context = page("Verify OTP");
        let challenge = initialChallenge;
        let deadline = Date.now() + challenge.expiresIn * 1000;
        let resendAt = Date.now() + challenge.resendAfter * 1000;
        let busy = false;
        const subtitle = element("div", undefined, "or-otp-subtitle");
        const text = element("span", "Enter 4 digit OTP for +91-" + phone);
        const edit = button("✎", () => { if (!busy) signIn(); }, true);
        edit.setAttribute("aria-label", "Change mobile number"); subtitle.append(text, edit); body.append(subtitle);
        body.append(element("p", "Demo code in the application console. No message has been sent.", "or-muted"));
        const view = formFor(context, "Verify", async () => {
            if (busy || Date.now() >= deadline) throw new Error("Code expired. Request a new code.");
            busy = true; edit.disabled = true; resend.disabled = true;
            try {
                const otp = boxes.map(input => input.value).join("");
                if (!/^[0-9]{4}$/.test(otp)) throw new Error("Enter all four digits.");
                const login = await client.request("/api/auth/customer/phone/verify", {method: "POST", auth: false,
                    signal: context.signal, body: {phone, challengeId: challenge.challengeId, otp, whatsappOptIn: preference.checked}});
                if (!context.current()) return;
                if (!login || login.role !== "TENANT") throw new Error("Unable to sign in.");
                if (lastCustomerId !== login.userId) clearDrafts();
                client.setSession(login);
                let verifiedProfile;
                try { verifiedProfile = await loadAccount(context); }
                catch (error) { if (context.current()) { client.clearSession(); account = null; } throw error; }
                if (!context.current()) return;
                phoneDraft = "";
                if (intent) void booking(intent.propertyId); else menu(verifiedProfile);
            } finally { busy = false; if (context.current()) { edit.disabled = false; tick(); } }
        });
        const code = element("div", undefined, "or-otp-boxes");
        const boxes = Array.from({length: 4}, (_, i) => {
            const input = element("input"); input.type = "text"; input.inputMode = "numeric";
            input.autocomplete = i === 0 ? "one-time-code" : "off";
            input.maxLength = 1; input.required = true; input.pattern = "[0-9]";
            input.setAttribute("aria-label", "OTP digit " + (i + 1)); code.append(input); return input;
        });
        function fill(value, i) {
            const digits = String(value).replace(/[^0-9]/g, "").slice(0, 4);
            const start = digits.length === 4 ? 0 : i;
            for (let j = 0; j < digits.length && start + j < 4; j++) boxes[start+j].value = digits[j];
            boxes[Math.min(3, start + digits.length)].focus(); tick();
        }
        boxes.forEach((input, i) => {
            input.addEventListener("input", () => {
                const value = input.value;
                input.value = "";
                if (value) fill(value, i); else tick();
            });
            input.addEventListener("paste", event => {
                event.preventDefault(); fill(event.clipboardData?.getData("text") || "", i);
            });
            input.addEventListener("keydown", event => {
                if (event.key === "Backspace" && !input.value && i > 0) { event.preventDefault(); boxes[i-1].value = ""; boxes[i-1].focus(); tick(); }
                if (event.key === "ArrowLeft" && i > 0) boxes[i-1].focus();
                if (event.key === "ArrowRight" && i < 3) boxes[i+1].focus();
            });
        });
        view.form.append(code);
        const opt = element("label", undefined, "or-otp-optin");
        const preference = element("input"); preference.type = "checkbox"; preference.checked = initialPreference;
        opt.append(preference, element("span", "I would like important booking updates via WhatsApp when available."));
        view.form.append(opt);
        const timerText = element("p", "", "or-muted"); view.form.append(timerText);
        view.finish();
        const resendRow = element("div", undefined, "or-resend-row");
        resendRow.append(element("p", "Didn't get the OTP? Resend via:", "or-muted"));
        for (const channel of ["WhatsApp", "SMS"]) {
            const unavailable = button(channel + " (unavailable)", () => {}, true); unavailable.disabled = true; resendRow.append(unavailable);
        }
        const resend = button("Resend demo code", async () => {
            if (busy || Date.now() < resendAt) return;
            busy = true; edit.disabled = true; tick(); feedback("");
            try {
                const next = await client.request("/api/auth/customer/phone/request", {method: "POST", auth: false, signal: context.signal, body: {phone}});
                if (!context.current()) return;
                validateChallenge(next); challenge = next;
                deadline = Date.now() + next.expiresIn * 1000; resendAt = Date.now() + next.resendAfter * 1000;
                boxes.forEach(input => { input.value = ""; }); boxes[0].focus(); feedback("A new demo code is available in the console.");
            } catch (error) { if (context.current() && error.name !== "AbortError") feedback(error.message, true); }
            finally { busy = false; if (context.current()) { edit.disabled = false; tick(); } }
        }, true);
        resendRow.append(resend); body.append(resendRow, element("p", "Please don't share your OTP with anyone.", "or-muted"));
        function tick() {
            if (!context.current()) return;
            const remaining = Math.max(0, Math.ceil((deadline - Date.now()) / 1000));
            const wait = Math.max(0, Math.ceil((resendAt - Date.now()) / 1000));
            timerText.textContent = remaining ? "Code expires in " + remaining + "s" : "Code expired. Request a new code.";
            view.submit.disabled = busy || !remaining || boxes.some(input => !/^[0-9]$/.test(input.value));
            resend.disabled = busy || wait > 0;
            resend.textContent = wait ? "Resend demo code (" + wait + "s)" : "Resend demo code";
        }
        const interval = root.setInterval(tick, 1000);
        disposeHistory = () => root.clearInterval(interval);
        tick(); boxes[0].focus();
    }

    async function profileView() {
        if (!client.getSession()) { signIn(); return; }
        const context = page("My profile");
        body.append(element("p", "Loading your profile…", "or-muted"));
        try {
            const profile = await client.request(API + "/profile", {signal: context.signal});
            if (!context.current()) return;
            body.replaceChildren();
            const view = formFor(context, "Save profile", async form => {
                const saved = await client.request(API + "/profile", {method: "PATCH", signal: context.signal,
                    body: {fullName: read(form, "fullName").trim(), contactEmail: read(form, "contactEmail").trim(), whatsappOptIn: opt.checked}});
                if (!context.current()) return;
                if (account) account.fullName = saved.fullName; updateAccountLabel(); feedback("Profile saved.");
            });
            field(view.form, "fullName", "Full name", {required: true, minLength: 2, maxLength: 100, autocomplete: "name", value: profile.fullName});
            field(view.form, "phone", "Mobile number", {type: "tel", readOnly: true, value: "+91 " + profile.phone});
            field(view.form, "contactEmail", "Contact email (optional)", {type: "email", autocomplete: "email", maxLength: 254, value: profile.contactEmail});
            const label = element("label", undefined, "or-otp-optin");
            const opt = element("input"); opt.type = "checkbox"; opt.checked = profile.whatsappOptIn === true;
            label.append(opt, element("span", "Important booking updates via WhatsApp when available"));
            view.form.append(label, element("p", "Contact email is not a verified sign-in or recovery address.", "or-muted"));
            view.finish(); navigation([["Back to account", "menu"]]);
        } catch (error) { if (context.current() && error.name !== "AbortError") { feedback(error.message, true); navigation([["Back to account", "menu"]]); } }
    }

    function localInputDate(date) {
        const local = new Date(date.getTime() - date.getTimezoneOffset() * 60000);
        return local.toISOString().slice(0, 16);
    }

    async function booking(propertyId) {
        if (typeof propertyId !== "string" || !propertyId) return;
        intent = {propertyId};
        if (!client.getSession()) { signIn(); return; }
        const context = page("Request booking");
        body.append(element("p", "Checking availability…", "or-intro"));
        try {
            const property = await client.request("/api/properties/public/" + encodeURIComponent(propertyId), {auth: false, signal: context.signal});
            if (!context.current()) return;
            if (!property || property.id !== propertyId) throw new Error("This property is unavailable.");
            const types = [];
            if (property.dailyStayAvailable === true) types.push(["DAILY", "Daily stay"]);
            if (property.hourlyStayAvailable === true) types.push(["HOURLY", "Hourly stay"]);
            if (!types.length) throw new Error("Booking requests are not available for this property.");
            body.replaceChildren();
            body.append(element("h3", property.propertyName));
            body.append(element("p", [property.address, property.city].filter(Boolean).join(", "), "or-muted"));
            const draft = bookingDraft?.propertyId === propertyId ? bookingDraft : {};
            const view = formFor(context, "Submit booking request", async form => {
                const raw = {
                    propertyId, stayType: read(form, "stayType"), startsAt: read(form, "startsAt"), endsAt: read(form, "endsAt"),
                    guests: Number(read(form, "guests")), note: read(form, "note").trim()
                };
                bookingDraft = raw;
                const normalized = {
                    ...raw, startsAt: new Date(raw.startsAt).toISOString(), endsAt: new Date(raw.endsAt).toISOString()
                };
                const payload = Core.bookingPayload({...normalized, requestId: bookingKeys.keyFor(normalized)}, Date.now());
                const saved = await client.request(API + "/booking-requests", {method: "POST", body: payload, signal: context.signal});
                if (!context.current()) return;
                if (!saved?.id || saved.propertyId !== propertyId) throw new Error("The booking request could not be confirmed. Retry to check its status.");
                bookingKeys.clear();
                bookingDraft = null;
                intent = null;
                publishPrivateChange();
                void history("bookings", 0, "Booking request submitted. No payment has been taken.");
            });
            const label = element("label", undefined, "or-field");
            label.append(element("span", "Stay type"));
            const select = element("select"); select.name = "stayType";
            for (const [value, text] of types) {
                const option = element("option", text); option.value = value; select.append(option);
            }
            if (types.some(([value]) => value === draft.stayType)) select.value = draft.stayType;
            label.append(select); view.form.append(label);
            const price = element("p", "", "or-muted");
            const updatePrice = () => {
                const amount = Number(property.nightlyPrice);
                price.textContent = select.value === "DAILY" && Number.isFinite(amount) && amount > 0
                    ? new Intl.NumberFormat("en-IN", {style: "currency", currency: "INR", maximumFractionDigits: 2}).format(amount) + " per night · final quote from host"
                    : "Price to be confirmed by the host";
            };
            select.addEventListener("change", updatePrice); updatePrice(); view.form.append(price);
            const start = new Date(Date.now() + 3600000);
            const end = new Date(start.getTime() + (select.value === "HOURLY" ? 3600000 : 86400000));
            field(view.form, "startsAt", "Check-in (your local time)", {type: "datetime-local", required: true, value: draft.startsAt || localInputDate(start)});
            field(view.form, "endsAt", "Check-out (your local time)", {type: "datetime-local", required: true, value: draft.endsAt || localInputDate(end)});
            field(view.form, "guests", "Guests", {type: "number", required: true, min: 1, max: 20, step: 1, value: draft.guests || 1});
            field(view.form, "note", "Message to host (optional)", {textarea: true, maxLength: 1000, value: draft.note || ""});
            const rememberDraft = () => {
                bookingDraft = {
                    propertyId, stayType: read(view.form, "stayType"), startsAt: read(view.form, "startsAt"),
                    endsAt: read(view.form, "endsAt"), guests: read(view.form, "guests"), note: read(view.form, "note")
                };
            };
            view.form.addEventListener("input", rememberDraft);
            view.form.addEventListener("change", rememberDraft);
            view.form.append(element("p", "This is a request, subject to host confirmation.", "or-muted"));
            view.finish();
            navigation([["Back to account", "menu"]]);
        } catch (error) {
            if (context.current() && error.name !== "AbortError") {
                body.replaceChildren(element("p", "This property is not currently available for a booking request.", "or-intro"));
                feedback(error.message, true);
                navigation([["Back to account", "menu"]]);
            }
        }
    }

    function formatDate(value) {
        const date = new Date(value);
        return Number.isFinite(date.getTime()) ? date.toLocaleString() : "";
    }

    async function history(kind, pageNumber = 0, success = "") {
        if (!client.getSession()) { signIn(); return; }
        const isBooking = kind === "bookings";
        const context = page(isBooking ? "Booking history" : "Support requests");
        const path = isBooking ? "/booking-requests" : "/support-requests";
        let stopped = false;
        let reading = false;
        let dirty = false;
        let mutating = false;
        let pendingCancel = null;
        let scheduled = null;
        let lastSignature = null;
        let readFailed = false;
        let channel = null;
        let rowCache = new Map();
        const list = element("div", undefined, "or-history-list");
        list.append(element("p", "Loading…", "or-intro"));
        const refresh = button("Refresh", () => requestRefresh(true), true);
        refresh.setAttribute("aria-label", isBooking ? "Refresh booking history" : "Refresh support requests");
        const pager = element("nav", undefined, "or-form-links");
        const previous = button("Previous", () => { void history(kind, pageNumber - 1); }, true);
        const next = button("Next", () => { void history(kind, pageNumber + 1); }, true);
        const pageLabel = element("span", "");
        previous.disabled = true;
        next.disabled = true;
        pager.append(previous, pageLabel, next);
        body.append(refresh, list, pager);
        navigation(isBooking ? [["Back to account", "menu"]] : [["New support request", "help"], ["Back to account", "menu"]]);

        function active() { return !stopped && context.current(); }

        function requestRefresh(immediate = false) {
            if (!active()) return;
            dirty = true;
            if (doc.hidden || reading || mutating || pendingCancel) return;
            if (scheduled !== null) {
                if (!immediate) return;
                root.clearTimeout(scheduled);
                scheduled = null;
            }
            if (immediate) void readHistory();
            else scheduled = root.setTimeout(() => {
                scheduled = null;
                void readHistory();
            }, 150);
        }

        function makeCard(item) {
            const card = element("article", undefined, "or-history-item");
            card.append(element("h3", isBooking ? item.propertyName : item.subject));
            card.append(element("span", String(item.status || "").replaceAll("_", " "), "or-status"));
            if (isBooking) {
                card.append(element("p", (item.stayType === "HOURLY" ? "Hourly stay" : "Daily stay") + " · " + item.guests + " guest(s)"));
                card.append(element("p", formatDate(item.startsAt) + " – " + formatDate(item.endsAt), "or-muted"));
                if (item.note) card.append(element("p", item.note));
                if (item.status === "REQUESTED") {
                    const cancel = button("Cancel request", () => {
                        if (cancel.disabled || !active() || mutating || pendingCancel) return;
                        cancel.disabled = true;
                        pendingCancel = {item, button: cancel};
                        if (!reading) void runCancellation();
                    }, true);
                    cancel.dataset.historyAction = item.id + ":cancel";
                    card.append(cancel);
                }
            } else {
                card.append(element("p", item.message));
                for (const reply of item.replies || []) {
                    const replyBox = element("div", undefined, "or-support-reply");
                    replyBox.append(element("strong", "Customer service"), element("p", reply.message), element("small", formatDate(reply.occurredAt)));
                    card.append(replyBox);
                }
            }
            card.append(element("small", "Submitted " + formatDate(item.createdAt), "or-muted"));
            return card;
        }

        function renderHistory(data) {
            const signature = JSON.stringify(data);
            if (signature === lastSignature) return;
            const focusedAction = doc.activeElement?.dataset?.historyAction;
            const bodyScroll = body.scrollTop;
            const dialogScroll = dialog.scrollTop;
            const nextRows = new Map();
            const nodes = data.items.map(item => {
                if (!item || typeof item.id !== "string" || !item.id || nextRows.has(item.id)) {
                    throw new Error("Unable to load your history.");
                }
                const itemSignature = JSON.stringify(item);
                const existing = rowCache.get(item.id);
                const node = existing?.signature === itemSignature ? existing.node : makeCard(item);
                nextRows.set(item.id, {node, signature: itemSignature});
                return node;
            });
            if (!nodes.length) nodes.push(element("p", isBooking ? "You have no booking requests yet." : "You have no support requests yet.", "or-intro"));
            list.replaceChildren(...nodes);
            rowCache = nextRows;
            lastSignature = signature;
            previous.disabled = pageNumber <= 0;
            next.disabled = pageNumber + 1 >= data.totalPages;
            pageLabel.textContent = "Page " + (data.totalPages ? pageNumber + 1 : 0) + " of " + data.totalPages;
            if (focusedAction) {
                const replacement = list.querySelectorAll("button");
                (Array.from(replacement).find(node => node.dataset.historyAction === focusedAction) || refresh).focus();
            }
            body.scrollTop = bodyScroll;
            dialog.scrollTop = dialogScroll;
        }

        async function runCancellation() {
            if (!active() || reading || mutating || !pendingCancel) return;
            const change = pendingCancel;
            pendingCancel = null;
            mutating = true;
            let succeeded = false;
            try {
                const saved = await client.request(API + "/booking-requests/" + encodeURIComponent(change.item.id) + "/cancel", {
                    method: "PATCH", body: {expectedRevision: change.item.revision}, signal: context.signal
                });
                if (!active()) return;
                if (!saved || saved.id !== change.item.id || saved.status !== "CANCELLED") {
                    throw new Error("Cancellation could not be confirmed. Refresh before trying again.");
                }
                succeeded = true;
                publishPrivateChange();
                feedback("Booking request cancelled.");
            } catch (error) {
                if (active() && error.name !== "AbortError") feedback(error.message, true);
            } finally {
                mutating = false;
                if (active()) {
                    if (!succeeded && change.button.isConnected) change.button.disabled = false;
                    requestRefresh(true);
                }
            }
        }

        async function readHistory() {
            if (!active() || doc.hidden || reading || mutating || pendingCancel) return;
            reading = true;
            dirty = false;
            try {
                const data = await client.request(API + path + "?page=" + pageNumber + "&size=10", {signal: context.signal});
                if (!active()) return;
                if (doc.hidden) { dirty = true; return; }
                if (pendingCancel) { dirty = true; return; }
                if (!Array.isArray(data?.items) || !Number.isSafeInteger(data.totalPages) || data.totalPages < 0) {
                    throw new Error("Unable to load your history.");
                }
                if (pageNumber > 0 && pageNumber >= data.totalPages) {
                    void history(kind, Math.max(0, data.totalPages - 1), success);
                    return;
                }
                renderHistory(data);
                if (readFailed) feedback("");
                readFailed = false;
                if (success) { feedback(success); success = ""; }
            } catch (error) {
                if (active() && error.name !== "AbortError") {
                    if (lastSignature === null) list.replaceChildren(element("p", "History is temporarily unavailable.", "or-intro"));
                    feedback(error.message, true);
                    readFailed = true;
                }
            } finally {
                reading = false;
                if (active() && pendingCancel) void runCancellation();
                else if (active() && dirty && !doc.hidden) requestRefresh();
            }
        }

        const onVisible = () => { if (!doc.hidden) requestRefresh(true); };
        doc.addEventListener("visibilitychange", onVisible);
        try {
            channel = new BroadcastChannel("onlyrooms-customer-requests");
            channel.addEventListener("message", event => {
                if (event.data === "changed") requestRefresh();
            });
        } catch { if (channel) channel.close(); channel = null; }
        const fallback = root.setInterval(() => { if (!doc.hidden) requestRefresh(); }, 20000);
        disposeHistory = () => {
            stopped = true;
            dirty = false;
            pendingCancel = null;
            rowCache.clear();
            root.clearInterval(fallback);
            if (scheduled !== null) root.clearTimeout(scheduled);
            if (channel) channel.close();
            doc.removeEventListener("visibilitychange", onVisible);
        };
        await readHistory();
        if (active()) focusFirst();
    }

    function help() {
        const context = page("Customer service");
        body.append(element("p", "For booking, account or property questions, send a support request.", "or-intro"));
        if (!client.getSession()) {
            body.append(element("p", "Sign in to contact support and track replies.", "or-muted"));
            navigation([["Login/Signup", "signin"], ["Back to account", "menu"]]);
            return;
        }
        const view = formFor(context, "Send request", async form => {
            const raw = {subject: read(form, "subject").trim(), message: read(form, "message").trim()};
            supportDraft = raw;
            const payload = Core.supportPayload({...raw, requestId: supportKeys.keyFor(raw)});
            const saved = await client.request(API + "/support-requests", {method: "POST", body: payload, signal: context.signal});
            if (!context.current()) return;
            if (!saved?.id) throw new Error("Unable to confirm this support request. Retry to check its status.");
            supportKeys.clear(); supportDraft = null;
            publishPrivateChange();
            void history("support", 0, "Support request sent.");
        });
        field(view.form, "subject", "Subject", {required: true, minLength: 5, maxLength: 120, value: supportDraft?.subject || ""});
        field(view.form, "message", "How can we help?", {textarea: true, required: true, minLength: 10, maxLength: 2000, value: supportDraft?.message || ""});
        view.form.addEventListener("input", () => {
            supportDraft = {subject: read(view.form, "subject"), message: read(view.form, "message")};
        });
        view.finish();
        navigation([["My support requests", "support"], ["Back to account", "menu"]]);
    }

    function publishPrivateChange() {
        // Same-browser invalidation only: never broadcast private request data.
        try {
            const channel = new BroadcastChannel("onlyrooms-customer-requests");
            channel.postMessage("changed"); channel.close();
        } catch { /* Other devices use authenticated refresh in the requests panel. */ }
    }

    function open(view = "menu") {
        if (["signin", "register", "verify", "password"].includes(view)) signIn();
        else if (view === "profile") void profileView();
        else if (view === "bookings") void history("bookings");
        else if (view === "support") void history("support");
        else if (view === "help") help();
        else menu();
    }

    function setProperty(property) {
        selectedProperty = property?.id ? property : null;
        const entry = doc.getElementById("requestBookingBtn");
        if (!entry) return;
        entry.disabled = !selectedProperty || !(property.dailyStayAvailable === true || property.hourlyStayAvailable === true);
        entry.textContent = "Request booking";
        if (entry.dataset.orBookingBound) return;
        entry.dataset.orBookingBound = "true";
        entry.addEventListener("click", event => {
            event.preventDefault();
            if (!entry.disabled && selectedProperty) void booking(selectedProperty.id);
        });
    }

    function setMapProperty(property) {
        previewProperty = property?.id ? property : null;
        const details = doc.getElementById("viewHotelDetailsBtn");
        if (!details) return;
        let entry = doc.getElementById("onlyroomsMapBooking");
        if (!entry) {
            entry = button("Request booking", event => {
                event.stopPropagation();
                if (previewProperty) void booking(previewProperty.id);
            }, true);
            entry.id = "onlyroomsMapBooking";
            details.insertAdjacentElement("afterend", entry);
        }
        entry.hidden = !previewProperty;
        entry.disabled = !previewProperty || !(property.dailyStayAvailable === true || property.hourlyStayAvailable === true);
    }

    root.OnlyRoomsCustomerAccount = Object.freeze({open, requestBooking: booking, setProperty, setMapProperty});
    doc.addEventListener("visibilitychange", () => {
        if (!doc.hidden && !client.getSession()) { account = null; updateAccountLabel(); }
    });
    root.addEventListener("pagehide", () => {
        stopHistory();
        epoch += 1;
        controller?.abort();
        if (dialog?.open) dialog.close();
    });
    updateAccountLabel();
})(typeof window !== "undefined" ? window : globalThis);
