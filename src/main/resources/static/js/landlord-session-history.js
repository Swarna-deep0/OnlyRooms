(function (root) {
    "use strict";

    const PAGE_SIZE = 10;
    const REVALIDATE_MS = 15000;
    const ist = new Intl.DateTimeFormat("en-GB", {
        timeZone: "Asia/Kolkata", day: "2-digit", month: "2-digit",
        year: "numeric", hour: "2-digit", minute: "2-digit", second: "2-digit",
        fractionalSecondDigits: 3, hourCycle: "h23"
    });

    function timestamp(value) {
        // The server persists Instant. Never infer a timezone for a local date
        // string, or substitute the browser's current time for missing data.
        if (typeof value !== "string" || !/(?:Z|[+-]\d{2}:\d{2})$/i.test(value)) {
            return null;
        }
        const date = new Date(value);
        if (!Number.isFinite(date.getTime())) return null;
        return {text: ist.format(date), iso: date.toISOString()};
    }

    function create({container, notice, api, eligible, canRead, now = Date.now}) {
        const doc = container.ownerDocument;
        const rows = new Map();
        let order = [];
        let active = null;
        let available = false;
        let sequence = 0;
        let flight = null;
        let queued = false;

        function node(tag, className, text) {
            const element = doc.createElement(tag);
            if (className) element.className = className;
            if (text !== undefined) element.textContent = text;
            return element;
        }

        function text(element, value) {
            if (element.textContent !== value) element.textContent = value;
        }

        function button(label, action, className = "secondary") {
            const element = node("button", className, label);
            element.type = "button";
            element.addEventListener("click", action);
            return element;
        }

        function fingerprint(property) {
            return JSON.stringify([
                property.liveSession, property.liveSessionUpdatedAt,
                property.liveSessionStartedAt, property.liveSessionEndedAt
            ]);
        }

        function makeRow(property) {
            const id = property.id;
            const row = node("section", "property-history-row");
            const summary = button("", () => toggle(id), "property-history-summary");
            const name = node("span", "property-history-name");
            const state = node("span", "property-history-state");
            const chevron = node("span", "property-history-chevron");
            chevron.setAttribute("aria-hidden", "true");
            summary.append(name, state, chevron);
            const content = node("div", "property-history-content");
            content.id = "property-history-content-" + (++sequence);
            summary.setAttribute("aria-controls", content.id);
            summary.setAttribute("aria-expanded", "false");
            content.hidden = true;

            const status = node("p", "property-history-status muted");
            status.setAttribute("role", "status");
            const retry = button("Retry", () => {
                if (active?.id === id) void refresh(true);
            });
            retry.hidden = true;
            const feedback = node("div", "property-history-feedback");
            feedback.append(status, retry);
            const table = node("table", "property-history-table");
            table.setAttribute("aria-label", "Property session activity");
            const thead = node("thead");
            const headings = node("tr");
            for (const label of ["Activity", "Date & time (IST)"]) {
                const th = node("th", "", label);
                th.setAttribute("scope", "col");
                headings.append(th);
            }
            thead.append(headings);
            const tbody = node("tbody");
            table.append(thead, tbody);
            table.hidden = true;

            const previous = button("Previous", () => movePage(id, -1));
            const next = button("Next", () => movePage(id, 1));
            const pageLabel = node("span", "muted");
            const pagination = node("div", "property-history-pagination");
            pagination.append(previous, pageLabel, next);
            pagination.hidden = true;
            content.append(feedback, table, pagination);
            row.append(summary, content);
            return {row, summary, name, state, content, status, retry,
                table, tbody, previous, next, pageLabel, pagination,
                fingerprint: fingerprint(property), property};
        }

        function clearBody(row) {
            row.tbody.replaceChildren();
            row.table.hidden = true;
            row.pagination.hidden = true;
            row.retry.hidden = true;
            text(row.status, "");
            row.status.className = "property-history-status muted";
        }

        function close() {
            if (!active) return;
            const row = rows.get(active.id);
            if (row) {
                row.summary.setAttribute("aria-expanded", "false");
                row.content.hidden = true;
                clearBody(row);
            }
            active = null;
            queued = false;
        }

        function feedback(row, value, error = false) {
            text(row.status, value);
            row.status.className = "property-history-status " + (error ? "history-error" : "muted");
            row.retry.hidden = !error;
        }

        function updatePagination(row, view, waiting) {
            row.pagination.hidden = view.totalPages <= 1;
            row.previous.disabled = waiting || view.page <= 0;
            row.next.disabled = waiting || view.page + 1 >= view.totalPages;
            text(row.pageLabel, "Page " + (view.page + 1) + " of " + view.totalPages);
        }

        function invalidate(id) {
            if (active?.id !== id) return;
            const row = rows.get(id);
            active.version++;
            active.lastAttempt = null;
            // An inserted event shifts offset pagination. Return to the latest
            // page on a confirmed/maybe-committed transition, not to a shifted page.
            if (active.page !== 0) {
                active.page = 0;
                active.totalPages = 0;
                active.signature = null;
                clearBody(row);
            }
            feedback(row, row.table.hidden ? "Loading history…" : "Updating history…");
            updatePagination(row, active, true);
        }

        function sync(properties, enabled, capabilityKnown = true) {
            available = enabled === true;
            const verified = properties.filter(property =>
                typeof property?.id === "string" && property.id && eligible(property));
            const next = new Map(verified.map(property => [property.id, property]));
            if (active && (!available || !next.has(active.id))) close();

            for (const id of rows.keys()) {
                if (!next.has(id)) rows.delete(id);
            }
            for (const [id, property] of next) {
                let row = rows.get(id);
                if (!row) {
                    row = makeRow(property);
                    rows.set(id, row);
                }
                row.property = property;
                const label = property.propertyName || "Property";
                text(row.name, label);
                row.table.setAttribute("aria-label", "Session activity for " + label);
                const state = available && typeof property.liveSession === "boolean"
                    ? (property.liveSession ? "ON" : "OFF") : "Unavailable";
                text(row.state, state + (property.adminSuspended ? " · Suspended" : ""));
                row.state.className = "property-history-state " +
                    (state === "ON" ? "history-on" : state === "OFF" ? "history-off" : "history-unknown");
                row.summary.disabled = !available;
                const key = fingerprint(property);
                if (row.fingerprint !== key) {
                    row.fingerprint = key;
                    invalidate(id);
                }
            }
            const nextOrder = [...next.keys()];
            if (nextOrder.length !== order.length || nextOrder.some((id, i) => id !== order[i])) {
                container.replaceChildren(...nextOrder.map(id => rows.get(id).row));
                order = nextOrder;
            }
            text(notice, !nextOrder.length ? "No verified properties yet."
                : !available ? (capabilityKnown ? "Session history is not available." : "Unable to confirm session history availability.")
                : nextOrder.length + (nextOrder.length === 1 ? " verified property. " : " verified properties. ") +
                    "Select a property to view its recorded activity.");
        }

        function toggle(id) {
            if (!available || !rows.has(id)) return;
            if (active?.id === id) { close(); return; }
            close();
            active = {id, page: 0, totalPages: 0, version: 0, lastAttempt: null, signature: null};
            const row = rows.get(id);
            row.summary.setAttribute("aria-expanded", "true");
            row.content.hidden = false;
            feedback(row, "Loading history…");
            void refresh(true);
        }

        function movePage(id, delta) {
            if (active?.id !== id || !available) return;
            const page = active.page + delta;
            if (page < 0 || page >= active.totalPages) return;
            active.page = page;
            active.version++;
            active.lastAttempt = null;
            active.signature = null;
            const row = rows.get(id);
            clearBody(row);
            feedback(row, "Loading history…");
            updatePagination(row, active, true);
            void refresh(true);
        }

        function renderEvents(row, view, data) {
            const signature = JSON.stringify(data.items.map(event => [
                event.operationId, event.transitionRevision, event.newState, event.occurredAt
            ]));
            // Retain server revision ordering, including events with equal timestamps.
            if (view.signature !== signature) {
                const entries = data.items.map(event => {
                    const tr = node("tr");
                    const activity = node("td");
                    activity.append(node("span", "property-history-event " +
                        (event.newState ? "history-on" : "history-off"),
                        event.newState ? "Turned ON" : "Turned OFF"));
                    const when = node("td");
                    const parsed = timestamp(event.occurredAt);
                    if (parsed) {
                        const time = node("time", "", parsed.text);
                        time.setAttribute("datetime", parsed.iso);
                        time.title = parsed.iso + " (UTC)";
                        when.append(time);
                    } else {
                        when.textContent = "Not recorded";
                    }
                    tr.append(activity, when);
                    return tr;
                });
                row.tbody.replaceChildren(...entries);
                view.signature = signature;
            }
            row.table.hidden = data.items.length === 0;
            const expected = timestamp(row.property.liveSessionUpdatedAt);
            const latest = data.items[0];
            const recorded = timestamp(latest?.occurredAt);
            // The transition is committed before its append-only history event
            // is exported. A confirmed property state can therefore be newer
            // than its recorded history. Do not invent an event or timestamp.
            const awaitingEvent = view.page === 0 && expected && (
                !recorded || expected.iso > recorded.iso ||
                (expected.iso === recorded.iso && typeof row.property.liveSession === "boolean" &&
                    latest.newState !== row.property.liveSession));
            feedback(row, awaitingEvent ? "Latest session change is not in the recorded history yet."
                : data.items.length ? "" : "No recorded activity yet.");
            view.totalPages = data.totalPages;
            updatePagination(row, view, false);
        }

        async function refresh(force = false) {
            if (!available || !active || !canRead()) return;
            const view = active;
            const version = view.version;
            if (flight) {
                // Only one history request at a time; a changed row/page or
                // invalidation supersedes its result and queues the latest intent.
                if (flight.view !== view || flight.version !== version) queued = true;
                return;
            }
            if (!force && view.lastAttempt !== null && now() - view.lastAttempt < REVALIDATE_MS) return;
            view.lastAttempt = now();
            const row = rows.get(view.id);
            const page = view.page;
            const request = {view, version};
            flight = request;
            row.retry.disabled = true;
            row.content.setAttribute("aria-busy", "true");
            updatePagination(row, view, true);
            if (row.table.hidden) feedback(row, "Loading history…");
            const stillCurrent = () => active === view && view.version === version && available;
            try {
                const data = await api("/api/properties/" + encodeURIComponent(view.id) +
                    "/session-history?page=" + page + "&size=" + PAGE_SIZE);
                if (!stillCurrent()) return;
                if (data?.page !== page || data.size !== PAGE_SIZE || !Number.isSafeInteger(data.totalPages) || data.totalPages < 0 ||
                    !Array.isArray(data.items) || data.items.length > PAGE_SIZE ||
                    data.items.some(event => event?.propertyId !== view.id || typeof event.newState !== "boolean")) {
                    throw new Error("Invalid history response");
                }
                if (page > 0 && page >= data.totalPages) {
                    view.page = Math.max(0, data.totalPages - 1);
                    view.version++;
                    view.lastAttempt = null;
                    view.totalPages = data.totalPages;
                    view.signature = null;
                    clearBody(row);
                    queued = true;
                    return;
                }
                renderEvents(row, view, data);
            } catch (error) {
                if (!stillCurrent()) return;
                // Never retain data after an explicit denial, or expose raw API errors.
                if (error?.status === 401 || error?.status === 403 || error?.status === 404) {
                    clearBody(row);
                    view.signature = null;
                    view.totalPages = 0;
                }
                feedback(row, row.table.hidden ? "Unable to load history. Please retry."
                    : "Unable to refresh history. Showing last confirmed records.", true);
                updatePagination(row, view, true);
            } finally {
                if (flight === request) flight = null;
                row.retry.disabled = false;
                row.content.setAttribute("aria-busy", "false");
                if (queued) {
                    queued = false;
                    void refresh();
                }
            }
        }

        function reset() {
            close();
            available = false;
            rows.clear();
            order = [];
            container.replaceChildren();
            text(notice, "Loading properties…");
        }

        return Object.freeze({sync, refresh, invalidate, reset});
    }

    const exported = Object.freeze({create, timestamp});
    if (typeof module === "object" && module.exports) module.exports = exported;
    else root.OnlyRoomsPropertyHistory = exported;
})(typeof window !== "undefined" ? window : globalThis);
