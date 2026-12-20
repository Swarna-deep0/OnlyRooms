(function (root) {
    "use strict";

    // One request plus one queued refresh. Notifications during a read retain
    // a follow-up without starving completed reads during sustained changes.
    function createRefreshQueue(task, reportError = () => {}, delay = 50) {
        let disposed = false;
        let running = false;
        let queued = false;
        let timer = null;
        let revision = 0;
        let controller = null;

        function request() {
            if (disposed) return;
            queued = true;
            if (!running && timer === null) timer = setTimeout(run, delay);
        }

        async function run() {
            timer = null;
            if (disposed || running || !queued) return;
            queued = false;
            running = true;
            const version = revision;
            const flight = new AbortController();
            controller = flight;
            const current = () => !disposed && version === revision;
            try {
                await task(flight.signal, current);
            } catch (error) {
                if (current() && error?.name !== "AbortError") reportError(error);
            } finally {
                if (controller === flight) controller = null;
                running = false;
                if (!disposed && queued && timer === null) timer = setTimeout(run, delay);
            }
        }

        function dispose() {
            disposed = true;
            revision += 1;
            queued = false;
            if (timer !== null) clearTimeout(timer);
            timer = null;
            controller?.abort();
        }
        return Object.freeze({ request, dispose });
    }

    function locationConfirmationBody(snapshot, reason) {
        if (!snapshot || typeof snapshot.propertyId !== "string" ||
            !Number.isSafeInteger(snapshot.expectedRevision) ||
            !Number.isFinite(snapshot.latitude) || !Number.isFinite(snapshot.longitude)) {
            throw new Error("The server returned an incomplete location snapshot.");
        }
        return {
            confirmed: true,
            reason: reason.trim(),
            expectedRevision: snapshot.expectedRevision,
            expectedLatitude: snapshot.latitude,
            expectedLongitude: snapshot.longitude,
            expectedAddress: snapshot.address,
            expectedCity: snapshot.city,
            expectedState: snapshot.state,
            expectedPostalCode: snapshot.postalCode
        };
    }

    function create({ dashboard, getToken, onAuthExpired, onPropertyChanged = () => {} }) {
        const doc = dashboard.ownerDocument;
        let epoch = 0;
        let sessionToken = null;
        let session = null;
        let queue = null;
        let unsubscribe = null;
        let fallback = null;
        let page = 0;
        let totalPages = 0;
        let panel = null;
        let status = null;
        let list = null;
        let previous = null;
        let next = null;
        let ownerDialog = null;
        let owner = null;
        let ownerPage = 0;
        let ownerScope = "all";
        let ownerTotalPages = 0;
        let ownerList = null;
        let ownerStatus = null;
        let ownerPrevious = null;
        let ownerNext = null;
        let scopeButtons = [];
        let locationDialog = null;
        let locationBusy = false;
        const rows = new Map();

        function element(tag, className, text) {
            const node = doc.createElement(tag);
            if (className) node.className = className;
            if (text !== undefined) node.textContent = String(text);
            return node;
        }

        function button(label, callback, className = "btn btn-outline") {
            const node = element("button", className, label);
            node.type = "button";
            node.addEventListener("click", callback);
            return node;
        }

        function current(expected = epoch) {
            return session !== null && !session.signal.aborted && expected === epoch &&
                sessionToken === getToken() && !dashboard.hidden;
        }

        async function api(path, options = {}, signal = session?.signal) {
            const expected = epoch;
            if (!current(expected)) throw new DOMException("Session ended", "AbortError");
            const headers = { Accept: "application/json", Authorization: "Bearer " + sessionToken };
            if (options.body !== undefined) headers["Content-Type"] = "application/json";
            const response = await fetch(path, {
                method: options.method || "GET",
                headers,
                body: options.body === undefined ? undefined : JSON.stringify(options.body),
                credentials: "omit",
                cache: "no-store",
                redirect: "error",
                signal: AbortSignal.any([session.signal, signal, AbortSignal.timeout(15000)].filter(Boolean))
            });
            const data = (response.headers.get("content-type") || "").includes("json")
                ? await response.json() : null;
            if (!current(expected)) throw new DOMException("Session ended", "AbortError");
            if (response.status === 401 || response.status === 403) {
                stop();
                onAuthExpired();
                throw new DOMException("Authentication ended", "AbortError");
            }
            if (!response.ok) {
                const error = new Error(typeof data?.message === "string"
                    ? data.message.slice(0, 500) : "Request failed (HTTP " + response.status + ").");
                error.status = response.status;
                throw error;
            }
            return data;
        }

        function showError(error) {
            if (!current()) return;
            status.textContent = "Live status could not be refreshed. " + error.message;
            status.classList.add("is-error");
            // Do not present cached rows as confirmed live after a failed read.
            list.replaceChildren();
            rows.clear();
            if (ownerDialog?.open) {
                ownerList.replaceChildren();
                ownerStatus.textContent = "Could not refresh this owner's properties. " + error.message;
            }
        }

        function mount() {
            panel = element("section", "owner-monitor");
            panel.id = "propertyLiveMonitoring";
            panel.setAttribute("aria-label", "Live property monitoring by owner");
            const heading = element("div", "owner-monitor-heading");
            heading.append(element("h2", "", "Property live monitoring"));
            heading.append(button("Refresh", refresh));
            status = element("p", "owner-monitor-status", "Loading live owners…");
            status.setAttribute("role", "status");
            list = element("div", "owner-monitor-list");
            previous = button("Previous owners", () => { if (page > 0) { page--; refresh(); } });
            next = button("Next owners", () => { if (page + 1 < totalPages) { page++; refresh(); } });
            const paging = element("nav", "owner-monitor-paging");
            paging.setAttribute("aria-label", "Owner pages");
            paging.append(previous, next);
            panel.append(heading, status, list, paging);
            dashboard.append(panel);
        }

        function validatePage(data) {
            if (!Array.isArray(data?.items) || !Number.isInteger(data.page) ||
                !Number.isSafeInteger(data.totalItems) || !Number.isSafeInteger(data.totalPages)) {
                throw new Error("The server returned an invalid monitoring response.");
            }
        }

        function renderOwners(data) {
            totalPages = data.totalPages;
            const retained = new Set();
            data.items.forEach(item => {
                if (typeof item.ownerId !== "string" || !Number.isSafeInteger(item.livePropertyCount)) {
                    throw new Error("The server returned an invalid owner summary.");
                }
                retained.add(item.ownerId);
                let row = rows.get(item.ownerId);
                if (!row) {
                    const card = element("article", "owner-monitor-owner");
                    const name = button("", () => openOwner(row.item), "owner-monitor-name");
                    const identity = element("p", "owner-monitor-id");
                    const count = element("span", "owner-monitor-count");
                    card.append(name, identity, count);
                    row = { card, name, identity, count, item };
                    rows.set(item.ownerId, row);
                }
                row.item = item;
                row.name.textContent = item.ownerName || "Unnamed owner";
                row.name.setAttribute("aria-label", "View properties for " + row.name.textContent);
                row.identity.textContent = "Owner ID: " + item.ownerId;
                row.count.textContent = item.livePropertyCount + " live verified " +
                    (item.livePropertyCount === 1 ? "property" : "properties");
                list.append(row.card);
            });
            for (const [id, row] of rows) {
                if (!retained.has(id)) { row.card.remove(); rows.delete(id); }
            }
            status.classList.remove("is-error");
            status.textContent = data.totalItems === 0
                ? "No owners currently have live, verified properties."
                : data.totalItems + " owners with live properties · Page " + (page + 1) + " of " + totalPages;
            previous.disabled = page === 0;
            next.disabled = page + 1 >= totalPages;
        }

        async function read(signal, latest) {
            if (!current() || doc.hidden) return;
            const expected = epoch;
            const requestedPage = page;
            const data = await api("/api/admin/live-monitoring/owners?page=" + page + "&size=20", {}, signal);
            if (!current(expected) || !latest() || requestedPage !== page) return;
            validatePage(data);
            if (data.totalPages > 0 && page >= data.totalPages) {
                page = data.totalPages - 1;
                refresh();
                return;
            }
            if (data.totalItems === 0) page = 0;
            renderOwners(data);
            if (ownerDialog?.open && owner) await readOwner(signal, latest);
        }

        function makeDialog(title) {
            const dialog = element("dialog", "owner-monitor-dialog");
            const header = element("div", "owner-monitor-heading");
            const heading = element("h2", "", title);
            heading.id = "owner-dialog-heading-" + Math.random().toString(36).slice(2);
            dialog.setAttribute("aria-labelledby", heading.id);
            header.append(heading, button("Close", () => dialog.close()));
            dialog.append(header);
            doc.body.append(dialog);
            return dialog;
        }

        function openOwner(item) {
            owner = { ...item };
            ownerPage = 0;
            ownerScope = "all";
            ownerDialog?.remove();
            ownerDialog = makeDialog("Properties — " + (item.ownerName || "Unnamed owner"));
            ownerDialog.append(element("p", "owner-monitor-id", "Owner ID: " + item.ownerId));
            const scopes = element("div", "owner-monitor-scopes");
            scopeButtons = ["all", "live"].map(scope => {
                const control = button(scope === "all" ? "All owner properties" : "Live verified only", () => {
                    ownerScope = scope;
                    ownerPage = 0;
                    ownerList.replaceChildren();
                    refresh();
                });
                control.dataset.scope = scope;
                scopes.append(control);
                return control;
            });
            ownerStatus = element("p", "owner-monitor-status", "Loading properties…");
            ownerStatus.setAttribute("role", "status");
            ownerList = element("div", "owner-monitor-property-list");
            ownerPrevious = button("Previous properties", () => {
                if (ownerPage > 0) { ownerPage--; refresh(); }
            });
            ownerNext = button("Next properties", () => {
                if (ownerPage + 1 < ownerTotalPages) { ownerPage++; refresh(); }
            });
            const paging = element("nav", "owner-monitor-paging");
            paging.setAttribute("aria-label", "Owner property pages");
            paging.append(ownerPrevious, ownerNext);
            ownerDialog.append(scopes, ownerStatus, ownerList, paging);
            ownerDialog.showModal();
            refresh();
        }

        async function readOwner(signal, latest) {
            const selected = owner;
            const selectedPage = ownerPage;
            const scope = ownerScope;
            const data = await api("/api/admin/live-monitoring/owners/" + encodeURIComponent(selected.ownerId) +
                "/properties?page=" + selectedPage + "&size=20&scope=" + scope, {}, signal);
            if (!latest() || owner !== selected || !ownerDialog?.open ||
                selectedPage !== ownerPage || scope !== ownerScope) return;
            validatePage(data);
            if (data.ownerId !== selected.ownerId || data.scope !== scope) throw new Error("Owner response mismatch.");
            ownerTotalPages = data.totalPages;
            if (data.totalPages > 0 && ownerPage >= data.totalPages) {
                ownerPage = data.totalPages - 1; refresh(); return;
            }
            if (data.totalItems === 0) ownerPage = 0;
            const focusKey = doc.activeElement?.dataset.monitorFocus;
            ownerList.replaceChildren(...data.items.map(propertyCard));
            if (focusKey) Array.from(ownerList.querySelectorAll("[data-monitor-focus]"))
                .find(control => control.dataset.monitorFocus === focusKey)?.focus({ preventScroll: true });
            scopeButtons.forEach(control => control.setAttribute("aria-pressed", String(control.dataset.scope === scope)));
            ownerStatus.textContent = data.totalItems + " properties · " +
                (scope === "all" ? "Management view includes offline and archived properties" : "Live verified properties") +
                (data.totalPages ? " · Page " + (ownerPage + 1) + " of " + data.totalPages : "");
            ownerPrevious.disabled = ownerPage === 0;
            ownerNext.disabled = ownerPage + 1 >= ownerTotalPages;
        }

        function propertyCard(item) {
            const property = item.property;
            if (!property || typeof property.id !== "string") throw new Error("Invalid property response.");
            const eligible = item.live && property.verificationStatus === "VERIFIED" &&
                property.status === "ACTIVE" && !property.archived && !property.adminSuspended && !item.locationReviewPending;
            const card = element("article", "owner-monitor-property " + (eligible ? "is-live" : "is-offline"));
            card.append(element("h3", "", property.propertyName || "Unnamed property"));
            card.append(element("p", "owner-monitor-id", "Property ID: " + property.id));
            card.append(element("p", "", [property.address, property.city, property.state].filter(Boolean).join(", ")));
            card.append(element("p", "owner-monitor-badges", [
                item.live ? "Session ON" : "Session OFF",
                property.verificationStatus || "Unknown verification",
                property.archived ? "Archived" : null,
                property.adminSuspended ? "Suspended by admin" : null,
                item.locationReviewPending ? "Location review pending" : null,
                property.availabilityStatus || null
            ].filter(Boolean).join(" · ")));
            if (property.liveSessionUpdatedAt) {
                const date = new Date(property.liveSessionUpdatedAt);
                card.append(element("p", "owner-monitor-status", "Session changed: " +
                    (Number.isNaN(date.getTime()) ? property.liveSessionUpdatedAt : date.toLocaleString())));
            }
            if (!item.live && !property.archived && !property.adminSuspended &&
                property.verificationStatus === "VERIFIED" && property.status === "ACTIVE" && !item.locationReviewPending) {
                const review = button("Review stored location", () => reviewLocation(property.id));
                review.dataset.monitorFocus = "location:" + property.id;
                card.append(review);
            }
            return card;
        }

        async function reviewLocation(propertyId) {
            if (!current() || locationBusy) return;
            const expected = epoch;
            locationBusy = true;
            locationDialog?.remove();
            const dialog = makeDialog("Confirm stored property location");
            locationDialog = dialog;
            const result = element("p", "owner-monitor-status", "Loading the current location…");
            result.setAttribute("role", "status");
            dialog.append(result);
            dialog.showModal();
            let snapshot;
            try {
                snapshot = await api("/api/admin/properties/" + encodeURIComponent(propertyId) + "/location-verification");
                if (!current(expected) || !dialog.open || dialog !== locationDialog) return;
                if (snapshot?.propertyId !== propertyId) throw new Error("Location response mismatch.");
                result.textContent = snapshot.requiresConfirmation
                    ? "Confirm only after checking that this stored location is correct. The landlord will still control ON/OFF."
                    : "Location approval is already complete. The landlord can switch this property ON.";
                dialog.append(element("h3", "", snapshot.propertyName));
                dialog.append(element("p", "", [snapshot.address, snapshot.city, snapshot.state, snapshot.postalCode].filter(Boolean).join(", ")));
                dialog.append(element("p", "owner-monitor-id", "Latitude: " + snapshot.latitude + " · Longitude: " + snapshot.longitude));
                if (!snapshot.requiresConfirmation) return;
                const form = element("form", "owner-location-form");
                const reasonLabel = element("label", "", "Review reason (5–500 characters)");
                const reason = element("textarea");
                reason.required = true;
                reason.minLength = 5;
                reason.maxLength = 500;
                reason.rows = 3;
                reasonLabel.append(reason);
                const acknowledgement = element("label", "owner-location-ack");
                const checkbox = element("input");
                checkbox.type = "checkbox";
                checkbox.required = true;
                acknowledgement.append(checkbox, doc.createTextNode("I checked and approve the location displayed above."));
                const submit = element("button", "btn btn-primary", "Confirm this location");
                submit.type = "submit";
                form.append(reasonLabel, acknowledgement, submit);
                form.addEventListener("submit", async event => {
                    event.preventDefault();
                    if (submit.disabled || !form.reportValidity() || !current(expected)) return;
                    submit.disabled = true;
                    checkbox.disabled = true;
                    reason.disabled = true;
                    result.textContent = "Saving the location confirmation…";
                    try {
                        await api("/api/admin/properties/" + encodeURIComponent(propertyId) + "/location-verification", {
                            method: "PATCH", body: locationConfirmationBody(snapshot, reason.value)
                        });
                        if (!current(expected)) return;
                        result.textContent = "Location confirmed. The property remains OFF until its landlord switches it ON.";
                        form.remove();
                        refresh();
                        onPropertyChanged();
                    } catch (error) {
                        if (!current(expected) || error?.name === "AbortError") return;
                        // A timeout can occur after a committed write. Re-read
                        // before offering a retry; never blindly repeat a PATCH.
                        try {
                            const actual = await api("/api/admin/properties/" + encodeURIComponent(propertyId) + "/location-verification");
                            if (!current(expected)) return;
                            if (actual?.propertyId !== propertyId) throw new Error("Location response mismatch.");
                            if (!actual.requiresConfirmation) {
                                result.textContent = "The server confirms that location approval is complete.";
                            } else {
                                result.textContent = error.message + " Close this dialog and review the current location again.";
                            }
                        } catch (readError) {
                            if (readError?.name === "AbortError") return;
                            result.textContent = "Confirmation could not be checked. Close and reload the location before trying again.";
                        }
                        form.remove();
                        refresh();
                    }
                });
                dialog.append(form);
            } catch (error) {
                if (current(expected) && error?.name !== "AbortError") result.textContent = error.message;
            } finally {
                if (expected === epoch) locationBusy = false;
            }
        }

        function start() {
            const active = getToken();
            if (!active || dashboard.hidden) return;
            if (session && sessionToken === active) { refresh(); return; }
            stop();
            sessionToken = active;
            session = new AbortController();
            mount();
            queue = createRefreshQueue(read, showError);
            try {

                const shared =
                    root.OnlyRoomsDiscoveryRefresh;

                const cleanup =
                    shared?.subscribe(refresh);

                unsubscribe =
                    typeof cleanup === "function"
                        ? cleanup
                        : null;

            } catch (_) {

                unsubscribe = null;
            }

            // Shared discovery owns visibility handling and
            // reconciliation whenever its subscription exists.

            if (!unsubscribe) {

                fallback = setInterval(refresh, 5000);

                doc.addEventListener(
                    "visibilitychange",
                    onVisible
                );
            }
            refresh();
        }

        function onVisible() { if (!doc.hidden) refresh(); }

        function refresh() { if (current() && !doc.hidden) queue?.request(); }

        function stop() {
            epoch += 1;
            session?.abort();
            session = null;
            sessionToken = null;
            queue?.dispose();
            queue = null;
            unsubscribe?.();
            unsubscribe = null;
            if (fallback !== null) clearInterval(fallback);
            fallback = null;
            doc.removeEventListener("visibilitychange", onVisible);
            panel?.remove();
            ownerDialog?.remove();
            locationDialog?.remove();
            panel = ownerDialog = locationDialog = null;
            owner = null;
            rows.clear();
            locationBusy = false;
            page = ownerPage = 0;
        }

        return Object.freeze({ start, stop, refresh, reviewLocation });
    }

    const api = Object.freeze({ create, createRefreshQueue, locationConfirmationBody });
    if (typeof module === "object" && module.exports) module.exports = api;
    else root.OnlyRoomsOwnerMonitor = api;
})(typeof window === "object" ? window : globalThis);
