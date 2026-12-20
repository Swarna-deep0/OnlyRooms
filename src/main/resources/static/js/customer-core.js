(function (root, factory) {
    "use strict";
    const api = factory(root);
    if (typeof module === "object" && module.exports) module.exports = api;
    else root.OnlyRoomsCustomerCore = api;
})(typeof globalThis !== "undefined" ? globalThis : this, function (env) {
    "use strict";

    const SESSION_KEY = "onlyrooms_customer_session_v1";
    const DAY_MS = 86400000;
    const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
    const ID = /^[A-Za-z0-9_-]{1,100}$/;
    const CUSTOMER_LOGIN_ERROR = "Unregistered email";
    const CUSTOMER_VERIFY_CONTACTS = "Verify your email and phone before signing in.";
    const PUBLIC_POSTS = new Set([
        "/api/auth/customer/login", "/api/auth/customer/request-otp", "/api/auth/customer/verify-otp",
        "/api/auth/customer/forgot-password/request-otp", "/api/auth/customer/forgot-password/reset",
        "/api/auth/customer/register",
        "/api/auth/customer/phone/request", "/api/auth/customer/phone/verify"
    ]);

    class ApiError extends Error {
        constructor(status, message, fieldErrors = {}, retryAfter = 0) {
            super(message);
            this.name = "ApiError";
            this.status = status;
            this.fieldErrors = fieldErrors;
            this.retryAfter = retryAfter;
        }
    }

    function cleanMessage(value, fallback) {
        return typeof value === "string" && value.trim()
            ? value.trim().replace(/[\u0000-\u0008\u000b\u000c\u000e-\u001f]/g, "").slice(0, 300)
            : fallback;
    }

    function parseBodyError(body, status) {
        const fallback = status === 401 ? "Please sign in to continue."
            : status === 403 ? "You do not have permission to perform this action."
            : status === 404 ? "The requested item is unavailable."
            : status === 409 ? "This request conflicts with the current state. Refresh and try again."
            : status === 429 ? "Too many requests. Please wait and try again."
            : status >= 500 ? "The service is temporarily unavailable. Please try again."
            : "Check the details and try again.";
        if (status >= 500) return {message: fallback, fieldErrors: {}};
        const fieldErrors = Object.create(null);
        if (body && typeof body === "object" && body.messages &&
            typeof body.messages === "object" && !Array.isArray(body.messages)) {
            for (const [key, value] of Object.entries(body.messages).slice(0, 12)) {
                if (/^[A-Za-z][A-Za-z0-9_.]{0,79}$/.test(key) && typeof value === "string") {
                    fieldErrors[key] = cleanMessage(value, "Check this field.");
                }
            }
        }
        return {
            message: cleanMessage(body && body.message,
                Object.values(fieldErrors)[0] || fallback),
            fieldErrors
        };
    }

    function abortError(message = "The request was cancelled.") {
        const error = new Error(message);
        error.name = "AbortError";
        return error;
    }

    function validatePath(path, method, auth) {
        if (typeof path !== "string" || !path.startsWith("/api/") ||
            /[\s\\#\u0000-\u001f\u007f]/.test(path)) {
            throw new Error("Only same-origin API requests are permitted.");
        }
        const rawPath = path.split("?", 1)[0];
        let decoded;
        try { decoded = decodeURIComponent(rawPath); }
        catch { throw new Error("Invalid API path."); }
        if (decoded.includes("//") || /[\\%?#\u0000-\u0020\u007f]/.test(decoded) ||
            decoded.split("/").some(part => part === "." || part === "..")) {
            throw new Error("Invalid API path.");
        }
        const parsed = new URL(path, "https://onlyrooms.invalid");
        if (parsed.origin !== "https://onlyrooms.invalid" || parsed.pathname !== rawPath) {
            throw new Error("Only same-origin API requests are permitted.");
        }
        if (auth) {
            if (!(decoded === "/api/users/me" || decoded === "/api/tenant/customer" ||
                decoded.startsWith("/api/tenant/customer/"))) {
                throw new Error("This API does not accept the customer session.");
            }
        } else if (!((PUBLIC_POSTS.has(decoded) && method === "POST") ||
            (/^\/api\/properties\/public\/[A-Za-z0-9_-]{1,100}$/.test(decoded) && method === "GET"))) {
            throw new Error("This public API request is not permitted.");
        }
        return path;
    }

    function validStoredSession(value, now) {
        return value && typeof value === "object" &&
            typeof value.accessToken === "string" && value.accessToken.length > 0 &&
            value.accessToken.length <= 16384 && !/[\s\u0000-\u001f\u007f]/.test(value.accessToken) &&
            Number.isFinite(value.expiresAt) && value.expiresAt > now;
    }

    function createClient(options = {}) {
        const fetcher = options.fetch || (env.fetch && env.fetch.bind(env));
        if (typeof fetcher !== "function") throw new Error("Fetch is not available.");
        const now = options.now || (() => Date.now());
        const schedule = options.setTimeout || env.setTimeout.bind(env);
        const cancelTimer = options.clearTimeout || env.clearTimeout.bind(env);
        const timeoutMs = Math.min(12000, Math.max(100, Number(options.timeoutMs) || 12000));
        let storage = options.storage;
        if (storage === undefined) {
            try { storage = env.sessionStorage; } catch { storage = null; }
        }
        let current = null;
        let revision = 0;
        try {
            const saved = storage && storage.getItem(SESSION_KEY);
            if (saved) {
                const parsed = JSON.parse(saved);
                if (validStoredSession(parsed, now())) {
                    current = {accessToken: parsed.accessToken, expiresAt: parsed.expiresAt};
                } else storage.removeItem(SESSION_KEY);
            }
        } catch {
            try { storage && storage.removeItem(SESSION_KEY); } catch { /* Memory-only mode. */ }
        }

        function clearSession() {
            revision += 1;
            current = null;
            try { storage && storage.removeItem(SESSION_KEY); } catch { /* Memory-only mode. */ }
        }

        function getSession() {
            if (current && !validStoredSession(current, now())) clearSession();
            return current ? Object.freeze({...current}) : null;
        }

        function setSession(login) {
            if (!login || login.role !== "TENANT" || login.tokenType !== "Bearer" ||
                typeof login.userId !== "string" || !login.userId.trim() ||
                !Number.isFinite(login.expiresIn) || login.expiresIn <= 0) {
                throw new Error("Please use a verified customer account.");
            }
            const next = {accessToken: login.accessToken, expiresAt: now() + login.expiresIn * 1000};
            if (!validStoredSession(next, now()) || next.expiresAt > Number.MAX_SAFE_INTEGER) {
                throw new Error("The sign-in response is invalid.");
            }
            revision += 1;
            current = next;
            try { storage && storage.setItem(SESSION_KEY, JSON.stringify(next)); }
            catch { /* Restricted storage still permits this page's in-memory session. */ }
            return getSession();
        }

        function notifyUnauthorized(error) {
            try { options.onUnauthorized && options.onUnauthorized(error); } catch { /* UI callback. */ }
        }

        async function request(path, settings = {}) {
            const method = String(settings.method || "GET").toUpperCase();
            if (!["GET", "POST", "PATCH", "PUT", "DELETE", "HEAD"].includes(method)) {
                throw new Error("Unsupported HTTP method.");
            }
            const auth = settings.auth !== false;
            validatePath(path, method, auth);
            const session = auth ? getSession() : null;
            if (auth && !session) {
                const missingSession = new ApiError(401, "Please sign in to continue.");
                notifyUnauthorized(missingSession);
                throw missingSession;
            }
            const capturedRevision = revision;
            const headers = {Accept: "application/json"};
            if (session) headers.Authorization = "Bearer " + session.accessToken;
            const init = {method, headers, credentials: "omit", redirect: "error", cache: "no-store"};
            if (settings.body !== undefined) {
                if (method === "GET" || method === "HEAD") throw new Error("Read requests cannot have a body.");
                headers["Content-Type"] = "application/json";
                init.body = JSON.stringify(settings.body);
            }
            const controller = new AbortController();
            init.signal = controller.signal;
            const callerSignal = settings.signal;
            if (callerSignal && callerSignal.aborted) throw abortError();
            const onAbort = () => controller.abort();
            if (callerSignal) callerSignal.addEventListener("abort", onAbort, {once: true});
            let timedOut = false;
            const timer = schedule(() => { timedOut = true; controller.abort(); }, timeoutMs);
            try {
                const response = await fetcher(path, init);
                if (auth && capturedRevision !== revision) throw abortError("The customer session changed.");
                let payload = null;
                const type = response.headers.get("Content-Type") || "";
                if (response.status !== 204 && method !== "HEAD") {
                    if (/^application\/(?:[a-z0-9.+-]*\+)?json(?:\s*;|$)/i.test(type)) {
                        try { payload = await response.json(); }
                        catch { if (response.ok) throw new ApiError(502, "The server returned an invalid response."); }
                    } else if (response.ok) {
                        throw new ApiError(502, "The server returned an invalid response.");
                    }
                }
                if (auth && capturedRevision !== revision) throw abortError("The customer session changed.");
                if (!response.ok) {
                    const details = parseBodyError(payload, response.status);
                    // Do not reflect unexpected role hints or server error bodies in the sign-in banner.
                    if (path === "/api/auth/customer/login" && response.status >= 400 && response.status < 500) {
                        details.message = response.status === 403 && payload?.message === CUSTOMER_VERIFY_CONTACTS
                            ? CUSTOMER_VERIFY_CONTACTS : response.status === 429
                                ? "Too many requests. Please wait and try again." : CUSTOMER_LOGIN_ERROR;
                        details.fieldErrors = {};
                    }
                    if (path.startsWith("/api/auth/customer/phone/") && response.status < 500) {
                        details.message = response.status === 429 ? "Too many attempts. Wait before requesting another code."
                            : response.status === 401 ? "Invalid or expired code. Request a new code if needed."
                            : response.status === 400 ? "Check the mobile number or code and try again."
                            : "Unable to continue. Please try again.";
                        details.fieldErrors = {};
                    }
                    const seconds = Number(response.headers.get("Retry-After"));
                    const error = new ApiError(response.status, details.message, details.fieldErrors,
                        Number.isFinite(seconds) && seconds > 0 ? Math.min(seconds, 300) : 0);
                    if (response.status === 401 && auth && capturedRevision === revision) {
                        clearSession();
                        notifyUnauthorized(error);
                    }
                    throw error;
                }
                if (auth && !getSession()) {
                    const expiredSession = new ApiError(401, "Your session expired. Please sign in again.");
                    notifyUnauthorized(expiredSession);
                    throw expiredSession;
                }
                if (payload !== null && typeof payload !== "object") {
                    throw new ApiError(502, "The server returned an invalid response.");
                }
                return payload;
            } catch (error) {
                if (error instanceof ApiError) throw error;
                if (timedOut) {
                    const timeout = new ApiError(0, "The request timed out. Please try again.");
                    timeout.name = "TimeoutError";
                    throw timeout;
                }
                if (controller.signal.aborted || error.name === "AbortError") throw abortError();
                throw new ApiError(0, "Unable to reach the service. Check your connection and try again.");
            } finally {
                cancelTimer(timer);
                if (callerSignal) callerSignal.removeEventListener("abort", onAbort);
            }
        }

        return Object.freeze({getSession, setSession, clearSession, request});
    }

    function normalizeEmail(value) {
        return String(value == null ? "" : value).trim().toLowerCase();
    }

    function validatePassword(value, confirmation) {
        if (typeof value !== "string" || value.length < 8) return "Use at least 8 characters for your password.";
        if (new TextEncoder().encode(value).length > 72) return "Your password must not exceed 72 UTF-8 bytes.";
        if (confirmation !== undefined && value !== confirmation) return "The passwords do not match.";
        return null;
    }

    function requestId(value) {
        if (typeof value !== "string" || !UUID.test(value)) throw new Error("A valid request identifier is required.");
        return value.toLowerCase();
    }

    function instant(value) {
        if (typeof value !== "string" ||
            !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2}(?:\.\d{1,9})?)?(?:Z|[+-]\d{2}:\d{2})$/.test(value)) {
            throw new Error("Select a valid arrival and departure time.");
        }
        const parts = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})(?::(\d{2}))?/.exec(value);
        const year = Number(parts[1]);
        const month = Number(parts[2]);
        const day = Number(parts[3]);
        const monthDays = new Date(Date.UTC(year, month, 0)).getUTCDate();
        if (month < 1 || month > 12 || day < 1 || day > monthDays ||
            Number(parts[4]) > 23 || Number(parts[5]) > 59 || Number(parts[6] || 0) > 59) {
            throw new Error("Select a valid arrival and departure time.");
        }
        const time = Date.parse(value);
        if (!Number.isFinite(time)) throw new Error("Select a valid arrival and departure time.");
        return time;
    }

    function bookingPayload(input, nowMillis = Date.now()) {
        if (!input || !ID.test(input.propertyId || "")) throw new Error("Select a property before requesting a booking.");
        if (!["DAILY", "HOURLY"].includes(input.stayType)) throw new Error("Select a valid stay type.");
        const startsAt = instant(input.startsAt);
        const endsAt = instant(input.endsAt);
        const now = typeof nowMillis === "function" ? nowMillis() : nowMillis;
        if (!Number.isFinite(now) || startsAt < now - 60000 || startsAt > now + 365 * DAY_MS) {
            throw new Error("Select an arrival within the next year.");
        }
        if (endsAt <= startsAt) throw new Error("Departure must be after arrival.");
        const maximum = input.stayType === "HOURLY" ? DAY_MS : 31 * DAY_MS;
        if (endsAt - startsAt > maximum) throw new Error(input.stayType === "HOURLY"
            ? "Hourly requests may cover up to 24 hours." : "Daily requests may cover up to 31 days.");
        const guests = Number(input.guests);
        if (!Number.isInteger(guests) || guests < 1 || guests > 20) throw new Error("Choose between 1 and 20 guests.");
        const note = String(input.note == null ? "" : input.note).trim();
        if (note.length > 1000) throw new Error("Keep the booking note within 1,000 characters.");
        return {
            requestId: requestId(input.requestId), propertyId: input.propertyId,
            stayType: input.stayType, startsAt: new Date(startsAt).toISOString(),
            endsAt: new Date(endsAt).toISOString(), guests, note
        };
    }

    function supportPayload(input) {
        if (!input) throw new Error("Enter the support request details.");
        const subject = String(input.subject == null ? "" : input.subject).trim();
        const message = String(input.message == null ? "" : input.message).trim();
        if (subject.length < 5 || subject.length > 120) throw new Error("Use 5–120 characters for the subject.");
        if (message.length < 10 || message.length > 2000) throw new Error("Use 10–2,000 characters for your message.");
        return {requestId: requestId(input.requestId), subject, message};
    }

    function newRequestId(cryptoSource = env.crypto) {
        if (cryptoSource && typeof cryptoSource.randomUUID === "function") return cryptoSource.randomUUID();
        if (!cryptoSource || typeof cryptoSource.getRandomValues !== "function") {
            throw new Error("Secure request identifiers are unavailable. Open the site over HTTPS or localhost.");
        }
        const bytes = cryptoSource.getRandomValues(new Uint8Array(16));
        bytes[6] = (bytes[6] & 15) | 64;
        bytes[8] = (bytes[8] & 63) | 128;
        const hex = Array.from(bytes, value => value.toString(16).padStart(2, "0"));
        return hex.slice(0, 4).join("") + "-" + hex.slice(4, 6).join("") + "-" +
            hex.slice(6, 8).join("") + "-" + hex.slice(8, 10).join("") + "-" + hex.slice(10).join("");
    }

    function canonical(value) {
        if (Array.isArray(value)) return value.map(canonical);
        if (value && typeof value === "object") {
            const result = Object.create(null);
            for (const key of Object.keys(value).sort()) {
                if (key !== "requestId") result[key] = canonical(value[key]);
            }
            return result;
        }
        return value;
    }

    function createIdempotencyKeyStore(options = {}) {
        let fingerprint = null;
        let key = null;
        return Object.freeze({
            keyFor(body) {
                const next = JSON.stringify(canonical(body));
                if (next !== fingerprint || !key) {
                    key = newRequestId(options.crypto || env.crypto);
                    fingerprint = next;
                }
                return key;
            },
            clear() { fingerprint = null; key = null; }
        });
    }

    return Object.freeze({
        SESSION_KEY, CUSTOMER_LOGIN_ERROR, ApiError, createClient, normalizeEmail, validatePassword,
        bookingPayload, supportPayload, newRequestId, createIdempotencyKeyStore, parseBodyError
    });
});
