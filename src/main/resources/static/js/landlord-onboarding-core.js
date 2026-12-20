(function (root, factory) {
    "use strict";
    const api = factory();
    if (typeof module === "object" && module.exports) module.exports = api;
    else root.OnlyRoomsHostCore = api;
})(typeof globalThis === "object" ? globalThis : this, function () {
    "use strict";

    const SESSION_KEY = "onlyrooms.landlord.session.v1";
    const ROUTES = Object.freeze({
        home: "/dashboard", signin: "/dashboard/sign-in",
        register: "/dashboard/register", profile: "/dashboard/profile",
        properties: "/dashboard/properties", create: "/dashboard/properties/new",
        overview: "/dashboard/summary", terms: "/dashboard/terms"
    });
    const LOCATION_FIELDS = ["address", "city", "state", "postalCode", "latitude", "longitude"];

    function routeFor(path) {
        const clean = String(path || "").replace(/\/$/, "");
        return Object.entries(ROUTES).find(([, value]) => value === clean)?.[0] || "home";
    }

    function isPrivateRoute(route) {
        return ["profile", "properties", "create", "overview", "terms"].includes(route);
    }

    function verifiedLandlord(user, userId) {
        return Boolean(user && typeof user.id === "string" && user.id &&
            (!userId || user.id === userId) && user.role === "LANDLORD" &&
            (user.hostAuthMode == null
                ? user.emailVerified === true && user.phoneVerified === true
                : ["DEMO_PHONE", "GOOGLE"].includes(user.hostAuthMode) && user.hostIdentityReady === true));
    }

    function createSessionStore({storage, now = Date.now} = {}) {
        function clear() {
            try { storage?.removeItem(SESSION_KEY); } catch { /* Memory session still works. */ }
        }
        function read() {
            try {
                const value = JSON.parse(storage?.getItem(SESSION_KEY) || "null");
                if (!value) return null;
                if (value.version !== 1 || value.role !== "LANDLORD" ||
                    typeof value.accessToken !== "string" || !value.accessToken ||
                    value.accessToken.length > 16384 || /[\r\n]/.test(value.accessToken) ||
                    typeof value.userId !== "string" || !value.userId ||
                    !Number.isFinite(value.expiresAt) || value.expiresAt <= now()) {
                    clear();
                    return null;
                }
                return {version: 1, role: "LANDLORD", accessToken: value.accessToken,
                    userId: value.userId, expiresAt: value.expiresAt};
            } catch { clear(); return null; }
        }
        function write(login) {
            if (login?.role !== "LANDLORD" || login.tokenType !== "Bearer" ||
                typeof login.accessToken !== "string" || !login.accessToken ||
                login.accessToken.length > 16384 || /[\r\n]/.test(login.accessToken) ||
                typeof login.userId !== "string" || !login.userId ||
                !Number.isFinite(login.expiresIn) || login.expiresIn <= 0) {
                throw new Error("Invalid landlord session response.");
            }
            const value = {version: 1, role: "LANDLORD", accessToken: login.accessToken,
                userId: login.userId, expiresAt: now() + login.expiresIn * 1000};
            if (!Number.isFinite(value.expiresAt)) throw new Error("Invalid session expiry.");
            try { storage?.setItem(SESSION_KEY, JSON.stringify(value)); } catch { /* Storage can be blocked. */ }
            return value;
        }
        return Object.freeze({read, write, clear});
    }

    function text(value, label, maximum, minimum = 1) {
        const result = String(value ?? "").trim();
        if (result.length < minimum || result.length > maximum) {
            throw new Error(label + " must contain " + minimum + "–" + maximum + " characters.");
        }
        return result;
    }

    function password(value) {
        const result = String(value ?? "");
        if (result.length < 8 || new TextEncoder().encode(result).length > 72) {
            throw new Error("Use a password of at least 8 characters and no more than 72 UTF-8 bytes.");
        }
        return result;
    }

    function contacts(values) {
        const email = text(values.email, "Email address", 254).toLowerCase();
        const phone = String(values.phone ?? "").trim();
        if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) throw new Error("Enter a valid email address.");
        if (!/^\d{10}$/.test(phone)) throw new Error("Enter a 10-digit phone number.");
        return {email, phone};
    }

    function registrationPayload(values) {
        const contact = contacts(values);
        const secret = password(values.password);
        if (secret !== values.confirmPassword) throw new Error("Passwords do not match.");
        return {fullName: text(values.fullName, "Full name", 100, 3), ...contact,
            password: secret, role: "LANDLORD"};
    }

    function profilePayload(values) {
        return {
            landlordType: text(values.landlordType, "Host type", 50),
            address: text(values.address, "Address", 300),
            city: text(values.city, "City", 100),
            state: text(values.state, "State", 100),
            postalCode: text(values.postalCode, "Postal code", 10)
        };
    }

    function locationLocked(property) {
        return Boolean(property && (property.verificationStatus === "VERIFIED" ||
            property.locationApprovalStatus !== "PENDING_VERIFICATION"));
    }

    function coordinate(value, label, range) {
        if (value === "" || value === null || value === undefined) throw new Error(label + " is required.");
        const number = Number(value);
        if (!Number.isFinite(number) || number < -range || number > range) {
            throw new Error("Enter a valid " + label.toLowerCase() + ".");
        }
        return number;
    }

    function lines(value, label, limit, length) {
        const result = Array.isArray(value) ? value : String(value ?? "").split(/\r?\n/);
        const items = result.map(item => String(item).trim()).filter(Boolean);
        if (items.length > limit || items.some(item => item.length > length)) {
            throw new Error(label + " supports up to " + limit + " items, each up to " + length + " characters.");
        }
        return items;
    }

    function propertyPayload(values, original = null) {
        const source = locationLocked(original) ? {...values, ...Object.fromEntries(
            LOCATION_FIELDS.map(name => [name, original[name]])
        )} : values;
        const type = String(values.propertyType || "");
        if (!["HOTEL", "APARTMENT"].includes(type)) throw new Error("Select a property type.");
        const price = String(values.nightlyPrice ?? "").trim();
        if (price && (!/^\d+(\.\d{1,2})?$/.test(price) || Number(price) < 0.01 || Number(price) > 1000000)) {
            throw new Error("Enter a nightly price from 0.01 to 1,000,000 with at most two decimal places.");
        }
        const photos = lines(values.roomPhotos, "Room photos", 10, 1000);
        for (const photo of photos) {
            let url;
            try { url = new URL(photo); } catch { throw new Error("Enter a complete HTTP or HTTPS photo URL."); }
            if (!["https:", "http:"].includes(url.protocol) || url.username || url.password) {
                throw new Error("Photo URLs must use HTTP or HTTPS without embedded credentials.");
            }
        }
        return {
            propertyName: text(values.propertyName, "Property name", 100), propertyType: type,
            description: text(values.description, "Description", 2000, 0),
            address: text(source.address, "Address", 300), city: text(source.city, "City", 100),
            state: text(source.state, "State", 100), postalCode: text(source.postalCode, "Postal code", 12),
            latitude: coordinate(source.latitude, "Latitude", 90),
            longitude: coordinate(source.longitude, "Longitude", 180),
            nightlyPrice: price ? Number(price) : null,
            hourlyStayAvailable: values.hourlyStayAvailable === true,
            dailyStayAvailable: values.dailyStayAvailable === true,
            roomPhotos: photos, roomDescription: text(values.roomDescription, "Room description", 1500, 0),
            amenities: lines(values.amenities, "Amenities", 20, 50)
        };
    }

    // Contact verification controls only the UI progression. The login endpoint
    // and /users/me remain authoritative for role and verification eligibility.
    function createVerification({api, now = Date.now} = {}) {
        let generation = 0;
        let state = {email: "", phone: "", stage: "email", sent: false,
            complete: false, busy: false, nextRequestAt: 0};
        const snapshot = () => ({...state});
        function reset(values = null) {
            generation++;
            state = {email: "", phone: "", stage: "email", sent: false,
                complete: false, busy: false, nextRequestAt: 0, ...(values ? contacts(values) : {})};
            if (values?.emailVerified === true) state.stage = "phone";
            if (values?.phoneVerified === true && values?.emailVerified === true) state.complete = true;
            state.phoneVerified = values?.phoneVerified === true;
            return snapshot();
        }
        function advance() {
            if (state.stage === "email" && !state.phoneVerified) state.stage = "phone";
            else state.complete = true;
            state.sent = false;
            state.nextRequestAt = 0;
        }
        const purpose = () => state.stage === "email" ? "EMAIL_VERIFICATION" : "PHONE_VERIFICATION";
        async function run(operation) {
            if (state.busy) return snapshot();
            const epoch = generation;
            state.busy = true;
            const current = () => {
                if (epoch !== generation) throw new DOMException("Verification ended", "AbortError");
            };
            try { await operation(current); current(); }
            finally { if (epoch === generation) state.busy = false; }
            return snapshot();
        }
        async function request() {
            if (!state.email || !state.phone) throw new Error("Enter your registered email and phone number first.");
            if (state.complete) return snapshot();
            if (state.nextRequestAt > now()) throw new Error("Wait a moment before requesting another code.");
            return run(async current => {
                for (let attempt = 0; attempt < 2 && !state.complete; attempt++) {
                    try {
                        await api("/api/auth/request-otp", {method: "POST", body: {
                            destination: state[state.stage], purpose: purpose()
                        }});
                        current();
                        state.sent = true;
                        state.nextRequestAt = now() + 60000;
                        return;
                    } catch (error) {
                        current();
                        const alreadyVerified = error.status === 400 &&
                            /^(Email|Phone number) is already verified\.$/.test(error.message);
                        if (!alreadyVerified) throw error;
                        advance();
                    }
                }
            });
        }
        async function verify(code) {
            if (!/^\d{6}$/.test(String(code))) throw new Error("Enter the six-digit verification code.");
            if (!state.sent || state.complete) throw new Error("Request a verification code first.");
            return run(async current => {
                await api("/api/auth/verify-otp", {method: "POST", body: {
                    destination: state[state.stage], purpose: purpose(), otp: String(code)
                }});
                current();
                advance();
            });
        }
        return Object.freeze({reset, snapshot, request, verify});
    }

    return Object.freeze({SESSION_KEY, ROUTES, routeFor, isPrivateRoute, verifiedLandlord,
        createSessionStore, registrationPayload, profilePayload, propertyPayload,
        locationLocked, contacts, password, createVerification});
});
