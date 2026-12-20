(function (root, factory) {
    "use strict";
    const api = factory();
    if (typeof module === "object" && module.exports) module.exports = api;
    else root.OnlyRoomsHostOnboarding = api;
})(typeof globalThis === "object" ? globalThis : this, function () {
    "use strict";

    function create(options) {
        const win = options.window || window;
        const doc = options.document || win.document;
        const Core = options.core || win.OnlyRoomsHostCore;
        const $ = id => doc.getElementById(id);
        const api = options.api;
        const verification = Core.createVerification({api});
        let epoch = 0;
        let user = null;
        let profile = null;
        let application = null;
        let capabilities = null;
        let profileLoaded = false;
        let profileRead = null;
        let readAgain = false;
        let invalidated = true;
        let checkedAt = 0;
        let authBusy = false;
        let mutationBusy = false;
        let route = Core.routeFor(win.location.pathname);
        let intendedRoute = Core.isPrivateRoute(route) ? route : "home";
        let mode = route === "register" ? "register" : "signin";
        let verificationPassword = "";
        let verificationEmail = "";
        let cooldownTimer = null;
        let workspaceKey = "";
        let editingProperty = null;
        let formDirty = false;
        let dataRevision = 0;
        let unconfirmedCreate = false;
        let quickAuth = null;
        let emailForm = false;

        function node(tag, className, value) {
            const result = doc.createElement(tag);
            if (className) result.className = className;
            if (value !== undefined) result.textContent = value;
            return result;
        }
        function button(label, action, secondary = false) {
            const result = node("button", secondary ? "secondary" : "", label);
            result.type = "button";
            result.addEventListener("click", action);
            return result;
        }
        function values(form) {
            const result = {};
            for (const field of form.elements) {
                if (field.name) result[field.name] = field.type === "checkbox" ? field.checked : field.value;
            }
            return result;
        }
        function fill(form, value) {
            for (const field of form.elements) {
                if (!field.name || !(field.name in value)) continue;
                if (field.type === "checkbox") field.checked = value[field.name] === true;
                else {
                    const next = String(Array.isArray(value[field.name]) ? value[field.name].join("\n") : value[field.name] ?? "");
                    if (field.value !== next) field.value = next;
                }
            }
        }
        function note(id, value = "", error = false) {
            const element = $(id);
            if (!element) return;
            if (element.textContent !== value) element.textContent = value;
            element.classList.toggle("error", error);
        }
        function assertCurrent(version) {
            if (version !== epoch) throw new DOMException("Account changed", "AbortError");
        }
        function authControls() {
            for (const id of ["loginButton", "hostRegisterSubmit",
                "hostVerifyCodeSubmit", "hostVerifyChange", "hostReturnQuick", "hostRegisterReturnQuick"]) {
                if ($(id)) $(id).disabled = authBusy;
            }
            $("loginView").setAttribute("aria-busy", String(authBusy));
            quickAuth?.setBusy(authBusy);
            renderVerification();
        }
        function authError(error) {
            // Translate only explicitly recognized application errors, never
            // arbitrary exception text, database details, or request metadata.
            const known = {
                "Incorrect OTP.": "Incorrect verification code.",
                "OTP has expired. Please request a new OTP.": "Code expired. Request a new one.",
                "No active OTP found.": "Request a new verification code.",
                "Maximum OTP attempts exceeded.": "Too many attempts. Request a new code.",
                "Invalid, expired or already used verification. Request a new code if needed.":
                    "Invalid or expired code. Request a new one."
            };
            if ([400, 401, 429].includes(error?.status) &&
                Object.hasOwn(known, error?.message)) return known[error.message];
            const safe = {
                400: "Check your details or code and try again.",
                401: "Sign-in details are incorrect.",
                403: "Sign-in is not available for this account.",
                409: "Use your original sign-in method or contact support.",
                429: "Please wait before trying again."
            };
            return safe[error?.status] || "Unable to complete this request. Please try again.";
        }
        async function authWork(work, label) {
            if (authBusy) return;
            const version = epoch;
            authBusy = true;
            note("loginMessage", label);
            authControls();
            try {
                await work(() => assertCurrent(version));
            } catch (error) {
                if (version === epoch && error?.name !== "AbortError") note("loginMessage", authError(error), true);
            } finally {
                if (version === epoch) { authBusy = false; authControls(); }
            }
        }

        function clearAuthPasswords() {
            $("password").value = "";
            const form = $("hostRegisterForm");
            form.elements.namedItem("password").value = "";
            form.elements.namedItem("confirmPassword").value = "";
        }
        function showAuth(nextMode, clearMessage = true) {
            mode = nextMode;
            $("loginView").hidden = false;
            const showQuick = Boolean(quickAuth && mode !== "verify" && !emailForm);
            $("loginForm").hidden = mode !== "signin" || showQuick;
            $("hostRegisterForm").hidden = mode !== "register" || showQuick;
            const emailOption = $("hostUseLegacy");
            if (emailOption) emailOption.textContent = mode === "register"
                ? "Register with email and password" : "Sign in with email and password";
            // The return actions now live beside the subtitle, outside the forms.
            if ($("hostReturnQuick")) {
                $("hostReturnQuick").hidden = !quickAuth || $("loginForm").hidden;
            }
            if ($("hostRegisterReturnQuick")) {
                $("hostRegisterReturnQuick").hidden = !quickAuth || $("hostRegisterForm").hidden;
            }
            if ($("loginForm").hidden) $("password").value = "";
            if ($("hostRegisterForm").hidden) {
                const form = $("hostRegisterForm");
                form.elements.namedItem("password").value = "";
                form.elements.namedItem("confirmPassword").value = "";
            }
            quickAuth?.setVisible(showQuick);
            $("hostVerifySection").hidden = mode !== "verify";
            if ($("hostAuthTabs")) $("hostAuthTabs").hidden = mode === "verify";
            $("dashboard").hidden = true;
            $("hostWorkspace").hidden = true;
            $("hostNavigation").hidden = true;
            options.onViewChange?.("auth", false);
            for (const [id, active] of [["hostSignInTab", mode === "signin"], ["hostRegisterTab", mode !== "signin"]]) {
                if (active) $(id).setAttribute("aria-current", "page");
                else $(id).removeAttribute("aria-current");
            }
            $("hostAuthIntro").textContent = mode === "register" ? "Create your host account."
                : mode === "verify" ? "Verify your contact details to continue."
                    : "Sign in to your landlord account.";
            if (clearMessage) note("loginMessage");
        }

        function navigate(next, replace = false) {
            if (!Core.ROUTES[next] || authBusy || mutationBusy) return;
            if (Core.isPrivateRoute(next)) intendedRoute = next;
            route = next;
            editingProperty = null;
            workspaceKey = "";
            formDirty = false;
            win.history[replace ? "replaceState" : "pushState"]({}, "", Core.ROUTES[next]);
            if (!user) {
                emailForm = false;
                clearAuthPasswords();
                clearVerification();
                showAuth(next === "register" ? "register" : "signin");
            } else {
                renderRoute(true);
                if (next === "profile" || next === "create") void refresh({force: true});
            }
        }

        function linkRoutes(container) {
            for (const link of container.querySelectorAll("[data-host-route]")) {
                link.addEventListener("click", event => {
                    if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey || event.button > 0) return;
                    event.preventDefault();
                    navigate(link.dataset.hostRoute);
                    const menu = $("managementMenu");
                    if (menu) menu.open = false;
                });
            }
        }
        linkRoutes(doc);
        win.addEventListener("popstate", () => {
            route = Core.routeFor(win.location.pathname);
            if (Core.isPrivateRoute(route)) intendedRoute = route;
            editingProperty = null;
            workspaceKey = "";
            formDirty = false;
            if (!user) {
                epoch++;
                authBusy = false;
                clearAuthPasswords();
                clearVerification();
                emailForm = false;
                showAuth(route === "register" ? "register" : "signin");
                authControls();
            }
            else renderRoute();
        });

        function renderVerification() {
            clearTimeout(cooldownTimer);
            cooldownTimer = null;
            if (mode !== "verify") return;
            const state = verification.snapshot();
            const started = Boolean(state.email);
            $("hostVerifyCodeSection").hidden = !started;
            if (!started) return;
            const label = state.stage === "email" ? "Email" : "Phone";
            const destination = state.stage === "phone"
                ? "Mobile ending " + state.phone.slice(-4)
                : "Email verification";
            note("hostVerifyDestination", destination);
            $("hostVerifyCodeForm").elements.namedItem("otp").disabled = authBusy || !state.sent;
            $("hostVerifyCodeSubmit").disabled = authBusy || !state.sent;
            const remaining = Math.max(0, Math.ceil((state.nextRequestAt - Date.now()) / 1000));
            $("hostVerifyResend").textContent = remaining ? "Resend in " + remaining + "s" : state.sent ? "Resend code" : "Send " + label.toLowerCase() + " code";
            $("hostVerifyResend").disabled = authBusy || remaining > 0;
            if (remaining > 0) cooldownTimer = setTimeout(renderVerification, 1000);
        }

        function clearVerification() {
            verificationPassword = "";
            verificationEmail = "";
            verification.reset();
            clearTimeout(cooldownTimer);
            cooldownTimer = null;
            $("hostVerifyCodeForm").reset();
        }
        async function signInLegacy(email, secret, check) {
            const required = await options.authenticate(email, secret, check);
            if (!required) return;
            check();
            const contact = Core.contacts(required);
            if (contact.email !== email ||
                typeof required.emailVerified !== "boolean" ||
                typeof required.phoneVerified !== "boolean" ||
                (required.emailVerified && required.phoneVerified)) {
                throw new Error("Invalid verification response.");
            }
            verificationPassword = secret;
            verificationEmail = email;
            verification.reset({...contact, emailVerified: required.emailVerified,
                phoneVerified: required.phoneVerified});
            showAuth("verify");
            renderVerification();
            await requestCode(check);
        }

        async function finishVerification(check) {
            check();
            const secret = verificationPassword;
            const email = verificationEmail;
            clearVerification();
            emailForm = true;
            route = "signin";
            win.history.replaceState({}, "", Core.ROUTES.signin);
            if (secret) {
                $("email").value = email;
                showAuth("signin");
                note("loginMessage", "Contact details verified. Signing in…");
                await signInLegacy(email, secret, check);
            } else {
                $("email").value = email;
                showAuth("signin");
                note("loginMessage", "Contact details verified. Sign in to continue.");
            }
        }
        async function requestCode(check) {
            await verification.request();
            check();
            if (verification.snapshot().complete) await finishVerification(check);
            else note("loginMessage", "Verification code sent.");
            renderVerification();
        }
        $("loginForm").addEventListener("submit", event => {
            event.preventDefault();
            if (authBusy || mode !== "signin" || $("loginForm").hidden || !event.currentTarget.reportValidity()) return;
            const email = $("email").value.trim().toLowerCase();
            const secret = $("password").value;
            $("password").value = "";
            return authWork(check => signInLegacy(email, secret, check), "Signing in…");
        });
        $("hostRegisterForm").addEventListener("submit", event => {
            event.preventDefault();
            const form = event.currentTarget;
            if (authBusy || mode !== "register" || form.hidden || !form.reportValidity()) return;
            let payload;
            try { payload = Core.registrationPayload(values(form)); }
            catch (error) {
                // Local form validation only: never display server exception details here.
                note("loginMessage", error.message, true);
                return;
            }
            return authWork(async check => {
                await api("/api/users/register", {method: "POST", body: payload});
                check();
                verificationPassword = payload.password;
                verificationEmail = payload.email;
                form.reset();
                verification.reset(payload);
                showAuth("verify");
                await requestCode(check);
            }, "Creating your account…");
        });
        $("hostVerifyResend").addEventListener("click", () => authWork(requestCode, "Requesting verification code…"));
        $("hostVerifyCodeForm").addEventListener("submit", event => {
            event.preventDefault();
            if (!event.currentTarget.reportValidity()) return;
            const input = event.currentTarget.elements.namedItem("otp");
            const code = input.value;
            input.value = "";
            return authWork(async check => {
                await verification.verify(code);
                check();
                if (verification.snapshot().complete) await finishVerification(check);
                else note("loginMessage", "Email verified. Send the phone verification code to continue.");
                renderVerification();
            }, "Verifying code…");
        });
        $("hostVerifyChange").addEventListener("click", () => {
            if (authBusy) return;
            clearVerification();
            clearAuthPasswords();
            emailForm = true;
            route = "signin";
            win.history.replaceState({}, "", Core.ROUTES.signin);
            showAuth("signin");
            authControls();
        });

        async function optionalGet(path) {
            try { return await api(path); }
            catch (error) { if (error.status === 404) return null; throw error; }
        }

        async function refresh({force = false} = {}) {
            if (!user) return;
            if (mutationBusy && !force) return;
            if (profileRead) { if (force) readAgain = true; return profileRead; }
            const needsWatching = route === "profile" || route === "create" || !profile || application?.status === "PENDING";
            if (!force && profileLoaded && !invalidated && (!needsWatching || Date.now() - checkedAt < 15000)) return;
            const version = epoch;
            const revision = dataRevision;
            invalidated = false;
            profileRead = (async () => {
                try {
                    const [nextProfile, nextCapabilities] = await Promise.all([
                        optionalGet("/api/landlord/profile"),
                        capabilities ? Promise.resolve(capabilities) : api("/api/landlord/host-application/capabilities")
                    ]);
                    assertCurrent(version);
                    if (revision !== dataRevision) { invalidated = true; return; }
                    if (nextProfile && nextProfile.userId !== user.id) throw new Error("Invalid landlord profile response.");
                    if (typeof nextCapabilities?.enabled !== "boolean") throw new Error("Host application availability could not be verified.");
                    const nextApplication = nextCapabilities.enabled ? await optionalGet("/api/landlord/host-application") : null;
                    assertCurrent(version);
                    if (revision !== dataRevision) { invalidated = true; return; }
                    if (nextApplication && nextApplication.landlordId !== user.id) throw new Error("Invalid host application response.");
                    const initialRead = !profileLoaded;
                    profile = nextProfile;
                    capabilities = nextCapabilities;
                    application = nextApplication;
                    profileLoaded = true;
                    checkedAt = Date.now();
                    if (initialRead && !formDirty) workspaceKey = "";
                    renderRoute();
                    syncSelected();
                    options.onProfileChanged?.();
                } catch (error) {
                    if (version === epoch && error?.name !== "AbortError") {
                        invalidated = true;
                        note($("hostWorkspace").hidden ? "message" : "hostWorkspaceMessage",
                            error.message || "Unable to load host details. Try again.", true);
                    }
                } finally {
                    if (version === epoch) {
                        profileRead = null;
                        if (readAgain) { readAgain = false; void refresh({force: true}); }
                    }
                }
            })();
            return profileRead;
        }

        function field(form, config) {
            const label = node("label", config.wide ? "wide" : "", config.label);
            const input = node(config.options ? "select" : config.multiline ? "textarea" : "input");
            input.name = config.name;
            if (config.options) {
                for (const [value, title] of config.options) {
                    const option = node("option", "", title); option.value = value; input.append(option);
                }
            } else if (!config.multiline) input.type = config.type || "text";
            if (config.max) input.maxLength = config.max;
            if (config.required) input.required = true;
            if (config.min !== undefined) input.min = config.min;
            if (config.maximum !== undefined) input.max = config.maximum;
            if (config.step) input.step = config.step;
            if (config.readOnly) input.readOnly = true;
            if (config.autocomplete) input.autocomplete = config.autocomplete;
            input.value = config.value ?? "";
            label.append(input); form.append(label);
            return input;
        }
        function checkbox(form, name, label, checked) {
            const wrapper = node("label", "host-checkbox");
            const input = node("input"); input.type = "checkbox"; input.name = name; input.checked = checked;
            wrapper.append(input, node("span", "", label)); form.append(wrapper);
        }
        function workspace(title) {
            const panel = $("hostWorkspace");
            panel.replaceChildren();
            const heading = node("div", "host-workspace-header");
            heading.append(node("h1", "", title), button("My properties", () => navigate("properties"), true));
            const message = node("p", "message"); message.id = "hostWorkspaceMessage";
            message.setAttribute("role", "status"); message.setAttribute("aria-live", "polite");
            panel.append(heading, message);
            return panel;
        }
        async function mutate(work, message) {
            if (mutationBusy || !user) return;
            const version = epoch;
            mutationBusy = true;
            dataRevision++;
            const panel = $("hostWorkspace");
            panel.setAttribute("aria-busy", "true");
            const controls = [...panel.querySelectorAll("button:not(:disabled)")];
            for (const control of controls) control.disabled = true;
            note("hostWorkspaceMessage", message);
            try { await work(() => assertCurrent(version)); }
            catch (error) {
                if (version === epoch && error?.name !== "AbortError") note("hostWorkspaceMessage", error.message || "Unable to save. Please try again.", true);
            } finally {
                if (version === epoch) {
                    mutationBusy = false;
                    panel.setAttribute("aria-busy", "false");
                    for (const control of controls) control.disabled = control.dataset.confirmationPending === "true";
                    updateProfileStatus();
                    syncSelected();
                }
            }
        }

        function showProfile() {
            const panel = workspace("Host profile");
            const status = node("div", "host-application"); status.id = "hostProfileStatus";
            const badge = node("span", "host-status"); badge.id = "hostProfileBadge";
            const detail = node("p", "muted"); detail.id = "hostApplicationDetail";
            const apply = button("Submit for review", () => mutate(async check => {
                const result = await api("/api/landlord/host-application", {method: "POST", body: {}});
                check();
                application = result;
                await refresh({force: true});
                check();
                note("hostWorkspaceMessage", "Host application submitted for review.");
            }, "Submitting host application…"));
            apply.id = "hostApplicationSubmit";
            const retry = button("Refresh status", () => refresh({force: true}), true);
            const controls = node("div", "host-form-actions"); controls.append(apply, retry);
            status.append(badge, detail, controls); panel.append(status);
            const form = node("form"); form.id = "hostProfileForm";
            const grid = node("div", "host-form-grid");
            if (user.hostAuthMode) {
                field(grid, {name: "fullName", label: "Full name", required: true, max: 100,
                    value: user.fullName || "", readOnly: Boolean(user.fullName), wide: true, autocomplete: "name"});
            }
            const types = [["HOTEL_OWNER", "Hotel owner"], ["HOTEL_MANAGER", "Hotel manager"], ["APARTMENT_OWNER", "Apartment owner"]];
            if (profile?.landlordType && !types.some(([value]) => value === profile.landlordType)) types.push([profile.landlordType, profile.landlordType]);
            field(grid, {name: "landlordType", label: "Host type", options: types, required: true, value: profile?.landlordType || "HOTEL_OWNER"});
            field(grid, {name: "address", label: "Address", required: true, max: 300, wide: true, autocomplete: "street-address"});
            field(grid, {name: "city", label: "City", required: true, max: 100, autocomplete: "address-level2"});
            field(grid, {name: "state", label: "State", required: true, max: 100, autocomplete: "address-level1"});
            field(grid, {name: "postalCode", label: "Postal code", required: true, max: 10, autocomplete: "postal-code"});
            const actions = node("div", "host-form-actions");
            const save = node("button", "", profile ? "Save profile" : "Create host profile"); save.id = "hostProfileSave"; save.type = "submit";
            actions.append(save); form.append(grid, actions); panel.append(form);
            if (profile) fill(form, profile);
            form.addEventListener("input", () => { formDirty = true; updateProfileStatus(); });
            form.addEventListener("submit", event => {
                event.preventDefault(); if (!form.reportValidity()) return;
                return mutate(async check => {
                    const draft = values(form);
                    const payload = Core.profilePayload(draft);
                    if (user.hostAuthMode && !user.fullName) {
                        const fullName = String(draft.fullName || "").trim();
                        if (fullName.length < 3 || fullName.length > 100) throw new Error("Enter your full name.");
                        const saved = await api("/api/landlord/account/name", {method: "PATCH", body: {fullName}});
                        check();
                        if (saved?.fullName !== fullName) throw new Error("Unable to confirm the saved name.");
                        user = {...user, fullName: saved.fullName};
                        form.elements.namedItem("fullName").readOnly = true;
                    }
                    const result = await api("/api/landlord/profile", {method: profile ? "PUT" : "POST", body: payload});
                    check();
                    if (result?.userId !== user.id) throw new Error("Invalid landlord profile response.");
                    profile = result; formDirty = false;
                    await refresh({force: true}); check();
                    note("hostWorkspaceMessage", "Host profile saved.");
                }, "Saving profile…");
            });
            const unlock = node("div", "host-application"); unlock.id = "hostProfileUnlock";
            const request = button("Send unlock code", () => mutate(async check => {
                await api("/api/landlord/profile/unlock/request-otp", {method: "POST"}); check();
                $("hostUnlockForm").hidden = false;
                note("hostWorkspaceMessage", "Unlock code sent to your verified email.");
            }, "Requesting unlock code…"));
            const unlockForm = node("form"); unlockForm.id = "hostUnlockForm"; unlockForm.hidden = true;
            const code = field(unlockForm, {name: "otp", label: "Unlock code", required: true, max: 6});
            code.inputMode = "numeric"; code.pattern = "[0-9]{6}"; code.autocomplete = "one-time-code";
            const unlockSubmit = node("button", "", "Unlock profile"); unlockSubmit.type = "submit"; unlockForm.append(unlockSubmit);
            unlockForm.addEventListener("submit", event => {
                event.preventDefault(); if (!unlockForm.reportValidity()) return;
                const otp = code.value; code.value = "";
                return mutate(async check => {
                    await api("/api/landlord/profile/unlock/verify-otp", {method: "POST", body: {otp}}); check();
                    await refresh({force: true}); check(); note("hostWorkspaceMessage", "Host profile unlocked.");
                }, "Unlocking profile…");
            });
            unlock.append(node("p", "muted", "Unlock your profile to make changes."), request, unlockForm);
            panel.append(unlock);
            updateProfileStatus();
        }

        function updateProfileStatus() {
            if (!$("hostProfileForm") || workspaceKey !== "profile") return;
            const pending = application?.status === "PENDING";
            const locked = profile?.profileLocked === true;
            const state = !profile ? "NEW" : pending ? "PENDING" : profile.verificationStatus;
            const badge = $("hostProfileBadge");
            badge.dataset.status = state;
            badge.textContent = !profile ? "Complete your profile" : pending ? "Review pending" :
                state === "VERIFIED" ? "Host verified" : state === "REJECTED" ? "Changes needed" : "Not yet verified";
            let detail = "Save your host profile, then submit it for review.";
            if (profile && capabilities?.enabled === false) detail = "Host application review is unavailable in this environment.";
            else if (pending) detail = "Your host application is awaiting administrator review.";
            else if (application?.status === "REJECTED") detail = application.rejectionReason || "Update your profile and submit it again.";
            else if (profile?.verificationStatus === "VERIFIED") detail = "Your host profile is ready for property management.";
            else if (profile) detail = "Submit your host profile for administrator review.";
            note("hostApplicationDetail", detail);
            $("hostApplicationSubmit").hidden = !capabilities?.enabled || profile?.verificationStatus === "VERIFIED";
            $("hostApplicationSubmit").disabled = mutationBusy || !profile || pending || locked || formDirty;
            $("hostProfileSave").disabled = mutationBusy || pending || locked || !profileLoaded;
            $("hostProfileSave").textContent = profile ? "Save profile" : "Create host profile";
            if (profile && !formDirty && !mutationBusy) fill($("hostProfileForm"), profile);
            for (const element of $("hostProfileForm").elements) {
                if (element.tagName !== "BUTTON") element.disabled = pending || locked || !profileLoaded;
            }
            $("hostProfileUnlock").hidden = !locked;
        }

        function showPropertyForm() {
            const original = editingProperty;
            const panel = workspace(original ? "Edit property" : "Add a property");
            if (!original && unconfirmedCreate) {
                showUnconfirmedProperty(panel);
                return;
            }
            const permitted = Boolean(profile && !profile.profileLocked &&
                (!original || profile.verificationStatus === "VERIFIED") && !original?.archived);
            if (!permitted) {
                const reason = !profile ? "Complete your host profile before adding a property."
                    : profile.profileLocked ? "Unlock your host profile before managing properties."
                        : original?.archived ? "Archived properties cannot be edited." : "Host verification is required before editing property details.";
                panel.append(node("p", "muted", reason), button("Open host profile", () => navigate("profile")));
                return;
            }
            panel.append(node("p", "muted", original ? "Saved changes return the property to pending review."
                : "New properties remain offline until approved by an administrator."));
            const form = node("form"); form.id = "hostPropertyForm";
            const grid = node("div", "host-form-grid");
            field(grid, {name: "propertyName", label: "Property name", required: true, max: 100});
            field(grid, {name: "propertyType", label: "Property type", required: true, options: [["HOTEL", "Hotel"], ["APARTMENT", "Apartment"]]});
            field(grid, {name: "description", label: "Description", multiline: true, max: 2000, wide: true});
            const locked = Core.locationLocked(original);
            for (const item of [
                {name: "address", label: "Address", max: 300, wide: true},
                {name: "city", label: "City", max: 100}, {name: "state", label: "State", max: 100},
                {name: "postalCode", label: "Postal code", max: 12},
                {name: "latitude", label: "Latitude", type: "number", step: "any", min: -90, maximum: 90},
                {name: "longitude", label: "Longitude", type: "number", step: "any", min: -180, maximum: 180}
            ]) field(grid, {...item, required: true, readOnly: locked});
            if (locked) grid.append(node("p", "muted wide", "Approved location locked. Use Change location in the property details to request a move."));
            field(grid, {name: "nightlyPrice", label: "Nightly price (₹)", type: "number", step: "0.01", min: "0.01", maximum: 1000000});
            field(grid, {name: "roomDescription", label: "Room description", max: 1500, multiline: true, wide: true});
            field(grid, {name: "roomPhotos", label: "Photo URLs — one per line", multiline: true, wide: true});
            field(grid, {name: "amenities", label: "Amenities — one per line", multiline: true, wide: true});
            checkbox(grid, "dailyStayAvailable", "Daily stays", true);
            checkbox(grid, "hourlyStayAvailable", "Hourly stays", false);
            const actions = node("div", "host-form-actions");
            const submit = node("button", "", original ? "Save changes for review" : "Submit property for review"); submit.type = "submit";
            actions.append(submit, button("Cancel", () => navigate("properties"), true));
            form.append(grid, actions); panel.append(form);
            if (original) fill(form, original);
            form.addEventListener("input", () => { formDirty = true; });
            form.addEventListener("submit", event => {
                event.preventDefault(); if (!form.reportValidity()) return;
                return mutate(async check => {
                    const payload = Core.propertyPayload(values(form), original);
                    const path = "/api/properties" + (original ? "/" + encodeURIComponent(original.id) : "");
                    let result;
                    try {
                        result = await api(path, {method: original ? "PUT" : "POST", body: payload});
                    } catch (error) {
                        check();
                        if (!original && (typeof error.status !== "number" || error.status >= 500)) {
                            unconfirmedCreate = true;
                            submit.dataset.confirmationPending = "true";
                            showUnconfirmedProperty(panel);
                            throw new Error("The submission result is not confirmed. Check My properties before submitting again.");
                        }
                        throw error;
                    }
                    check();
                    if (!result?.id || result.landlordId !== user.id || result.verificationStatus !== "PENDING") {
                        throw new Error("Property save could not be confirmed. Refresh My properties before retrying.");
                    }
                    editingProperty = null; formDirty = false; workspaceKey = "";
                    route = "properties";
                    win.history.replaceState({}, "", Core.ROUTES.properties);
                    renderRoute();
                    await options.onPropertySaved(result, original ? "updated" : "created");
                }, original ? "Saving property…" : "Submitting property…");
            });
        }

        function showUnconfirmedProperty(panel) {
            if (panel.querySelector("#hostCheckSubmission")) return;
            const section = node("div", "host-application");
            section.append(node("p", "muted", "The last submission may have succeeded. Check your saved properties before submitting again."));
            const check = button("Check My properties", () => mutate(async current => {
                await options.reconcileProperties(); current();
                unconfirmedCreate = false; workspaceKey = ""; editingProperty = null; route = "properties";
                win.history.replaceState({}, "", Core.ROUTES.properties);
                renderRoute();
            }, "Checking saved properties…"));
            check.id = "hostCheckSubmission";
            section.append(check); panel.append(section);
        }

        function renderRoute(focus = false) {
            if (!user) return;
            $("hostNavigation").hidden = false;
            $("loginView").hidden = true;
            let view = editingProperty ? "edit" : route;
            if (["home", "signin", "register"].includes(view)) view = "requests";
            if (profileLoaded && ((!profile && view === "create") || (user.hostAuthMode && !user.fullName))) view = "profile";
            const showWorkspace = ["profile", "create", "edit"].includes(view);
            $("hostWorkspace").hidden = !showWorkspace;
            $("dashboard").hidden = view !== "properties";
            for (const link of doc.querySelectorAll("[data-host-route]")) {
                if (link.dataset.hostRoute === (view === "requests" ? "home" : view)) link.setAttribute("aria-current", "page");
                else link.removeAttribute("aria-current");
            }
            options.onViewChange?.(view, focus);
            if (showWorkspace && workspaceKey !== view) {
                workspaceKey = view;
                formDirty = false;
                if (view === "profile") showProfile(); else showPropertyForm();
            }
            if (view === "profile") updateProfileStatus();
            if (focus && showWorkspace) $("hostWorkspace").focus({preventScroll: true});
        }

        function syncSelected() {
            const property = options.getSelectedProperty();
            const control = $("editPropertyButton");
            control.hidden = !user || !property;
            control.disabled = mutationBusy || !profile || profile.profileLocked || profile.verificationStatus !== "VERIFIED" || property?.archived === true;
            control.title = control.disabled ? "A verified, unlocked host profile is required to edit an active property." : "Edit property details";
            const reason = activationReason();
            $("hostActivationNotice").hidden = !reason;
            note("hostActivationNotice", reason);
        }

        function activationReason() {
            if (!user) return "";
            if (!profileLoaded) return "Checking host profile…";
            if (!profile) return "Complete your host profile before going live.";
            if (profile.profileLocked) return "Unlock your host profile before going live.";
            if (profile.verificationStatus === "REJECTED") return "Update your host application before going live.";
            if (profile.verificationStatus !== "VERIFIED") return "Host verification is pending. Properties can go live after approval.";
            return "";
        }
        $("editPropertyButton").addEventListener("click", () => {
            if (mutationBusy || $("editPropertyButton").disabled) return;
            const property = options.getSelectedProperty();
            if (!property) return;
            editingProperty = JSON.parse(JSON.stringify(property));
            workspaceKey = ""; formDirty = false;
            route = "properties";
            win.history.pushState({}, "", Core.ROUTES.properties);
            renderRoute(true);
        });

        async function authenticated(identity) {
            if (!Core.verifiedLandlord(identity)) throw new Error("A verified landlord account is required.");
            user = identity;
            quickAuth?.setVisible(false);
            mode = "signin";
            verificationPassword = "";
            verification.reset();
            $("hostRegisterForm").reset();
            $("hostVerifyCodeForm").reset();
            route = intendedRoute;
            workspaceKey = "";
            // Keep the requested sub-route after successful authentication.
            win.history.replaceState({}, "", Core.ROUTES[route]);
            renderRoute();
            await refresh({force: true});
            if (!user) return;
            if (profileLoaded && ((!profile && route === "home") || (user.hostAuthMode && !user.fullName))) {
                route = "profile";
                win.history.replaceState({}, "", Core.ROUTES.profile);
            }
            renderRoute();
        }

        function reset({preserveRoute = false} = {}) {
            epoch++;
            user = null; profile = null; application = null; capabilities = null;
            profileLoaded = false; profileRead = null; readAgain = false; checkedAt = 0; invalidated = true;
            authBusy = false; mutationBusy = false; verificationPassword = ""; verificationEmail = "";
            emailForm = false;
            clearAuthPasswords();
            quickAuth?.setVisible(false);
            dataRevision++; unconfirmedCreate = false;
            verification.reset(); editingProperty = null; workspaceKey = ""; formDirty = false;
            clearTimeout(cooldownTimer); cooldownTimer = null;
            $("hostWorkspace").replaceChildren();
            $("hostRegisterForm").reset(); $("hostVerifyCodeForm").reset();
            if (!preserveRoute) {
                route = "signin"; intendedRoute = "home";
                win.history.replaceState({}, "", Core.ROUTES.signin);
            }
            showAuth(route === "register" ? "register" : "signin");
            authControls();
        }

        function invalidate() {
            if (!profile || application?.status === "PENDING" || route === "profile") invalidated = true;
        }
        function suspend() {
            quickAuth?.setVisible(false);
            epoch++;
            clearAuthPasswords();
            clearVerification();
            profileRead = null;
            authBusy = false;
        }

        function setRestoring(value) {
            authBusy = value === true;
            authControls();
        }

        if ($("hostQuickAuth") && win.OnlyRoomsQuickHostAuth && options.acceptLogin) {
            quickAuth = win.OnlyRoomsQuickHostAuth.create({window: win, document: doc, api,
                work: authWork, onSession: options.acceptLogin,
                note: (message, error) => note("loginMessage", message, error),
                onLegacy: () => {
                    if (authBusy || !["signin", "register"].includes(mode)) return;
                    emailForm = true;
                    showAuth(mode);
                }});
            for (const id of ["hostReturnQuick", "hostRegisterReturnQuick"]) {
                $(id)?.addEventListener("click", () => {
                    if (authBusy || !["signin", "register"].includes(mode)) return;
                    clearAuthPasswords();
                    emailForm = false;
                    showAuth(mode);
                });
            }
        }
        showAuth(mode);
        return Object.freeze({authenticated, reset, refresh, invalidate, syncSelected, suspend,
            navigate, setRestoring, activationReason,
            canActivate: () => Boolean(user && profileLoaded && profile &&
                profile.verificationStatus === "VERIFIED" && !profile.profileLocked),
            isMutationBusy: () => mutationBusy});
    }
    return Object.freeze({create});
});
