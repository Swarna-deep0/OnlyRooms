(function (root, factory) {
    "use strict";
    const api = factory();
    if (typeof module === "object" && module.exports) module.exports = api;
    else root.OnlyRoomsHostApplications = api;
})(typeof globalThis === "undefined" ? this : globalThis, function () {
    "use strict";

    const PREFIX = "/api/admin/host-applications";
    const PAGE_SIZE = 10;
    const ID = /^[A-Za-z0-9_-]{1,100}$/;

    function validatePage(value, page) {
        if (!value || !Array.isArray(value.items) || value.items.length > PAGE_SIZE ||
                value.page !== page || value.size !== PAGE_SIZE ||
                !Number.isSafeInteger(value.totalElements) || value.totalElements < 0 ||
                !Number.isSafeInteger(value.totalPages) || value.totalPages < 0) {
            throw new Error("Host applications could not be read. Please retry.");
        }
        const seen = new Set();
        for (const item of value.items) {
            if (!item || typeof item.id !== "string" || !ID.test(item.id) || seen.has(item.id) ||
                    item.status !== "PENDING" || !Number.isSafeInteger(item.revision) ||
                    item.revision < 0 || typeof item.landlordId !== "string") {
                throw new Error("Host applications could not be read. Please retry.");
            }
            seen.add(item.id);
        }
        return value;
    }

    function create(options, env = globalThis) {
        if (!options?.container || typeof options.getToken !== "function") {
            throw new TypeError("A dashboard and token provider are required.");
        }
        const {container, getToken} = options;
        const document = container.ownerDocument || env.document;
        const controllers = new Set();
        const awaitingConfirmation = new Set();
        let epoch = 0;
        let sessionToken = null;
        let started = false;
        let enabled = false;
        let reading = false;
        let writing = false;
        let dirty = false;
        let queued = null;
        let unsubscribe = null;
        let readController = null;
        let draft = null;
        let page = 0;
        let totalPages = 0;
        let panel, list, status, previous, next, pageLabel, refreshButton;
        let rendered = new Map();

        const capture = () => ({epoch, token: sessionToken});
        const current = context => started && context.epoch === epoch &&
            context.token === sessionToken && getToken() === sessionToken;
        const visible = () => started && enabled && panel?.open && !document.hidden &&
            !container.hidden && getToken() === sessionToken;
        const allowed = () => visible() && !draft && !writing;

        function node(tag, className, text) {
            const element = document.createElement(tag);
            if (className) element.className = className;
            if (text !== undefined) element.textContent = String(text);
            return element;
        }

        function button(label, handler, secondary = false) {
            const element = node("button", "or-host-button" + (secondary ? " is-secondary" : ""), label);
            element.type = "button";
            element.addEventListener("click", handler);
            return element;
        }

        function showStatus(text = "", error = false) {
            if (!status) return;
            if (status.textContent !== text) status.textContent = text;
            status.classList.toggle("is-error", error);
        }

        async function request(path, context, body, controller = new env.AbortController()) {
            controllers.add(controller);
            let timedOut = false;
            const timeout = env.setTimeout(() => { timedOut = true; controller.abort(); }, 15000);
            try {
                const headers = {Accept: "application/json", Authorization: "Bearer " + context.token};
                if (body !== undefined) headers["Content-Type"] = "application/json";
                const response = await env.fetch(PREFIX + path, {
                    method: body === undefined ? "GET" : "PATCH", headers,
                    ...(body === undefined ? {} : {body: JSON.stringify(body)}),
                    credentials: "omit", cache: "no-store", redirect: "error", signal: controller.signal
                });
                const data = await response.json().catch(() => null);
                if (!current(context)) throw Object.assign(new Error("Session changed"), {name: "AbortError"});
                // A decision can be forbidden by the target host's state
                // without invalidating this administrator's own session.
                if (response.status === 401 || (response.status === 403 && body === undefined)) {
                    stop();
                    options.onAuthExpired?.();
                    throw Object.assign(new Error("Session expired"), {name: "AbortError"});
                }
                if (!response.ok) {
                    const message = typeof data?.message === "string" ? data.message.slice(0, 500) :
                        "The request could not be completed. Please retry.";
                    throw Object.assign(new Error(message), {status: response.status});
                }
                return data;
            } catch (error) {
                if (timedOut && current(context)) throw new Error("Host applications timed out. Please retry.");
                throw error;
            } finally {
                env.clearTimeout(timeout);
                controllers.delete(controller);
            }
        }

        function navigation() {
            if (!panel) return;
            previous.disabled = reading || writing || !!draft || page <= 0;
            next.disabled = reading || writing || !!draft || page + 1 >= totalPages;
            refreshButton.disabled = reading || writing || !!draft;
            pageLabel.textContent = "Page " + (totalPages ? page + 1 : 0) + " of " + totalPages;
            for (const [id, entry] of rendered) {
                for (const control of entry.card.querySelectorAll("button")) {
                    control.disabled = writing || !!draft || awaitingConfirmation.has(id);
                }
            }
            if (draft) {
                draft.submit.disabled = writing || draft.stale;
                draft.cancel.disabled = writing;
                draft.input.disabled = writing || draft.stale;
            }
        }

        function mount() {
            if (panel) return;
            panel = node("details", "or-host-review");
            panel.open = true;
            panel.appendChild(node("summary", "", "Host applications"));
            panel.appendChild(node("p", "or-host-caption", "Demo review"));
            status = node("p", "or-host-status");
            status.setAttribute("role", "status");
            status.setAttribute("aria-live", "polite");
            list = node("div", "or-host-list");
            const controls = node("div", "or-host-navigation");
            previous = button("Previous", () => changePage(-1), true);
            next = button("Next", () => changePage(1), true);
            pageLabel = node("span");
            refreshButton = button("Refresh applications", () => {
                if (!started || !enabled) void start();
                else requestRefresh();
            }, true);
            controls.appendChild(previous);
            controls.appendChild(pageLabel);
            controls.appendChild(next);
            controls.appendChild(refreshButton);
            panel.appendChild(status);
            panel.appendChild(list);
            panel.appendChild(controls);
            container.appendChild(panel);
            panel.addEventListener("toggle", () => { if (panel.open) requestRefresh(); });
            navigation();
        }

        function field(grid, label, value) {
            grid.appendChild(node("dt", "", label));
            grid.appendChild(node("dd", "", value || "—"));
        }

        function card(item) {
            const element = node("article", "or-host-card");
            element.appendChild(node("h3", "", item.fullName || "Host"));
            const grid = node("dl", "or-host-fields");
            field(grid, "Owner ID", item.landlordId);
            field(grid, "Host type", String(item.landlordType || "").replaceAll("_", " "));
            field(grid, "Address", [item.address, item.city, item.state, item.postalCode].filter(Boolean).join(", "));
            const date = new Date(item.submittedAt);
            field(grid, "Submitted", Number.isFinite(date.getTime()) ? date.toLocaleString() : "—");
            element.appendChild(grid);
            const actions = node("div", "or-host-actions");
            actions.appendChild(button("Approve host", () => { void decide(item, "approve"); }));
            actions.appendChild(button("Reject", () => openRejection(element, item), true));
            element.appendChild(actions);
            return element;
        }

        function render(items) {
            const nextRendered = new Map();
            for (const item of items) {
                const fingerprint = JSON.stringify(item);
                const old = rendered.get(item.id);
                const entry = old?.fingerprint === fingerprint ? old : {fingerprint, card: card(item)};
                nextRendered.set(item.id, entry);
            }
            for (const [id, entry] of rendered) {
                if (nextRendered.get(id) !== entry) entry.card.remove();
            }
            let index = 0;
            for (const entry of nextRendered.values()) {
                if (list.children[index] !== entry.card) list.insertBefore(entry.card, list.children[index] || null);
                index++;
            }
            rendered = nextRendered;
        }

        async function read() {
            if (!allowed() || reading) return;
            const context = capture();
            const requestedPage = page;
            const controller = new env.AbortController();
            readController = controller;
            reading = true;
            dirty = false;
            navigation();
            try {
                const result = validatePage(await request("?page=" + requestedPage + "&size=" + PAGE_SIZE,
                    context, undefined, controller), requestedPage);
                if (!current(context) || controller.signal.aborted || requestedPage !== page || draft || writing) return;
                totalPages = result.totalPages;
                if (page > 0 && page >= totalPages) {
                    page = Math.max(0, totalPages - 1);
                    dirty = true;
                    return;
                }
                awaitingConfirmation.clear();
                render(result.items);
                showStatus(result.totalElements ? result.totalElements + " pending" : "No pending host applications.");
            } catch (error) {
                if (current(context) && error.name !== "AbortError") showStatus(error.message, true);
            } finally {
                if (current(context)) {
                    reading = false;
                    readController = null;
                    navigation();
                    if (dirty) requestRefresh();
                }
            }
        }

        function requestRefresh() {
            dirty = true;
            if (!allowed() || reading || queued !== null) return;
            const context = capture();
            queued = env.setTimeout(() => {
                queued = null;
                if (current(context)) void read();
            }, 100);
        }

        function changePage(step) {
            if (!allowed() || reading || page + step < 0 || page + step >= totalPages) return;
            page += step;
            requestRefresh();
        }

        function openRejection(element, item) {
            if (!allowed() || awaitingConfirmation.has(item.id)) return;
            readController?.abort();
            const form = node("form", "or-host-rejection");
            const label = node("label", "", "Reason");
            const input = node("textarea");
            input.required = true;
            input.minLength = 5;
            input.maxLength = 500;
            input.rows = 3;
            label.appendChild(input);
            const submit = node("button", "or-host-button", "Confirm rejection");
            submit.type = "submit";
            const cancel = button("Cancel", () => {
                if (writing) return;
                draft = null;
                form.remove();
                navigation();
                requestRefresh();
            }, true);
            const controls = node("div", "or-host-actions");
            controls.appendChild(submit);
            controls.appendChild(cancel);
            form.appendChild(label);
            form.appendChild(controls);
            element.appendChild(form);
            draft = {form, input, submit, cancel, stale: false};
            form.addEventListener("submit", event => {
                event.preventDefault();
                const reason = input.value.trim();
                if (reason.length < 5 || reason.length > 500) {
                    showStatus("Enter a reason between 5 and 500 characters.", true);
                    return;
                }
                void decide(item, "reject", reason);
            });
            navigation();
            input.focus();
        }

        async function decide(item, action, reason) {
            if (!visible() || writing || awaitingConfirmation.has(item.id) ||
                    (action === "approve" && draft) || draft?.stale) return;
            const context = capture();
            writing = true;
            readController?.abort();
            navigation();
            showStatus("Saving review…");
            try {
                const result = await request("/" + encodeURIComponent(item.id) + "/" + action,
                    context, {expectedRevision: item.revision, ...(reason === undefined ? {} : {reason})});
                if (!current(context)) return;
                const expectedStatus = action === "approve" ? "APPROVED" : "REJECTED";
                if (result?.id !== item.id || result.status !== expectedStatus ||
                        !Number.isSafeInteger(result.revision) || result.revision <= item.revision) {
                    throw new Error("Review confirmation is unavailable. Refresh before trying again.");
                }
                draft?.form.remove();
                draft = null;
                rendered.get(item.id)?.card.remove();
                rendered.delete(item.id);
                showStatus(action === "approve" ? "Host approved." : "Host application rejected.");
                // Audit refresh is secondary to the confirmed review. Observe
                // an async callback too, without turning a saved decision into
                // an apparent write failure or an unhandled rejection.
                try {
                    Promise.resolve(options.onReviewed?.()).catch(() => {
                        if (current(context)) showStatus("Host review saved. Related records could not be refreshed.", true);
                    });
                } catch (_) { /* saved review remains confirmed */ }
            } catch (error) {
                if (current(context) && error.name !== "AbortError") {
                    showStatus(error.message, true);
                    // A changed or unconfirmed application must be read again
                    // before either decision can be sent, including approval.
                    if (error.status === 409 || error.status === 404 ||
                            !error.status || error.status >= 500) {
                        awaitingConfirmation.add(item.id);
                        if (draft) draft.stale = true;
                    }
                }
            } finally {
                if (current(context)) {
                    writing = false;
                    navigation();
                    requestRefresh();
                }
            }
        }

        async function start() {
            const nextToken = getToken();
            if (!nextToken) return;
            if (started && nextToken === sessionToken) { requestRefresh(); return; }
            stop();
            started = true;
            sessionToken = nextToken;
            const context = capture();
            try {
                const capability = await request("/capabilities", context);
                if (!current(context) || capability?.enabled !== true) return;
                enabled = true;
                mount();
                panel.hidden = false;
                if (typeof env.OnlyRoomsDiscoveryRefresh?.subscribe === "function") {
                    unsubscribe = env.OnlyRoomsDiscoveryRefresh.subscribe(() => {
                        requestRefresh();
                    }, {isAllowed: () => visible(), minIntervalMs: 1000});
                }
                requestRefresh();
            } catch (error) {
                if (current(context) && error.name !== "AbortError") {
                    mount();
                    panel.hidden = false;
                    showStatus(error.message, true);
                    // An explicit refresh retries capabilities instead of opening an invalid queue.
                    started = false;
                }
            }
        }

        function stop() {
            epoch++;
            started = false;
            enabled = false;
            sessionToken = null;
            unsubscribe?.();
            unsubscribe = null;
            if (queued !== null) env.clearTimeout(queued);
            queued = null;
            for (const controller of controllers) controller.abort();
            controllers.clear();
            reading = false;
            writing = false;
            readController = null;
            dirty = false;
            draft = null;
            page = 0;
            totalPages = 0;
            rendered.clear();
            awaitingConfirmation.clear();
            if (list) list.replaceChildren();
            if (panel) panel.hidden = true;
        }

        return Object.freeze({start, stop, refresh: requestRefresh});
    }

    return Object.freeze({create, validatePage});
});
