(function (root, factory) {
    "use strict";
    const api = factory();
    if (typeof module === "object" && module.exports) module.exports = api;
    else root.OnlyRoomsLandlordRequests = api;
})(typeof globalThis === "object" ? globalThis : this, function () {
    "use strict";

    const PAGE_SIZE = 20;
    const POLL_MS = 15000;
    const MIN_READ_GAP = 500;
    const ID = /^[A-Za-z0-9_-]{1,100}$/;
    const COUNTS = {
        verifiedProperties: "verifiedProperties", totalProperties: "totalProperties",
        pendingReview: "pendingProperties", archivedProperties: "archivedProperties",
        incomingVerifiedRequests: "summaryIncomingRequests"
    };
    const timestamp = new Intl.DateTimeFormat("en-GB", {
        timeZone: "Asia/Kolkata", day: "2-digit", month: "short", year: "numeric",
        hour: "2-digit", minute: "2-digit", hourCycle: "h23"
    });

    function date(value) {
        if (typeof value !== "string" || !/(Z|[+-]\d{2}:\d{2})$/i.test(value)) return "Not recorded";
        const time = new Date(value);
        return Number.isFinite(time.getTime()) ? timestamp.format(time) + " IST" : "Not recorded";
    }

    function validateRequest(item, expectedId) {
        if (!item || typeof item.id !== "string" || !ID.test(item.id) ||
                (expectedId && item.id !== expectedId) ||
                typeof item.propertyId !== "string" || !ID.test(item.propertyId) ||
                !Number.isSafeInteger(item.revision) || item.revision < 0 ||
                !["REQUESTED", "CANCELLED"].includes(item.status) ||
                !["DAILY", "HOURLY"].includes(item.stayType) ||
                !Number.isInteger(item.guests) || item.guests < 1 || item.guests > 20) {
            throw new Error("Invalid request response.");
        }
        return item;
    }

    function validatePage(data, page) {
        if (!data || !Array.isArray(data.items) || data.items.length > PAGE_SIZE ||
                data.page !== page || data.size !== PAGE_SIZE ||
                !Number.isSafeInteger(data.totalPages) || data.totalPages < 0 ||
                !Number.isSafeInteger(data.totalElements) || data.totalElements < 0 ||
                !Number.isSafeInteger(data.verifiedRequestCount) || data.verifiedRequestCount < 0) {
            throw new Error("Invalid requests page.");
        }
        const ids = new Set();
        for (const item of data.items) {
            validateRequest(item);
            if (ids.has(item.id)) throw new Error("Duplicate request response.");
            ids.add(item.id);
        }
        return data;
    }

    function validateSummary(data) {
        if (!data || Object.keys(COUNTS).some(key =>
                !Number.isSafeInteger(data[key]) || data[key] < 0)) {
            throw new Error("Invalid dashboard summary.");
        }
        return data;
    }

    function catalogue(data) {
        if (!Array.isArray(data)) throw new Error("Invalid property catalogue.");
        return data.map(item => {
            if (!item || typeof item.id !== "string" || !item.id ||
                    typeof item.sessionActive !== "boolean" || item.sessionActive !== item.liveSession) {
                throw new Error("Invalid property session state.");
            }
            // Both routes expose the established liveSession value. Keep one
            // canonical field in the existing catalogue/detail snapshot store.
            const {sessionActive, ...property} = item;
            return property;
        });
    }

    function create({api, getToken, document = globalThis.document, env = globalThis}) {
        if (typeof api !== "function" || typeof getToken !== "function") {
            throw new Error("Landlord API and session access are required.");
        }
        const $ = id => document.getElementById(id);
        const panels = {requests: $("landlordRequestsView"), overview: $("landlordSummaryView"), terms: $("landlordTermsView")};
        const badge = $("incomingRequestBadge");
        const list = $("landlordRequestList");
        const detailPanel = $("requestDetail");
        const rows = new Map();
        let orderedIds = [];
        let items = new Map();
        let started = false;
        let epoch = 0;
        let ownerToken = null;
        let view = "auth";
        let page = 0;
        let totalPages = 0;
        let incoming = null;
        let selectedId = "";
        let selection = 0;
        let detail = null;
        let detailSignature = null;
        let detailNotice = "";
        let deniedDetail = null;
        let confirmCancel = false;
        let writing = false;
        let dataRevision = 0;
        let flight = null;
        let detailFlight = null;
        let detailDirty = false;
        let dirty = false;
        let timer = null;
        let queued = null;
        let channel = null;
        let lastRead = -Infinity;
        let failures = 0;
        const now = () => env.performance?.now?.() ?? Date.now();
        const active = version => started && version === epoch && ownerToken === getToken();
        const visible = () => started && view !== "auth" && !document.hidden && ownerToken === getToken();
        const requestsVisible = () => visible() && view === "requests";

        function element(tag, className = "", text) {
            const node = document.createElement(tag);
            if (className) node.className = className;
            if (text !== undefined) node.textContent = String(text);
            return node;
        }
        function button(label, callback, className = "secondary") {
            const node = element("button", className, label);
            node.type = "button";
            node.addEventListener("click", callback);
            return node;
        }
        function text(node, value) {
            const next = String(value);
            if (node.textContent !== next) node.textContent = next;
        }
        function note(id, value, error = false) {
            const node = $(id);
            if (node.textContent !== value) node.textContent = value;
            node.classList.toggle("error", error);
        }
        function clearTimers() {
            if (timer !== null) env.clearTimeout(timer);
            if (queued !== null) env.clearTimeout(queued);
            timer = null;
            queued = null;
        }
        function setCount(count, stale = false) {
            incoming = count;
            text(badge, count === null ? "—" : count);
            badge.dataset.stale = String(stale);
            badge.setAttribute("aria-label", count === null ? "Incoming requests unavailable" :
                count + " incoming requests" + (stale ? ", last confirmed count" : ""));
            text($("summaryIncomingRequests"), count === null ? "—" : count);
            text($("requestsRadarLabel"), count === null ? "Checking incoming requests…" :
                count === 0 ? "No incoming requests" : count + " incoming " + (count === 1 ? "request" : "requests"));
        }
        function syncControls() {
            $("requestsPrevious").disabled = writing || page <= 0;
            $("requestsNext").disabled = writing || page + 1 >= totalPages;
            $("requestsRefresh").disabled = writing;
            $("summaryRefresh").disabled = writing;
            text($("requestsPage"), "Page " + (totalPages ? page + 1 : 0) + " of " + totalPages);
            for (const [id, row] of rows) {
                row.node.disabled = writing;
                row.node.setAttribute("aria-pressed", String(id === selectedId));
            }
        }
        function scheduleFallback() {
            if (timer !== null) env.clearTimeout(timer);
            timer = null;
            if (!visible()) return;
            timer = env.setTimeout(() => {
                timer = null;
                requestRefresh();
            }, Math.min(60000, POLL_MS * Math.pow(2, Math.min(failures, 2))));
        }
        function requestRefresh() {
            if (!started) return;
            if (ownerToken !== getToken()) { stop(); return; }
            dirty = true;
            if (!visible() || writing || flight || queued !== null) return;
            if (timer !== null) env.clearTimeout(timer);
            timer = null;
            const version = epoch;
            queued = env.setTimeout(() => {
                queued = null;
                if (active(version)) void read();
            }, Math.max(120, MIN_READ_GAP - (now() - lastRead)));
        }
        function onVisibility() {
            panels.requests.dataset.paused = String(!requestsVisible());
            if (!visible()) { clearTimers(); return; }
            requestRefresh();
            if (detailDirty) void readDetail();
        }
        function safeError(error, fallback) {
            if (error.status === 403) return "These requests are not available to this account.";
            if (error.status === 404) return "This request is no longer available.";
            if (error.status === 409) return "This request changed. Review its latest details before trying again.";
            if (error.status === 429) return "Please wait before trying again.";
            return fallback;
        }
        function clearSelected() {
            selection++;
            selectedId = "";
            detail = null;
            detailDirty = false;
            detailNotice = "";
            deniedDetail = null;
            confirmCancel = false;
            renderDetail();
            syncControls();
        }
        function renderList(data) {
            const next = new Map(data.items.map(item => [item.id, item]));
            for (const [id, row] of rows) {
                if (!next.has(id)) { row.node.remove(); rows.delete(id); }
            }
            for (const item of data.items) {
                const signature = JSON.stringify([item.propertyName, item.requesterName, item.status, item.createdAt, item.stayType]);
                const existing = rows.get(item.id);
                if (existing?.signature === signature) continue;
                const node = button("", () => select(item.id), "host-request-row");
                node.dataset.requestId = item.id;
                const title = element("strong", "host-request-property", item.propertyName || "Property");
                const status = element("span", "host-request-badge", item.status === "CANCELLED" ? "Cancelled" : "Requested");
                status.dataset.status = item.status;
                const top = element("span", "host-request-row-top");
                top.append(title, status);
                node.append(top,
                    element("span", "host-request-customer", item.requesterName || "Customer"),
                    element("span", "host-request-date", date(item.createdAt)));
                if (existing) existing.node.replaceWith(node);
                rows.set(item.id, {node, signature});
            }
            const ids = data.items.map(item => item.id);
            if (JSON.stringify(ids) !== JSON.stringify(orderedIds)) {
                list.replaceChildren(...ids.map(id => rows.get(id).node));
                orderedIds = ids;
            }
            items = next;
            $("requestsEmpty").hidden = data.items.length > 0;
            if (selectedId && !items.has(selectedId)) clearSelected();
            if (!selectedId && ids.length) select(ids[0]);
            else if (selectedId &&
                    !(deniedDetail?.id === selectedId && deniedDetail.revision === items.get(selectedId)?.revision) &&
                    (!detail || detailNotice || items.get(selectedId)?.revision !== detail.revision)) {
                detailDirty = true;
                void readDetail();
            }
            syncControls();
        }
        async function read() {
            if (!dirty || !visible() || writing || flight) return;
            dirty = false;
            const version = epoch;
            const requestedView = view;
            const requestedPage = page;
            const revision = dataRevision;
            const operation = {};
            flight = operation;
            lastRead = now();
            const requestPage = requestedView === "requests";
            const statusId = requestPage ? "requestsStatus" : "summaryStatus";
            if (incoming === null) note(statusId, "Loading…");
            try {
                if (requestPage) {
                    const data = validatePage(await api("/api/landlord/requests?page=" + requestedPage + "&size=" + PAGE_SIZE), requestedPage);
                    if (!active(version) || view !== requestedView || page !== requestedPage || revision !== dataRevision) return;
                    totalPages = data.totalPages;
                    setCount(data.verifiedRequestCount);
                    if (page > 0 && page >= totalPages) {
                        page = Math.max(0, totalPages - 1);
                        dirty = true;
                        return;
                    }
                    renderList(data);
                } else {
                    const data = validateSummary(await api("/api/landlord/dashboard/summary"));
                    if (!active(version) || view !== requestedView || revision !== dataRevision) return;
                    for (const [key, id] of Object.entries(COUNTS)) text($(id), data[key]);
                    setCount(data.incomingVerifiedRequests);
                }
                failures = 0;
                note(statusId, "");
            } catch (error) {
                if (!active(version) || view !== requestedView || page !== requestedPage || revision !== dataRevision || error.name === "AbortError") return;
                failures++;
                if (error.status === 403) {
                    rows.clear(); items.clear(); orderedIds = []; list.replaceChildren(); clearSelected();
                    setCount(null, true);
                } else setCount(incoming, true);
                note(statusId, safeError(error, "Unable to refresh requests. Please retry."), true);
            } finally {
                if (active(version) && flight === operation) {
                    flight = null;
                    syncControls();
                    if (dirty) requestRefresh(); else scheduleFallback();
                }
            }
        }
        function select(id) {
            if (!requestsVisible() || writing || !items.has(id)) return;
            if (id !== selectedId) {
                selectedId = id;
                selection++;
                detail = null;
                detailNotice = "";
                confirmCancel = false;
            }
            detailDirty = true;
            deniedDetail = null;
            renderDetail();
            syncControls();
            void readDetail();
        }
        async function readDetail() {
            if (!requestsVisible() || !selectedId || !detailDirty || detailFlight || writing) return;
            const version = epoch;
            const selected = selection;
            const id = selectedId;
            const operation = {};
            detailFlight = operation;
            detailDirty = false;
            try {
                const data = validateRequest(await api("/api/landlord/requests/" + encodeURIComponent(id)), id);
                if (!active(version) || selection !== selected || selectedId !== id) return;
                if (data.revision < (items.get(id)?.revision ?? 0)) {
                    throw new Error("Request details have an outdated revision.");
                }
                detail = data;
                deniedDetail = null;
                detailNotice = "";
                renderDetail();
            } catch (error) {
                if (!active(version) || selection !== selected || error.name === "AbortError") return;
                if (error.status === 404 || error.status === 403) {
                    detail = null;
                    deniedDetail = {id, revision: items.get(id)?.revision};
                }
                detailNotice = safeError(error, "Unable to load this request. Please retry.");
                if (error.status === 404 || error.status === 403) requestRefresh();
                renderDetail();
            } finally {
                if (active(version) && detailFlight === operation) {
                    detailFlight = null;
                    if (detailDirty) void readDetail();
                }
            }
        }
        function field(grid, label, value) {
            grid.append(element("dt", "", label), element("dd", "", value ?? "—"));
        }
        function renderDetail() {
            const signature = JSON.stringify([selectedId, detail, detailNotice, confirmCancel, writing]);
            if (detailSignature === signature) return;
            detailSignature = signature;
            if (!selectedId) {
                detailPanel.replaceChildren(element("p", "muted", "Select a request to view its details."));
                return;
            }
            if (!detail) {
                const nodes = [element("p", detailNotice ? "host-request-error" : "muted", detailNotice || "Loading request…")];
                if (detailNotice) nodes.push(button("Retry", () => {
                    detailNotice = ""; detailDirty = true; renderDetail(); void readDetail();
                }));
                detailPanel.replaceChildren(...nodes);
                return;
            }
            const heading = element("div", "host-request-detail-heading");
            const statusBadge = element("span", "host-request-badge", detail.status === "CANCELLED" ? "Cancelled" : "Requested");
            statusBadge.dataset.status = detail.status;
            heading.append(element("h2", "", detail.propertyName || "Property"), statusBadge);
            const grid = element("dl", "host-request-fields");
            field(grid, "Customer", detail.requesterName || "Customer");
            field(grid, "Stay", detail.stayType === "HOURLY" ? "Hourly" : "Daily");
            field(grid, "From", date(detail.startsAt));
            field(grid, "Until", date(detail.endsAt));
            field(grid, "Guests", detail.guests);
            field(grid, "Requested", date(detail.createdAt));
            const nodes = [heading, grid];
            if (detail.note) nodes.push(element("p", "host-request-note", detail.note));
            if (Array.isArray(detail.history) && detail.history.length) {
                const history = element("details", "host-request-history");
                history.append(element("summary", "", "Activity"));
                for (const event of detail.history) {
                    if (!["REQUESTED", "CANCELLED"].includes(event?.status)) continue;
                    history.append(element("p", "muted", (event.status === "CANCELLED" ? "Cancelled" : "Requested") + " · " + date(event.occurredAt)));
                }
                nodes.push(history);
            }
            if (detailNotice) {
                const notice = element("p", "host-request-error", detailNotice);
                notice.setAttribute("role", "status"); nodes.push(notice);
                nodes.push(button("Refresh details", () => {
                    detailDirty = true; void readDetail();
                }));
            }
            if (detail.status === "REQUESTED" && !detailNotice) {
                const actions = element("div", "host-request-actions");
                if (confirmCancel) {
                    actions.append(element("p", "", "Cancel this booking request?"));
                    const confirm = button(writing ? "Cancelling…" : "Confirm cancellation", () => { void cancel(); }, "host-request-cancel");
                    const keep = button("Keep request", () => { confirmCancel = false; renderDetail(); });
                    confirm.disabled = writing; keep.disabled = writing;
                    confirm.setAttribute("aria-busy", String(writing));
                    actions.append(confirm, keep);
                } else actions.append(button("Cancel request", () => { confirmCancel = true; renderDetail(); }, "host-request-cancel"));
                nodes.push(actions);
            }
            detailPanel.replaceChildren(...nodes);
        }
        async function cancel() {
            if (!active(epoch) || writing || !confirmCancel || !detail || detail.status !== "REQUESTED") return;
            const version = epoch;
            const original = detail;
            writing = true;
            dataRevision++;
            selection++;
            detailNotice = "";
            clearTimers();
            renderDetail(); syncControls();
            try {
                const result = validateRequest(await api("/api/landlord/requests/" + encodeURIComponent(original.id), {
                    method: "PATCH", body: {status: "CANCELLED", expectedRevision: original.revision}
                }), original.id);
                if (!active(version)) return;
                if (result.status !== "CANCELLED" || result.revision < original.revision) throw new Error("Unconfirmed update.");
                detail = result;
                items.set(result.id, result);
                renderList({items: [...items.values()]});
                if (incoming !== null) setCount(Math.max(0, incoming - 1));
                try { channel?.postMessage("changed"); } catch { /* Authenticated reads reconcile other clients. */ }
                dirty = true;
            } catch (error) {
                if (!active(version) || error.name === "AbortError") return;
                detailNotice = safeError(error, "Update not confirmed. Refresh the request before trying again.");
                // A timeout or conflict is not evidence that the mutation failed.
                // Re-read before exposing a second cancellation action.
                detail = null;
                detailDirty = true;
                dirty = true;
            } finally {
                if (active(version)) {
                    writing = false;
                    dataRevision++;
                    confirmCancel = false;
                    renderDetail(); syncControls();
                    requestRefresh();
                    if (detailDirty) void readDetail();
                }
            }
        }
        function setView(next, focus = false) {
            const changed = view !== next;
            view = next;
            panels.requests.dataset.paused = String(!requestsVisible());
            for (const [name, panel] of Object.entries(panels)) panel.hidden = name !== view;
            if (focus && panels[view]) panels[view].focus({preventScroll: true});
            if (view !== "requests" && confirmCancel && !writing) { confirmCancel = false; renderDetail(); }
            if (!visible()) { clearTimers(); return; }
            if (changed) requestRefresh();
            if (requestsVisible() && detailDirty) void readDetail();
        }
        function start() {
            const token = getToken();
            if (typeof token !== "string" || !token) return;
            if (started && token === ownerToken) return;
            stop(false);
            started = true;
            ownerToken = token;
            panels.requests.dataset.paused = String(!requestsVisible());
            document.addEventListener("visibilitychange", onVisibility);
            try {
                if (typeof env.BroadcastChannel === "function") {
                    channel = new env.BroadcastChannel("onlyrooms-customer-requests");
                    channel.addEventListener("message", event => {
                        if (event.data === "changed") { detailDirty = Boolean(selectedId); requestRefresh(); }
                    });
                }
            } catch { channel = null; }
            requestRefresh();
        }
        function stop(hide = true) {
            epoch++;
            started = false; ownerToken = null;
            clearTimers();
            document.removeEventListener("visibilitychange", onVisibility);
            if (channel) channel.close(); channel = null;
            flight = null; detailFlight = null; dirty = false; writing = false;
            dataRevision++;
            page = 0; totalPages = 0; failures = 0; lastRead = -Infinity;
            rows.clear(); items.clear(); orderedIds = []; list.replaceChildren();
            clearSelected(); setCount(null);
            for (const id of Object.values(COUNTS)) text($(id), "—");
            note("requestsStatus", ""); note("summaryStatus", "");
            $("requestsEmpty").hidden = true;
            if (hide) {
                view = "auth";
                for (const panel of Object.values(panels)) panel.hidden = true;
            }
        }
        $("requestsRefresh").addEventListener("click", () => {
            deniedDetail = null;
            detailDirty = Boolean(selectedId); requestRefresh(); void readDetail();
        });
        $("summaryRefresh").addEventListener("click", requestRefresh);
        $("requestsPrevious").addEventListener("click", () => {
            if (writing || page <= 0) return;
            page--; clearSelected(); clearPage(); requestRefresh();
        });
        $("requestsNext").addEventListener("click", () => {
            if (writing || page + 1 >= totalPages) return;
            page++; clearSelected(); clearPage(); requestRefresh();
        });
        function clearPage() {
            rows.clear(); items.clear(); orderedIds = []; list.replaceChildren();
            $("requestsEmpty").hidden = true;
            note("requestsStatus", "Loading…");
        }
        return Object.freeze({start, stop, setView, refresh: requestRefresh});
    }

    return Object.freeze({create, validateRequest, validatePage, validateSummary, catalogue, date});
});
