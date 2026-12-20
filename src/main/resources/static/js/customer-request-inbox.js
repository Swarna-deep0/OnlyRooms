(function (root, factory) {
    "use strict";
    const api = factory(root);
    if (typeof module === "object" && module.exports) module.exports = api;
    else root.OnlyRoomsRequestInbox = api;
})(typeof globalThis !== "undefined" ? globalThis : this, function (root) {
    "use strict";

    const PAGE_SIZE = 10;
    const POLL_MS = 20000;
    const ID = /^[A-Za-z0-9_-]{1,100}$/;

    function validatePage(data, page, kind) {
        if (!data || !Array.isArray(data.items) || data.items.length > PAGE_SIZE ||
                data.page !== page || data.size !== PAGE_SIZE ||
                !Number.isSafeInteger(data.totalPages) || data.totalPages < 0 ||
                !Number.isSafeInteger(data.totalElements) || data.totalElements < 0) {
            throw new Error("The requests response is invalid. Please retry.");
        }
        const seen = new Set();
        for (const item of data.items) {
            if (!item || typeof item.id !== "string" || !ID.test(item.id) || seen.has(item.id) ||
                    !Number.isSafeInteger(item.revision) || item.revision < 0 ||
                    !(kind === "support" ? ["OPEN", "RESOLVED"] :
                        ["REQUESTED", "CANCELLED"]).includes(item.status)) {
                throw new Error("The requests response is invalid. Please retry.");
            }
            seen.add(item.id);
        }
        return data;
    }

    function create(options, env = root) {
        if (!options || !options.container || typeof options.getToken !== "function" ||
                !["ADMIN", "LANDLORD"].includes(options.role)) {
            throw new Error("A dashboard, token provider and supported role are required.");
        }
        const {container, getToken, role} = options;
        const document = container.ownerDocument || env.document;
        const prefix = role === "ADMIN" ? "/api/admin/customer-requests" :
            "/api/landlord/customer-requests";
        const controllers = new Set();
        let started = false;
        let epoch = 0;
        let sessionToken = null;
        let panel = null;
        let list = null;
        let status = null;
        let heading = null;
        let refreshButton = null;
        let previous = null;
        let next = null;
        let pageLabel = null;
        let bookingTab = null;
        let supportTab = null;
        let channel = null;
        let pollTimer = null;
        let queueTimer = null;
        let dirty = false;
        let reading = false;
        let readController = null;
        let writing = false;
        let blocked = false;
        let draft = null;
        let kind = "bookings";
        let page = 0;
        let totalPages = 0;
        let fingerprint = null;
        let lastReadAt = -Infinity;

        const now = () => env.performance?.now?.() ?? Date.now();
        const active = captured => started && captured.epoch === epoch &&
            captured.token === sessionToken && getToken() === sessionToken;
        const capture = () => ({epoch, token: sessionToken});
        const visible = () => started && panel?.open && !document.hidden &&
            getToken() === sessionToken && !container.hidden && container.isConnected !== false;
        const allowed = () => visible() && !draft && !writing && !blocked;

        function element(tag, className, value) {
            const node = document.createElement(tag);
            if (className) node.className = className;
            if (value !== undefined) node.textContent = String(value);
            return node;
        }

        function button(label, callback, className = "or-inbox-button") {
            const node = element("button", className, label);
            node.type = "button";
            node.addEventListener("click", callback);
            return node;
        }

        function setStatus(message, error = false) {
            if (!status) return;
            if (status.textContent !== message) status.textContent = message;
            status.classList.toggle("or-inbox-error", error);
        }

        function date(value) {
            if (typeof value !== "string" || !value) return "—";
            const parsed = new Date(value);
            return Number.isFinite(parsed.getTime()) ? parsed.toLocaleString(undefined,
                {dateStyle: "medium", timeStyle: "short"}) : "—";
        }

        function syncNavigation() {
            if (!panel) return;
            const editing = Boolean(draft || writing);
            previous.disabled = editing || page <= 0;
            next.disabled = editing || page + 1 >= totalPages;
            refreshButton.disabled = editing;
            if (bookingTab) {
                bookingTab.disabled = editing;
                supportTab.disabled = editing;
                bookingTab.setAttribute("aria-pressed", String(kind === "bookings"));
                supportTab.setAttribute("aria-pressed", String(kind === "support"));
            }
            pageLabel.textContent = "Page " + (totalPages ? page + 1 : 0) + " of " + totalPages;
        }

        function clearTimer(name) {
            if (name === "poll" && pollTimer !== null) {
                env.clearTimeout(pollTimer);
                pollTimer = null;
            }
            if (name === "queue" && queueTimer !== null) {
                env.clearTimeout(queueTimer);
                queueTimer = null;
            }
        }

        function schedulePoll() {
            clearTimer("poll");
            if (!allowed()) return;
            pollTimer = env.setTimeout(() => {
                pollTimer = null;
                requestRefresh();
            }, POLL_MS);
        }

        function requestRefresh() {
            if (!started) return;
            if (getToken() !== sessionToken) {
                stop();
                return;
            }
            dirty = true;
            if (!allowed() || reading || queueTimer !== null) return;
            const captured = capture();
            queueTimer = env.setTimeout(() => {
                queueTimer = null;
                if (active(captured)) void read();
            }, Math.max(100, 500 - (now() - lastReadAt)));
        }

        function hideOrShow() {
            if (!visible()) {
                clearTimer("poll");
                clearTimer("queue");
                dirty = true;
                if (readController) readController.abort();
                return;
            }
            requestRefresh();
        }

        async function request(suffix, settings = {}) {
            const captured = capture();
            if (!active(captured)) throw Object.assign(new Error("Session changed."), {name: "AbortError"});
            const controller = settings.controller || new env.AbortController();
            controllers.add(controller);
            let timedOut = false;
            const timeout = env.setTimeout(() => {
                timedOut = true;
                controller.abort();
            }, 12000);
            try {
                const headers = {Accept: "application/json", Authorization: "Bearer " + captured.token};
                const init = {method: settings.body === undefined ? "GET" : "PATCH",
                    headers, credentials: "omit", redirect: "error", cache: "no-store",
                    signal: controller.signal};
                if (settings.body !== undefined) {
                    headers["Content-Type"] = "application/json";
                    init.body = JSON.stringify(settings.body);
                }
                const response = await env.fetch(prefix + suffix, init);
                if (!active(captured)) throw Object.assign(new Error("Session changed."), {name: "AbortError"});
                let data = null;
                try { data = await response.json(); } catch { /* Error bodies may be empty. */ }
                if (!active(captured)) throw Object.assign(new Error("Session changed."), {name: "AbortError"});
                if (!response.ok) {
                    const fallback = response.status === 401 ? "Please sign in again." :
                        response.status === 403 ? "These requests are not available to this account." :
                        response.status === 409 ? "The request changed. Refresh before replying." :
                        response.status === 429 ? "Please wait before trying again." :
                        "Unable to load customer requests. Please retry.";
                    const message = response.status < 500 && typeof data?.message === "string"
                        ? data.message.replace(/[\u0000-\u001f]/g, " ").slice(0, 300) : fallback;
                    throw Object.assign(new Error(message || fallback), {status: response.status});
                }
                if (!data || typeof data !== "object") throw new Error("The requests response is invalid. Please retry.");
                return data;
            } catch (error) {
                if (timedOut) throw new Error("The request timed out. Please retry.");
                throw error;
            } finally {
                env.clearTimeout(timeout);
                controllers.delete(controller);
            }
        }

        function authExpired(error, captured) {
            if (error.status !== 401 || !active(captured)) return false;
            stop();
            if (typeof options.onAuthExpired === "function") options.onAuthExpired();
            return true;
        }

        async function read() {
            if (reading || !dirty || !allowed()) return;
            const captured = capture();
            const wantedKind = kind;
            const wantedPage = page;
            dirty = false;
            reading = true;
            lastReadAt = now();
            clearTimer("poll");
            const controller = new env.AbortController();
            readController = controller;
            if (fingerprint === null) setStatus("Loading requests…");
            try {
                const resource = wantedKind === "support" ? "support-requests" : "booking-requests";
                const data = validatePage(await request("/" + resource + "?page=" + wantedPage +
                    "&size=" + PAGE_SIZE, {controller}), wantedPage, wantedKind);
                if (!active(captured) || kind !== wantedKind || page !== wantedPage) return;
                if (!allowed()) {
                    dirty = true;
                    return;
                }
                totalPages = data.totalPages;
                if (page > 0 && page >= totalPages) {
                    page = Math.max(0, totalPages - 1);
                    dirty = true;
                    return;
                }
                const nextFingerprint = JSON.stringify({kind, data});
                if (nextFingerprint !== fingerprint) {
                    const nodes = data.items.map(item => kind === "support" ? supportCard(item) : bookingCard(item));
                    if (!nodes.length) nodes.push(element("p", "or-inbox-empty",
                        kind === "support" ? "No support requests." : "No booking requests."));
                    list.replaceChildren(...nodes);
                    fingerprint = nextFingerprint;
                }
                setStatus("");
                syncNavigation();
            } catch (error) {
                if (authExpired(error, captured) || !active(captured)) return;
                if (kind !== wantedKind || page !== wantedPage || error.name === "AbortError") return;
                if (error.status === 403) {
                    blocked = true;
                    list.replaceChildren();
                    fingerprint = null;
                }
                setStatus(error.message || "Unable to refresh requests. Please retry.", true);
            } finally {
                if (active(captured)) {
                    reading = false;
                    if (readController === controller) readController = null;
                    if (dirty && allowed()) requestRefresh();
                    else schedulePoll();
                }
            }
        }

        function field(grid, label, value) {
            grid.appendChild(element("dt", "", label));
            grid.appendChild(element("dd", "", value ?? "—"));
        }

        function bookingCard(item) {
            const card = element("article", "or-inbox-card");
            const top = element("div", "or-inbox-card-heading");
            top.appendChild(element("h4", "", item.propertyName || "Property"));
            top.appendChild(element("span", "or-inbox-badge " +
                (item.status === "CANCELLED" ? "or-inbox-muted" : ""),
                item.status === "CANCELLED" ? "Cancelled" : "Requested"));
            const grid = element("dl", "or-inbox-fields");
            field(grid, "Customer", item.requesterName || "Customer");
            field(grid, "Stay", item.stayType === "HOURLY" ? "Hourly" : "Daily");
            field(grid, "From", date(item.startsAt));
            field(grid, "Until", date(item.endsAt));
            field(grid, "Guests", item.guests);
            card.appendChild(top);
            card.appendChild(grid);
            if (item.note) card.appendChild(element("p", "or-inbox-note", item.note));
            card.appendChild(element("p", "or-inbox-meta", "Requested " + date(item.createdAt)));
            return card;
        }

        function supportCard(item) {
            const card = element("article", "or-inbox-card");
            const top = element("div", "or-inbox-card-heading");
            top.appendChild(element("h4", "", item.subject || "Support request"));
            top.appendChild(element("span", "or-inbox-badge", item.status === "RESOLVED" ? "Resolved" : "Open"));
            card.appendChild(top);
            card.appendChild(element("p", "or-inbox-meta", (item.requesterName || "Customer") +
                " · " + date(item.createdAt)));
            card.appendChild(element("p", "or-inbox-note", item.message || ""));
            if (Array.isArray(item.replies) && item.replies.length) {
                const history = element("details", "or-inbox-replies");
                history.appendChild(element("summary", "", "Reply history (" + item.replies.length + ")"));
                for (const reply of item.replies) {
                    const entry = element("div", "or-inbox-reply-entry");
                    entry.appendChild(element("p", "or-inbox-note", reply.message || ""));
                    entry.appendChild(element("p", "or-inbox-meta", date(reply.occurredAt)));
                    history.appendChild(entry);
                }
                card.appendChild(history);
            }
            const replyButton = button("Reply", () => openReply(card, item, replyButton));
            card.appendChild(replyButton);
            return card;
        }

        function openReply(card, item, replyButton) {
            if (role !== "ADMIN" || draft || writing || !visible()) return;
            clearTimer("poll");
            clearTimer("queue");
            if (readController) readController.abort();
            const form = element("form", "or-inbox-reply-form");
            const label = element("label", "", "Reply");
            const input = element("textarea");
            input.name = "reply";
            input.required = true;
            input.maxLength = 2000;
            input.rows = 4;
            label.appendChild(input);
            const statusLabel = element("label", "", "Status");
            const select = element("select");
            select.name = "status";
            for (const [value, text] of [["RESOLVED", "Resolved"], ["OPEN", "Open"]]) {
                const option = element("option", "", text);
                option.value = value;
                select.appendChild(option);
            }
            select.value = "RESOLVED";
            statusLabel.appendChild(select);
            const buttons = element("div", "or-inbox-form-actions");
            const submit = element("button", "or-inbox-button or-inbox-primary", "Send reply");
            submit.type = "submit";
            const cancel = button("Cancel", () => {
                if (writing) return;
                form.remove();
                replyButton.hidden = false;
                draft = null;
                syncNavigation();
                replyButton.focus();
                requestRefresh();
            });
            const error = element("p", "or-inbox-error");
            error.setAttribute("role", "status");
            buttons.appendChild(submit);
            buttons.appendChild(cancel);
            form.appendChild(label);
            form.appendChild(statusLabel);
            form.appendChild(buttons);
            form.appendChild(error);
            const edit = {form, item, input, select, submit, cancel, error, conflict: false};
            draft = edit;
            replyButton.hidden = true;
            card.appendChild(form);
            form.addEventListener("submit", event => {
                event.preventDefault();
                void sendReply(edit);
            });
            syncNavigation();
            input.focus();
        }

        async function sendReply(edit) {
            if (writing || draft !== edit || edit.conflict || !visible()) return;
            const reply = edit.input.value.trim();
            const newStatus = edit.select.value;
            if (!reply || reply.length > 2000 || !["OPEN", "RESOLVED"].includes(newStatus)) {
                edit.error.textContent = "Enter a reply of up to 2,000 characters and choose a status.";
                return;
            }
            const captured = capture();
            writing = true;
            edit.error.textContent = "";
            edit.submit.disabled = true;
            edit.cancel.disabled = true;
            edit.input.disabled = true;
            edit.select.disabled = true;
            edit.submit.setAttribute("aria-busy", "true");
            try {
                const result = await request("/support-requests/" + encodeURIComponent(edit.item.id), {
                    body: {expectedRevision: edit.item.revision, status: newStatus, reply}
                });
                if (!active(captured) || draft !== edit) return;
                if (result.id !== edit.item.id || result.revision !== edit.item.revision + 1 ||
                        result.status !== newStatus) {
                    throw new Error("The update could not be confirmed. Refresh before sending another reply.");
                }
                draft = null;
                const replacement = supportCard(result);
                const currentCard = edit.form.parentNode;
                if (currentCard?.parentNode) currentCard.replaceWith(replacement);
                fingerprint = null;
                setStatus("Reply sent.");
                try { channel?.postMessage("changed"); } catch { /* The server response is authoritative. */ }
                dirty = true;
            } catch (error) {
                if (authExpired(error, captured) || !active(captured) || draft !== edit) return;
                edit.error.textContent = error.status === 409
                    ? "This request changed. Cancel this draft to refresh and review the latest replies."
                    : error.message || "The reply could not be saved. Please retry.";
                edit.conflict = error.status === 409;
            } finally {
                if (active(captured)) {
                    writing = false;
                    if (draft === edit) {
                        edit.submit.disabled = edit.conflict;
                        edit.cancel.disabled = false;
                        edit.input.disabled = false;
                        edit.select.disabled = false;
                        edit.submit.setAttribute("aria-busy", "false");
                    }
                    syncNavigation();
                    if (!draft) requestRefresh();
                }
            }
        }

        function navigate(nextKind, nextPage) {
            if (draft || writing || nextPage < 0 || !started) return;
            if (kind === nextKind && page === nextPage) return;
            kind = nextKind;
            page = nextPage;
            totalPages = 0;
            fingerprint = null;
            heading.textContent = kind === "support" ? "Support requests" : "Booking requests";
            list.replaceChildren();
            setStatus("");
            if (readController) readController.abort();
            syncNavigation();
            requestRefresh();
        }

        function mount() {
            panel = element("details", "or-request-inbox");
            panel.appendChild(element("summary", "or-inbox-summary", "Customer requests"));
            const body = element("div", "or-inbox-body");
            if (role === "ADMIN") {
                const tabs = element("div", "or-inbox-tabs");
                bookingTab = button("Booking requests", () => navigate("bookings", 0));
                supportTab = button("Support", () => navigate("support", 0));
                tabs.appendChild(bookingTab);
                tabs.appendChild(supportTab);
                body.appendChild(tabs);
            }
            const toolbar = element("div", "or-inbox-toolbar");
            heading = element("h3", "", "Booking requests");
            refreshButton = button("Refresh", () => {
                blocked = false;
                requestRefresh();
            });
            toolbar.appendChild(heading);
            toolbar.appendChild(refreshButton);
            status = element("p", "or-inbox-status");
            status.setAttribute("role", "status");
            status.setAttribute("aria-live", "polite");
            list = element("div", "or-inbox-list");
            const navigation = element("div", "or-inbox-pagination");
            previous = button("Previous", () => navigate(kind, page - 1));
            next = button("Next", () => {
                if (page + 1 < totalPages) navigate(kind, page + 1);
            });
            pageLabel = element("span", "or-inbox-page-label");
            navigation.appendChild(previous);
            navigation.appendChild(pageLabel);
            navigation.appendChild(next);
            for (const node of [toolbar, status, list, navigation]) body.appendChild(node);
            panel.appendChild(body);
            panel.addEventListener("toggle", hideOrShow);
            container.appendChild(panel);
            syncNavigation();
        }

        function start() {
            const token = getToken();
            if (typeof token !== "string" || !token || token.length > 16384 || /\s/.test(token)) {
                if (started) stop();
                return false;
            }
            if (started && token === sessionToken) {
                if (panel && !container.contains(panel)) container.appendChild(panel);
                return true;
            }
            stop();
            started = true;
            sessionToken = token;
            kind = "bookings";
            page = 0;
            totalPages = 0;
            fingerprint = null;
            blocked = false;
            mount();
            document.addEventListener("visibilitychange", hideOrShow);
            try {
                if (typeof env.BroadcastChannel === "function") {
                    channel = new env.BroadcastChannel("onlyrooms-customer-requests");
                    channel.addEventListener("message", event => {
                        if (event.data === "changed") requestRefresh();
                    });
                }
            } catch { channel = null; }
            return true;
        }

        function stop() {
            epoch += 1;
            started = false;
            sessionToken = null;
            clearTimer("poll");
            clearTimer("queue");
            for (const controller of controllers) controller.abort();
            controllers.clear();
            if (readController) readController.abort();
            readController = null;
            reading = false;
            writing = false;
            dirty = false;
            draft = null;
            lastReadAt = -Infinity;
            if (channel) channel.close();
            channel = null;
            document.removeEventListener("visibilitychange", hideOrShow);
            if (panel) panel.remove();
            panel = null;
            list = null;
            status = null;
            bookingTab = null;
            supportTab = null;
        }

        return Object.freeze({start, stop});
    }

    return Object.freeze({create, validatePage});
});
