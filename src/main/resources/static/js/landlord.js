(() => {
    "use strict";

    const $ = id => document.getElementById(id);
    const State = window.OnlyRoomsLandlordState;

    const pendingVisibilityWrites = new Map();
    const visibilityErrors = new Map();
    const uncertainVisibility = new Set();

    let catalogueFresh = false;
    let activeFilter = State.defaultFilter;
    let catalogueInitialized = false;

    // This module owns the active bearer token. A namespaced, expiry-aware
    // sessionStorage record restores only this tab after a page refresh.
    let token = null;
    let expiryTimer = null;
    let hostOnboarding = null;
    let activeHostView = "auth";
    let storage;
    try { storage = window.sessionStorage; } catch { storage = null; }
    const hostSessionStore = window.OnlyRoomsHostCore.createSessionStore({storage});
    let generation = 0;
    let sessionController = new AbortController();
    let busy = false;
    let selectedId = "";
    let properties = [];
    let current = null;
    let session = null;
    let locationRequests = [];
    let ready = false;
    let sessionEnabled = false;
    let capabilityKnown = false;
    let stream = null;
    let lastRefresh = 0;

    const landlordRequests = window.OnlyRoomsLandlordRequests.create({
        api,
        getToken: () => token
    });

    const REFRESH_MIN_MS = 5000;
    const REFRESH_FALLBACK_MS = 15000;
    const CAPABILITY_CACHE_MS = 60000;
    const DETAIL_REVALIDATE_MS = 15000;

    let backgroundTimer = null;
    let backgroundRequested = false;
    let backgroundEpoch = null;
    let schedulerGeneration = -1;
    let backgroundNextAt = 0;
    let backgroundFailures = 0;

    let capabilityCheckedEpoch = -1;
    let capabilityCheckedAt = 0;

    let detailCheckedEpoch = -1;
    let detailCheckedAt = 0;

    function isBackgroundRead() {
        return backgroundEpoch === generation;
    }

    function requestBackgroundRefresh() {

        if (!token) return;

        if (schedulerGeneration !== generation) {

            clearTimeout(backgroundTimer);

            backgroundTimer = null;
            backgroundRequested = false;
            backgroundNextAt = 0;
            backgroundFailures = 0;
            schedulerGeneration = generation;
        }

        backgroundRequested = true;

        scheduleBackgroundRefresh();
    }

    function scheduleBackgroundRefresh() {

        if (!token || document.hidden ||
            !backgroundRequested ||
            backgroundTimer !== null) {
            return;
        }

        if (isBackgroundRead()) return;

        const epoch = generation;

        const delay = Math.max(
            0,
            backgroundNextAt - Date.now(),
            lastRefresh + REFRESH_MIN_MS - Date.now(),
            busy || pendingVisibilityWrites.size > 0
                ? 250 : 0
        );

        backgroundTimer = setTimeout(() => {

            if (epoch !== generation) return;

            backgroundTimer = null;

            if (!token || document.hidden) return;

            if (busy || pendingVisibilityWrites.size > 0) {
                scheduleBackgroundRefresh();
                return;
            }

            void executeBackgroundRefresh(epoch);

        }, delay);
    }

    async function executeBackgroundRefresh(epoch) {

        if (epoch !== generation ||
            !token || document.hidden ||
            isBackgroundRead() ||
            busy || pendingVisibilityWrites.size > 0) {
            return;
        }

        backgroundRequested = false;
        backgroundEpoch = epoch;

        const dashboard = $("dashboard");
        const readCatalogue = !dashboard.hidden;

        const enabledButtons = readCatalogue ? [
            ...dashboard.querySelectorAll(
                "button:not(:disabled)"
            )
        ] : [];

        if (readCatalogue) dashboard.dataset.backgroundSync = "true";

        for (const button of enabledButtons) {
            button.dataset.syncWasEnabled = "true";
        }

        try {

            if (readCatalogue) {
                await run(refresh);
            } else {
                // Read-only profile checks must not disable navigation or
                // Dashboard summary filters while the catalogue is hidden.
                lastRefresh = Date.now();
                await hostOnboarding?.refresh();
            }

        } catch (error) {

            if (epoch === generation && token && error?.name !== "AbortError") {
                setChangedText("connectionStatus", "Reconnecting");
            }

        } finally {

            for (const button of enabledButtons) {
                delete button.dataset.syncWasEnabled;
            }

            if (backgroundEpoch === epoch) {
                backgroundEpoch = null;
                delete dashboard.dataset.backgroundSync;
            }

            if (epoch === generation && token) {

                if (readCatalogue && catalogueFresh) {

                    backgroundFailures = 0;

                    backgroundNextAt =
                        Date.now() + REFRESH_MIN_MS;

                } else if (readCatalogue) {

                    backgroundFailures++;

                    const retryDelay = Math.min(
                        60000,
                        5000 * Math.pow(
                            2,
                            Math.min(backgroundFailures, 4)
                        )
                    );

                    backgroundNextAt =
                        Date.now() + retryDelay;

                    backgroundRequested = true;
                }

                // A navigation queued during a profile read keeps its own
                // immediate timing; an unrelated catalogue flag cannot delay it.
                scheduleBackgroundRefresh();
            }
        }
    }

    const propertyPath = id =>
        "/api/properties/" + encodeURIComponent(id);

    const propertyHistory = window.OnlyRoomsPropertyHistory.create({
        container: $("sessionHistory"),
        notice: $("historyUnavailable"),
        api,
        eligible: property => State.matches(property, "verified", ""),
        canRead: () => Boolean(token && !document.hidden && !$("dashboard").hidden &&
            capabilityKnown && sessionEnabled && pendingVisibilityWrites.size === 0)
    });

    function message(value, error = false) {
        $("message").textContent = value;
        $("message").classList.toggle("error", error);
    }

    function assertCurrent(epoch) {
        if (epoch !== generation) {
            throw new DOMException("Session ended", "AbortError");
        }
    }

    async function api(path, options = {}) {
        const epoch = generation;

        if (!path.startsWith("/api/") || path.startsWith("//")) {
            throw new Error("Invalid API route.");
        }

        const headers = { Accept: "application/json" };

        if (token) {
            headers.Authorization = "Bearer " + token;
        }

        if (options.body !== undefined) {
            headers["Content-Type"] = "application/json";
        }

        const response = await fetch(path, {
            method: options.method || "GET",
            headers,
            body: options.body === undefined
                ? undefined : JSON.stringify(options.body),
            credentials: "omit",
            cache: "no-store",
            redirect: "error",
            signal: AbortSignal.any([
                sessionController.signal,
                AbortSignal.timeout(15000)
            ])
        });

        assertCurrent(epoch);

        let data = null;
        const type = response.headers.get("content-type") || "";

        if (type.includes("json")) {
            data = await response.json();
        }

        assertCurrent(epoch);

        if (response.status === 401 && token) {
            logout("Session expired. Please sign in again.");
            throw new DOMException("Session ended", "AbortError");
        }

        if (!response.ok) {
            const detail = typeof data?.message === "string"
                ? data.message.slice(0, 500)
                : data?.messages && typeof data.messages === "object"
                    ? Object.values(data.messages).filter(value => typeof value === "string").join(" ").slice(0, 500)
                : "Request failed (HTTP " + response.status + ").";
            const error = new Error(detail || "Request failed (HTTP " + response.status + ").");
            error.status = response.status;
            throw error;
        }

        return data;
    }

    async function openLandlordSession(record, login = null) {
        generation++;
        sessionController.abort();
        sessionController = new AbortController();
        const epoch = generation;
        token = record.accessToken;

        try {
            const identity = await api("/api/users/me");
            assertCurrent(epoch);
            if (!window.OnlyRoomsHostCore.verifiedLandlord(identity, record.userId)) {
                throw new Error("A verified landlord account is required.");
            }
            if (record.expiresAt <= Date.now()) throw new Error("Session expired. Please sign in again.");
            if (login) hostSessionStore.write({...login, expiresIn: (record.expiresAt - Date.now()) / 1000});
            clearTimeout(expiryTimer);
            expiryTimer = setTimeout(() => {
                if (epoch === generation) logout("Session expired. Please sign in again.");
            }, Math.min(2147483647, record.expiresAt - Date.now()));
            $("logout").hidden = false;
            $("managementMenu").hidden = false;
            await hostOnboarding.authenticated(identity);
            assertCurrent(epoch);
            landlordRequests.start();
            await run(refresh);
        } catch (error) {
            if (epoch === generation) logout("Unable to confirm this session. Please sign in again.", {preserveRoute: true});
            throw error;
        }
    }

    async function authenticate(email, password, check = () => {}) {
        const epoch = generation;
        const result = await api("/api/auth/host/email/login", {method: "POST", body: {email, password}});
        assertCurrent(epoch);
        check();
        if (result?.verification && !result.login) {
            return result.verification;
        }
        if (!result?.login || result.verification) {
            throw new Error("Invalid sign-in response.");
        }
        await acceptLandlordLogin(result.login);
        return null;
    }

    async function acceptLandlordLogin(login) {
        // Validate without writing an unconfirmed bearer token to storage.
        const candidate = window.OnlyRoomsHostCore.createSessionStore().write(login);
        await openLandlordSession(candidate, login);
    }

    async function restoreLandlordSession() {
        const record = hostSessionStore.read();
        if (!record || token) return;
        hostOnboarding.setRestoring(true);
        $("loginButton").disabled = true;
        $("loginMessage").textContent = "Restoring your session…";
        try {
            await openLandlordSession(record);
        } catch (error) {
            // openLandlordSession already presents a safe sign-in state.
        } finally {
            hostOnboarding.setRestoring(false);
            $("loginButton").disabled = false;
        }
    }

    function logout(reason = "", {keepStored = false, preserveRoute = false} = {}) {
        landlordRequests.stop();
        clearTimeout(expiryTimer);
        expiryTimer = null;
        if (!keepStored) hostSessionStore.clear();
        hostOnboarding?.reset({preserveRoute});
        clearTimeout(backgroundTimer);
        backgroundTimer = null;
        backgroundRequested = false;
        backgroundEpoch = null;
        generation++;
        sessionController.abort();
        sessionController = new AbortController();

        if (stream) {
            stream.close();
            stream = null;
        }

        token = null;
        busy = false;
        ready = false;
        selectedId = "";
        properties = [];
        current = null;
        session = null;
        locationRequests = [];

        $("dashboard").hidden = true;
        $("logout").hidden = true;

        $("managementMenu").open = false;
        $("managementMenu").hidden = true;

        $("dashboardTitle").textContent = "My properties";
        $("loginView").hidden = false;
        $("propertyPanel").hidden = true;

        sessionEnabled = false;
        capabilityKnown = false;

        $("propertyCatalogue").replaceChildren();
        $("propertyFacts").replaceChildren();
        $("propertySearch").value = "";

        $("totalProperties").textContent = "0";
        $("verifiedProperties").textContent = "0";
        $("pendingProperties").textContent = "0";
        $("archivedProperties").textContent = "0";
        activeFilter = State.defaultFilter;
        catalogueInitialized = false;

        pendingVisibilityWrites.clear();
        visibilityErrors.clear();
        uncertainVisibility.clear();
        catalogueFresh = false;

        $("filterDescription").textContent = "";
        $("clearFilters").hidden = true;
        $("suspensionNotice").hidden = true;
        $("suspensionReason").textContent = "";
        $("visibilityStatus").textContent = "";

        syncFilterControls();
        propertyHistory.reset();
        $("locationHistory").replaceChildren();
        $("locationForm").reset();
        $("propertyName").textContent = "";
        $("propertyAddress").textContent = "";
        $("password").value = "";
        $("loginButton").disabled = false;
        $("loginMessage").textContent = reason;
        message("");
    }

    function syncFilterControls() {

        for (const button of $("propertyFilterControls")
                .querySelectorAll("[data-property-filter]")) {

            button.setAttribute(
                "aria-pressed",
                String(button.dataset.propertyFilter === activeFilter)
            );

            button.disabled =
                busy || pendingVisibilityWrites.size > 0;
        }
    }

    function hasPendingLocation() {

        return locationRequests.some(
            item => item.status === "PENDING"
        );
    }

    function visibleProperties() {

        return properties.filter(property =>
            State.matches(
                property,
                activeFilter,
                $("propertySearch").value
            )
        );
    }

    function syncControls() {

        hostOnboarding?.syncSelected();

        const unavailable =
            busy || pendingVisibilityWrites.size > 0 ||
            !ready || !current ||
            !sessionEnabled || !session;

        const pending = hasPendingLocation();

        syncFilterControls();

        for (const card of $("propertyCatalogue")
                .querySelectorAll(".property-select-button")) {

            card.disabled =
                busy || pendingVisibilityWrites.size > 0;
        }

        $("propertySearch").disabled =
            busy || pendingVisibilityWrites.size > 0;

        for (const toggle of $("propertyCatalogue")
                .querySelectorAll(".catalogue-switch")) {

            const property = properties.find(
                item => item.id === toggle.dataset.propertyId
            );

            toggle.disabled = !canChangeCardVisibility(property);
            toggle.title = property?.liveSession === false
                ? hostOnboarding?.activationReason() || "Toggle live visibility"
                : "Switch this property offline";
        }
        $("clearFilters").disabled = busy;

        const suspended = Boolean(current?.adminSuspended);
        const archived = Boolean(current?.archived);

        // Unknown state and suspended listings must never
        // display an actionable activation switch.
        // A suspended owner may still explicitly end an
        // existing session, but cannot switch it ON.
        $("endSuspendedSession").hidden =
            !sessionEnabled ||
            !ready ||
            !suspended ||
            archived ||
            session?.live !== true;

        $("endSuspendedSession").disabled = unavailable;

        // Keep the map mounted during background reads.
        $("locationForm").hidden = !current;

        const locationEligible = Boolean(
            sessionEnabled &&
            current &&
            session &&
            !session.live &&
            !archived &&
            !suspended &&
            !pending &&
            current.verificationStatus === "VERIFIED"
        );

        // Local map controls remain stable during
        // background reads. Submission remains guarded
        // by the picker and the authenticated API.

        window.OnlyRoomsLocationPicker?.sync(
            current,
            session,
            !unavailable,
            locationEligible,
            api
        );

        for (const button of $("propertyCatalogue")
                .querySelectorAll(".property-location-action")) {

            button.disabled =
                busy || pendingVisibilityWrites.size > 0;
        }
    }

    async function run(work) {

        if (pendingVisibilityWrites.size > 0) return;
        if (busy || !token) return;

        const epoch = generation;
        busy = true;
        syncControls();

        try {
            await work();
            assertCurrent(epoch);
        } catch (error) {
            if (epoch === generation) {
                ready = false;
                catalogueFresh = false;
                session = null;

                $("visibilityStatus").textContent =
                    "Latest server state could not be verified.";

                $("sessionStatus").textContent =
                    "State unavailable - refresh required";
                $("connectionStatus").textContent =
                    "Reconnecting";
                message(
                    error.message || "Unable to load current state.",
                    true
                );
            }
        } finally {
            if (epoch === generation) {
                busy = false;
                syncControls();
            }
        }
    }

    function date(value) {
        if (!value) return "Not recorded";
        const parsed = new Date(value);
        return Number.isNaN(parsed.getTime())
            ? "Not recorded" : parsed.toLocaleString();
    }

    function appendHistory(parent, title, description) {
        const row = document.createElement("div");
        row.className = "history-row";

        const heading = document.createElement("strong");
        heading.textContent = title;

        const detail = document.createElement("span");
        detail.textContent = description;

        row.append(heading, detail);
        parent.appendChild(row);
    }

    function renderLocations() {
        const container = $("locationHistory");
        container.replaceChildren();

        if (!locationRequests.length) {
            container.textContent = "No requests yet.";
            return;
        }

        for (const item of locationRequests) {
            appendHistory(
                container,
                String(item.status || "Unknown status"),
                [
                    item.address,
                    date(item.submittedAt),
                    item.rejectionReason
                ].filter(Boolean).join(" · ")
            );
        }
    }

    function fillLocationForm() {

        $("locationForm").reset();

        window.OnlyRoomsLocationPicker?.reset(current);
    }

    function readable(value) {

        return String(value ?? "Not specified")
            .replaceAll("_", " ");
    }

    function makeText(tag, className, value) {

        const node = document.createElement(tag);

        node.className = className;
        node.textContent = String(value ?? "");

        return node;
    }

    function createPropertyThumbnail(property) {

        const thumbnail = document.createElement("span");

        thumbnail.className = "catalogue-thumbnail";

        const fallback = makeText(
            "span",
            "catalogue-thumbnail-placeholder",
            property.propertyType === "APARTMENT"
                ? "Apartment"
                : "Hotel"
        );

        thumbnail.appendChild(fallback);

        const photos = Array.isArray(property.roomPhotos)
            ? property.roomPhotos
            : [];

        const source = photos
            .map(photo => State.previewUrl(
                typeof photo === "string"
                    ? photo
                    : photo?.url,
                window.location.origin
            ))
            .find(Boolean);

        if (!source) return thumbnail;

        const image = document.createElement("img");

        image.className = "catalogue-thumbnail-image";
        image.alt = "";
        image.loading = "lazy";
        image.decoding = "async";
        image.referrerPolicy = "no-referrer";

        image.addEventListener("load", () => {
            fallback.hidden = true;
        }, {once: true});

        image.addEventListener("error", () => {
            image.remove();
            fallback.hidden = false;
        }, {once: true});

        thumbnail.appendChild(image);

        image.src = source;

        return thumbnail;
    }

    function moderationLabel(property) {

        if (property.adminSuspended) {
            return "Suspended by Admin";
        }

        if (property.archived) return "Archived";

        if (property.verificationStatus === "PENDING") {
            return "Pending review";
        }

        if (property.verificationStatus === "REJECTED") {
            return "Verification rejected";
        }

        return readable(property.verificationStatus);
    }

    let previousCatalogueSignature = null;

    function renderCatalogue() {

        propertyHistory.sync(properties, sessionEnabled && capabilityKnown, capabilityKnown);

        const signature = JSON.stringify([
            properties,
            selectedId,
            activeFilter,
            $("propertySearch").value,
            sessionEnabled,
            capabilityKnown,
            [...pendingVisibilityWrites],
            [...uncertainVisibility],
            [...visibilityErrors]
        ]);

        const catalogue = $("propertyCatalogue");

        if (signature === previousCatalogueSignature &&
            catalogue.childElementCount ===
                visibleProperties().length) {

            syncFilterControls();
            return;
        }

        previousCatalogueSignature = signature;

        const container = $("propertyCatalogue");
        const fragment = document.createDocumentFragment();

        // Dashboard totals come from the authenticated summary endpoint.
        const visible = visibleProperties();

        const titles = {
            verified: "Verified properties",
            all: "All properties",
            pending: "Pending review",
            archived: "Archived properties"
        };

        $("dashboardTitle").textContent = "My properties";

        $("propertyCount").textContent =
            visible.length +
            (visible.length === 1
                ? " property"
                : " properties");

        const hasSearch =
            Boolean($("propertySearch").value.trim());

        $("filterDescription").textContent =
            activeFilter === "verified"
                ? (hasSearch ? "Search applied" : "")
                : titles[activeFilter] + (hasSearch ? " | Search applied" : "");

        $("clearFilters").hidden =
            activeFilter === State.defaultFilter &&
            !hasSearch;

        $("clearFilters").textContent =
            activeFilter === State.defaultFilter
                ? "Clear search"
                : "Back to verified";

        syncFilterControls();

        for (const property of visible) {

            const card = document.createElement("article");

            card.className = "property-card";

            card.dataset.selected =
                String(property.id === selectedId);

            const write =
                pendingVisibilityWrites.get(property.id);

            const uncertain =
                uncertainVisibility.has(property.id);

            const displayLive = write
                ? write.requested
                : property.liveSession;

            const presentation = State.presentation(
                property,
                sessionEnabled,
                displayLive
            );

            card.classList.add(
                "tone-" + presentation.tone
            );

            // Property selection and visibility switch
            // remain independent sibling controls.

            const select = document.createElement("button");

            select.type = "button";
            select.className = "property-select-button";

            select.disabled =
                busy || pendingVisibilityWrites.size > 0;

            select.setAttribute(
                "aria-pressed",
                String(property.id === selectedId)
            );

            const metadata = document.createElement("span");

            metadata.className = "catalogue-property-meta";

            const name =
                property.propertyName || "Unnamed property";

            metadata.appendChild(
                makeText(
                    "span",
                    "property-card-title",
                    name
                )
            );

            const address = [
                property.address,
                property.city,
                property.state
            ].filter(Boolean).join(", ");

            metadata.appendChild(
                makeText(
                    "span",
                    "property-card-address",
                    address || "Location not specified"
                )
            );

            const moderation = makeText(
                "span",
                "property-state-badge " +
                    presentation.tone,
                moderationLabel(property)
            );

            metadata.appendChild(moderation);

            const locationApproved =
                State.locationAllowsActivation(property);

            const locationLabel = makeText(
                "span",
                "property-state-badge " +
                    (locationApproved ? "live" : "pending"),
                State.locationApprovalLabel(property)
            );


            if (locationApproved) {

                const ns = "http://www.w3.org/2000/svg";

                const lock = document.createElementNS(ns, "svg");

                lock.setAttribute("viewBox", "0 0 24 24");
                lock.setAttribute("aria-hidden", "true");
                lock.setAttribute("class", "verified-location-lock");
                lock.setAttribute("fill", "none");
                lock.setAttribute("stroke", "currentColor");
                lock.setAttribute("stroke-width", "2");

                const body = document.createElementNS(ns, "rect");

                body.setAttribute("x", "5");
                body.setAttribute("y", "11");
                body.setAttribute("width", "14");
                body.setAttribute("height", "10");
                body.setAttribute("rx", "2");

                const shackle = document.createElementNS(ns, "path");

                shackle.setAttribute(
                    "d",
                    "M8 11V7a4 4 0 0 1 8 0v4"
                );

                lock.append(body, shackle);

                locationLabel.replaceChildren(
                    lock,
                    document.createTextNode(
                        "Location verified"
                    )
                );

                locationLabel.classList.add(
                    "protected-location-badge"
                );

                locationLabel.title =
                    "Approval required";
            }

            metadata.appendChild(locationLabel);


            if (!locationApproved &&
                !property.archived &&
                !property.adminSuspended) {

                metadata.appendChild(
                    makeText(
                        "span",
                        "property-card-address",
                        "Location approval is required before going live."
                    )
                );
            }

            if (property.adminSuspended) {

                metadata.appendChild(
                    makeText(
                        "span",
                        "property-red-flag",
                        "Hidden from customers"
                    )
                );
            }

            if (write) {

                metadata.appendChild(
                    makeText(
                        "span",
                        "property-card-address",
                        write.requested
                            ? "Starting session..."
                            : "Ending session..."
                    )
                );

            } else if (uncertain) {

                metadata.appendChild(
                    makeText(
                        "span",
                        "property-card-address",
                        "Checking server state..."
                    )
                );

            } else if (sessionEnabled &&
                typeof property.liveSession === "boolean") {

                metadata.appendChild(
                    makeText(
                        "span",
                        "catalogue-live-state",
                        property.liveSession
                            ? "Session ON"
                            : "Session OFF"
                    )
                );
            }

            metadata.appendChild(
                makeText(
                    "span",
                    "property-card-footer",
                    property.id === selectedId
                        ? "Selected property"
                        : "View property details"
                )
            );

            select.append(
                createPropertyThumbnail(property),
                metadata
            );

            async function selectProperty(focusLocation) {

                if (busy ||
                    pendingVisibilityWrites.size > 0) return;

                if (focusLocation &&
                    ready &&
                    selectedId === property.id &&
                    current?.id === property.id) {

                    window.OnlyRoomsLocationPicker?.focus();
                    return;
                }

                selectedId = property.id;
                current = null;
                session = null;
                ready = false;

                message("");
                renderCatalogue();

                await run(async () => {

                    await loadProperty(true);

                    if (!focusLocation &&
                        window.innerWidth <= 900) {

                        $("propertyPanel").scrollIntoView({
                            behavior: window.matchMedia(
                                "(prefers-reduced-motion: reduce)"
                            ).matches ? "auto" : "smooth",
                            block: "start"
                        });
                    }
                });

                if (focusLocation &&
                    ready &&
                    selectedId === property.id &&
                    current?.id === property.id) {

                    window.OnlyRoomsLocationPicker?.focus();
                }
            }

            select.addEventListener(
                "click", () => void selectProperty(false)
            );

            const controls = document.createElement("div");

            controls.className = "property-card-actions";

            const locationAction = document.createElement("button");

            locationAction.type = "button";

            locationAction.className =
                "property-location-action";

            locationAction.title =
                "View property location and request a change";

            locationAction.setAttribute(
                "aria-label",
                "Manage location for " +
                    (property.propertyName || "property")
            );

            locationAction.disabled =
                busy || pendingVisibilityWrites.size > 0;

            const ns = "http://www.w3.org/2000/svg";

            const pin = document.createElementNS(ns, "svg");

            pin.setAttribute("viewBox", "0 0 24 24");
            pin.setAttribute("fill", "none");
            pin.setAttribute("stroke", "currentColor");
            pin.setAttribute("stroke-width", "1.8");
            pin.setAttribute("aria-hidden", "true");

            const outline = document.createElementNS(ns, "path");

            outline.setAttribute(
                "d",
                "M20 10c0 6-8 12-8 12S4 16 4 10a8 8 0 1 1 16 0Z"
            );

            const centre = document.createElementNS(ns, "circle");

            centre.setAttribute("cx", "12");
            centre.setAttribute("cy", "10");
            centre.setAttribute("r", "2.5");

            pin.append(outline, centre);
            locationAction.appendChild(pin);

            locationAction.addEventListener("click", event => {

                event.stopPropagation();

                void selectProperty(true);
            });

            controls.append(
                createCardVisibilitySwitch(property),
                locationAction
            );

            card.append(select, controls);

            if (visibilityErrors.has(property.id)) {

                const error = makeText(
                    "p",
                    "card-visibility-error",
                    visibilityErrors.get(property.id)
                );

                error.setAttribute("role", "status");

                card.appendChild(error);
            }

            fragment.appendChild(card);
        }

        container.replaceChildren(fragment);

        $("catalogueEmpty").hidden =
            visible.length !== 0;
    }

    function clearSelection() {

        selectedId = "";
        current = null;
        session = null;
        locationRequests = [];
        ready = false;

        $("propertyPanel").hidden = true;
        $("propertyFacts").replaceChildren();
        $("locationHistory").replaceChildren();
        $("locationForm").reset();
        $("suspensionReason").textContent = "";
    }

    function applyFilters() {

        if (busy) return;

        const visible = visibleProperties();

        // Never retain an actionable selected property
        // outside the currently displayed catalogue.
        if (!visible.some(
                property => property.id === selectedId)) {

            clearSelection();
        }

        renderCatalogue();
        syncControls();
    }

    function renderFacts(property) {

        const parent = $("propertyFacts");

        const stayModes = [
            property.hourlyStayAvailable ? "Hourly" : "",
            property.dailyStayAvailable ? "Daily" : ""
        ].filter(Boolean).join(" / ");

        const facts = [
            ["Property type", readable(property.propertyType)],
            ["Verification", readable(property.verificationStatus)],
            ["Location verification", State.locationApprovalLabel(property)],
            ["Property status", readable(property.status)],
            ["Availability", readable(property.availabilityStatus)],
            ["Stay types", stayModes || "Not specified"],
            ["Nightly price", property.nightlyPrice ?? "Not specified"],
            ["City", property.city || "Not specified"],
            ["Postal code", property.postalCode || "Not specified"]
        ];

        const fragment = document.createDocumentFragment();

        for (const [label, value] of facts) {

            const row = document.createElement("div");
            row.className = "property-fact";

            row.append(
                makeText("span", "property-fact-label", label),
                makeText("span", "property-fact-value", value)
            );

            fragment.appendChild(row);
        }

        parent.replaceChildren(fragment);
    }

    function renderPropertyDetails(property) {

        $("propertyName").textContent =
            property.propertyName || "Property";

        $("propertyAddress").textContent = [
            property.address,
            property.city,
            property.state
        ].filter(Boolean).join(", ");

        $("verificationStatus").textContent =
            property.archived ? "Archived property" : "";

        $("suspensionNotice").hidden =
            !property.adminSuspended;

        $("suspensionReason").textContent =
            property.adminSuspended
                ? property.adminSuspensionReason ||
                    "Contact the administrator for further information."
                : "";

        renderFacts(property);

        $("propertyPanel").hidden = false;
    }

    function updateCatalogueRecord(property) {

        properties = properties.map(item =>
            item.id === property.id ? property : item
        );

        renderCatalogue();
    }

    function renderSessionState() {

        if (!sessionEnabled || !session) {

            $("sessionStatus").textContent =
                capabilityKnown && !sessionEnabled
                    ? "Live Session is not enabled"
                    : "Live Session state unavailable";

            $("sessionStatus").className =
                "session-status unavailable";

            $("visibilityStatus").textContent =
                !sessionEnabled && capabilityKnown
                    ? "Existing property visibility rules remain in effect."
                    : "Unable to confirm current session visibility.";

            return;
        }

        $("sessionStatus").textContent =
            current.adminSuspended
                ? "Suspended by Admin"
                : current.archived
                    ? "Archived"
                    : session.live
                        ? "LIVE SESSION ON"
                        : "OFFLINE";

        $("sessionStatus").className =
            "session-status " +
            (current.adminSuspended
                ? "offline"
                : session.live ? "live" : "offline");

        $("visibilityStatus").textContent =
            State.visibility(
                current,
                session.live,
                hasPendingLocation()
            );

        $("activityStatus").textContent =
            session.activityPending
                ? "Activity history is synchronizing."
                : "Updated: " + date(session.updatedAt);
    }

    function sameServerSnapshot(previous, next) {

        return JSON.stringify(previous) ===
            JSON.stringify(next);
    }

    function setChangedText(id, value) {

        const element = $(id);

        if (element.textContent !== value) {
            element.textContent = value;
        }
    }

    async function loadProperty(resetForm = false) {

        if (!selectedId) {
            clearSelection();
            return;
        }

        const epoch = generation;
        const id = selectedId;
        const path = propertyPath(id);

        const previousProperty = current;
        const previousSession = session;
        const previousLocations = locationRequests;
        const wasReady = ready;

        const initialLoad =
            resetForm ||
            !previousProperty ||
            previousProperty.id !== id;

        // Only an explicit selection or form reset
        // requires the initial loading state.
        if (initialLoad) {
            ready = false;
        }

        // Retrieve authoritative data without
        // clearing the existing visible interface.

        const property = await api(path);

        assertCurrent(epoch);

        if (selectedId !== id) return;

        if (property?.id !== id) {
            throw new Error("Invalid property response.");
        }

        const locations = await api(
            path + "/location-change-requests"
        );

        assertCurrent(epoch);

        if (selectedId !== id) return;

        if (!Array.isArray(locations)) {
            throw new Error(
                "Invalid location request history."
            );
        }

        let state = null;

        if (sessionEnabled) {

            state = await api(path + "/live-session");

            assertCurrent(epoch);

            if (selectedId !== id) return;

            if (state?.propertyId !== id ||
                typeof state.live !== "boolean") {

                throw new Error(
                    "Invalid Live Session response."
                );
            }

            if (state.property &&
                state.property.id !== id) {

                throw new Error(
                    "Invalid session property snapshot."
                );
            }
        }

        // Reconcile the complete confirmed snapshot.

        const nextProperty = state
            ? {
                ...property,
                ...(state.property || {}),
                liveSession: state.live
            }
            : property;

        const propertyChanged =
            initialLoad ||
            !wasReady ||
            !sameServerSnapshot(
                previousProperty, nextProperty
            );

        const locationsChanged =
            initialLoad ||
            !wasReady ||
            !sameServerSnapshot(
                previousLocations, locations
            );

        const sessionChanged =
            initialLoad ||
            !wasReady ||
            !sameServerSnapshot(
                previousSession, state
            );

        current = nextProperty;
        session = state;
        locationRequests = locations;

        updateCatalogueRecord(current);

        if (!visibleProperties().some(
                item => item.id === selectedId)) {

            clearSelection();
            renderCatalogue();
            return;
        }

        // Never rebuild unchanged property details.

        if (propertyChanged) {
            renderPropertyDetails(current);
        }

        // Preserve the map, pin and reason during
        // ordinary background synchronization.

        if (initialLoad) {

            setChangedText("activityStatus", "");

            fillLocationForm();
        }

        if (locationsChanged) {
            renderLocations();
        }

        const pending = hasPendingLocation();

        if (!sessionEnabled) {

            if (initialLoad || previousSession || !wasReady) {
                setChangedText("activityStatus", "");
            }

            setChangedText(
                "locationStatus",
                pending
                    ? "Location approval pending"
                    : "Registered location shown above."
            );

            if (propertyChanged ||
                locationsChanged ||
                sessionChanged) {

                renderSessionState();
            }

            ready = true;

            setChangedText(
                "connectionStatus",
                capabilityKnown
                    ? "Connected"
                    : "Limited connection"
            );

            return;
        }

        setChangedText(
            "locationStatus",
            state.live
                ? "Switch OFF to change location."
                : pending
                    ? "Location approval pending"
                    : "Approval required"
        );

        if (propertyChanged ||
            locationsChanged ||
            sessionChanged) {

            renderSessionState();
        }

        assertCurrent(epoch);

        if (selectedId !== id) return;

        ready = true;

        setChangedText(
            "connectionStatus",
            "Connected"
        );
    }

    async function refresh() {

        const epoch = generation;

        // The request view maintains its own owner-scoped count. Background
        // checks need not fetch a hidden catalogue, map or property details.
        // Explicit initial loads and save reconciliation still run below.
        if (isBackgroundRead() && $("dashboard").hidden) {
            lastRefresh = Date.now();
            await hostOnboarding?.refresh();
            return;
        }

        // Prevent mutation while authoritative data is loading.
        catalogueFresh = false;
        lastRefresh = Date.now();

        const data = await api(
            "/api/landlord/properties"
        );

        assertCurrent(epoch);

        properties = window.OnlyRoomsLandlordRequests.catalogue(data);

        const previousId = selectedId;

        const visible = visibleProperties();

        if (!catalogueInitialized) {

            selectedId = visible[0]?.id || "";
            catalogueInitialized = true;

        } else if (!visible.some(
                item => item.id === selectedId)) {

            clearSelection();
        }

        // The catalogue remains available even if
        // capability detection temporarily fails.
        // Retain the last confirmed capability until
        // the current capability request completes.

        if (
            !isBackgroundRead() ||
            !capabilityKnown ||
            capabilityCheckedEpoch !== epoch ||
            Date.now() - capabilityCheckedAt >=
                CAPABILITY_CACHE_MS
        ) {

            try {

                const capabilities = await api(
                    "/api/properties/session-capabilities"
                );

                if (typeof capabilities?.liveSessionEnabled
                        !== "boolean") {

                    throw new Error(
                        "Invalid capability response."
                    );
                }

                sessionEnabled =
                    capabilities.liveSessionEnabled;

                capabilityKnown = true;
                capabilityCheckedAt = Date.now();
                capabilityCheckedEpoch = epoch;

            } catch (error) {

                // Never swallow logout or account changes.
                assertCurrent(epoch);

                sessionEnabled = false;
                capabilityKnown = false;
            }
        }

        assertCurrent(epoch);

        if (sessionEnabled && !stream) {
            startStream();
        }

        if (!sessionEnabled && stream) {
            stream.close();
            stream = null;
        }

        // Render immediately only during
        // initial loading or a changed selection.
        if (!ready || previousId !== selectedId) {
            renderCatalogue();
        }

        const selectedSnapshot = properties.find(
            item => item.id === selectedId
        );

        const needsDetails =
            !isBackgroundRead() ||
            !ready ||
            !selectedId ||
            previousId !== selectedId ||
            current?.id !== selectedId ||
            !sameServerSnapshot(current, selectedSnapshot) ||
            Boolean(session) !== sessionEnabled ||
            uncertainVisibility.size > 0 ||
            detailCheckedEpoch !== epoch ||
            Date.now() - detailCheckedAt >=
                DETAIL_REVALIDATE_MS;

        if (needsDetails) {

            await loadProperty(
                previousId !== selectedId
            );

            assertCurrent(epoch);

            detailCheckedEpoch = epoch;
            detailCheckedAt = Date.now();
        }

        assertCurrent(epoch);

        lastRefresh = Date.now();

        catalogueFresh = capabilityKnown;

        for (const id of uncertainVisibility) {

            const property = properties.find(
                item => item.id === id
            );

            if (!property) {
                uncertainVisibility.delete(id);
                visibilityErrors.delete(id);
                continue;
            }

            if (capabilityKnown &&
                sessionEnabled &&
                typeof property.liveSession === "boolean") {

                const error = visibilityErrors.get(id);

                if (error) {
                    visibilityErrors.set(
                        id,
                        error + " Server confirms: " +
                        (property.liveSession ? "ON." : "OFF.")
                    );
                }

                uncertainVisibility.delete(id);
            }
        }

        // Render only after reconciliation is complete. Only an expanded
        // property history is revalidated, on the existing refresh schedule.
        renderCatalogue();
        void propertyHistory.refresh();

        if (!selectedId) {
            $("connectionStatus").textContent = "Connected";
        }

        if ($("message").classList.contains("error")) {
            message("");
        }

        // Reuse the existing refresh lifecycle for host review state. The
        // onboarding module coalesces reads and leaves form drafts untouched.
        await hostOnboarding?.refresh();
    }

    function startStream() {
        if (stream) stream.close();

        if (typeof EventSource !== "function") return;

        stream = new EventSource("/api/public/discovery-events");

        stream.addEventListener("refresh", () => {
            hostOnboarding?.invalidate();
            landlordRequests.refresh();
            requestBackgroundRefresh();
        });

        stream.onerror = () => {
            $("connectionStatus").textContent =
                "Periodic refresh active";
        };
    }

    $("logout").addEventListener("click", () => logout());

    document.addEventListener("click", event => {

        const menu = $("managementMenu");

        if (menu.open && !menu.contains(event.target)) {
            menu.open = false;
        }
    });

    document.addEventListener("keydown", event => {

        const menu = $("managementMenu");

        if (event.key === "Escape" && menu.open) {

            menu.open = false;
            menu.querySelector("summary").focus();
        }
    });

    $("propertySearch").addEventListener(
        "input",
        applyFilters
    );

    $("myPropertiesLink").addEventListener("click", event => {
        if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey || event.button > 0) return;
        activeFilter = State.defaultFilter;
        $("propertySearch").value = "";
        applyFilters();
    });

    $("propertyFilterControls").addEventListener(
        "click",
        event => {

            const button = event.target.closest(
                "[data-property-filter]"
            );

            if (!button || busy) return;

            activeFilter = button.dataset.propertyFilter;

            $("propertySearch").value = "";

            $("managementMenu").open = false;

            applyFilters();
            hostOnboarding?.navigate("properties");
        }
    );

    $("clearFilters").addEventListener(
        "click",
        () => {

            if (busy) return;

            activeFilter = State.defaultFilter;

            $("propertySearch").value = "";

            applyFilters();
        }
    );

    function canChangeCardVisibility(property) {

        if (!token || !sessionEnabled ||
            !catalogueFresh || busy || !property ||
            pendingVisibilityWrites.has(property.id) ||
            uncertainVisibility.has(property.id) ||
            typeof property.liveSession !== "boolean" ||
            property.archived ||
            property.adminSuspended) {

            return false;
        }

        // Owners can end existing sessions even if the
        // property's verification subsequently changed.
        if (property.liveSession) return true;

        return property.verificationStatus === "VERIFIED" &&
            property.status === "ACTIVE" &&
            hostOnboarding?.canActivate() === true &&
            State.locationAllowsActivation(property);
    }

    function createCardVisibilitySwitch(property) {

        const wrapper = document.createElement("span");
        wrapper.className = "card-switch-control";

        const pending =
            pendingVisibilityWrites.get(property.id);

        const live = pending
            ? pending.requested
            : property.liveSession;

        const known =
            sessionEnabled &&
            typeof live === "boolean";

        const toggle = document.createElement("button");

        toggle.type = "button";
        toggle.className = "catalogue-switch";
        toggle.dataset.propertyId = property.id;

        toggle.setAttribute("role", "switch");

        toggle.setAttribute(
            "aria-label",
            "Live visibility for " +
                (property.propertyName || "property")
        );

        toggle.setAttribute(
            "aria-checked",
            String(known && live)
        );

        toggle.setAttribute(
            "aria-busy",
            String(Boolean(pending))
        );

        toggle.disabled =
            !canChangeCardVisibility(property);
        toggle.title = property.liveSession === false
            ? hostOnboarding?.activationReason() || "Toggle live visibility"
            : "Switch this property offline";

        const knob = document.createElement("span");
        knob.className = "catalogue-switch-knob";

        toggle.appendChild(knob);

        toggle.addEventListener("click", event => {

            event.stopPropagation();

            void changeCardVisibility(
                property.id,
                !property.liveSession
            );
        });

        let label = capabilityKnown
            ? "Disabled"
            : "Checking...";

        if (property.archived) {

            label = "Archived";

        } else if (property.adminSuspended) {

            label = "Restricted";

        } else if (pending) {
            label = "Saving...";
        } else if (uncertainVisibility.has(property.id)) {
            label = "Checking...";
        } else if (known) {
            label = live ? "ON" : "OFF";
        }

        wrapper.append(
            toggle,
            makeText("span", "card-switch-label", label)
        );

        return wrapper;
    }

    let visibilityChannel = null;

    try {
        if (typeof BroadcastChannel === "function") {
            visibilityChannel = new BroadcastChannel(
                "onlyrooms-discovery-refresh"
            );
        }
    } catch {
        // Existing polling remains available.
    }

    function notifyVisibilityChanged() {
        try {
            visibilityChannel?.postMessage("refresh");
        } catch {
            // Notification failure must not invalidate
            // a successful database mutation.
        }
    }

    function applyConfirmedVisibility(id, result) {

        if (result?.propertyId !== id ||
            typeof result.live !== "boolean") {

            throw new Error("Invalid session response.");
        }

        const snapshot = result.property;

        if (snapshot && snapshot.id !== id) {
            throw new Error("Property response mismatch.");
        }

        properties = properties.map(item =>
            item.id === id
                ? {
                    ...item,
                    ...(snapshot || {}),
                    liveSession: result.live
                }
                : item
        );

        if (selectedId === id && current) {

            current = {
                ...current,
                ...(snapshot || {}),
                liveSession: result.live
            };

            session = result;

            renderPropertyDetails(current);
            renderSessionState();
        }
    }

    async function changeCardVisibility(
            id, requested, allowSuspendedOff = false) {

        const property = properties.find(
            item => item.id === id
        );

        const emergencyOff =
            allowSuspendedOff &&
            property?.adminSuspended &&
            !property.archived &&
            property.liveSession === true &&
            requested === false &&
            sessionEnabled &&
            catalogueFresh &&
            !busy &&
            !pendingVisibilityWrites.has(id) &&
            !uncertainVisibility.has(id);

        if (!canChangeCardVisibility(property) &&
            !emergencyOff) return;

        if (requested === property.liveSession) return;

        const epoch = generation;

        visibilityErrors.delete(id);

        pendingVisibilityWrites.set(id, {
            requested,
            previous: property.liveSession
        });
        propertyHistory.invalidate(id);

        renderCatalogue();
        syncControls();

        try {

            const result = await api(
                propertyPath(id) + "/live-session",
                {
                    method: "PATCH",
                    body: {live: requested}
                }
            );

            assertCurrent(epoch);

            applyConfirmedVisibility(id, result);
            notifyVisibilityChanged();

            uncertainVisibility.delete(id);
            visibilityErrors.delete(id);

        } catch (error) {

            if (epoch !== generation) return;

            const reason =
                error.message || "Visibility update failed.";

            // Restore the last confirmed display.
            pendingVisibilityWrites.set(id, {
                requested: property.liveSession,
                previous: property.liveSession
            });

            uncertainVisibility.add(id);

            visibilityErrors.set(id, reason);

            renderCatalogue();
            syncControls();

            try {

                // Reconcile only the affected property.
                // Never retry a possibly committed mutation.
                const confirmed = await api(
                    propertyPath(id) + "/live-session"
                );

                assertCurrent(epoch);

                applyConfirmedVisibility(id, confirmed);

                uncertainVisibility.delete(id);

                visibilityErrors.set(
                    id,
                    reason + " Server confirms: " +
                        (confirmed.live ? "ON." : "OFF.")
                );

            } catch (reconciliationError) {

                if (epoch !== generation) return;

                visibilityErrors.set(
                    id,
                    reason +
                    " Current state requires reconciliation."
                );

                if (selectedId === id) {
                    session = null;

                    $("sessionStatus").textContent =
                        "Checking current server state...";
                }
            }

        } finally {

            if (epoch === generation) {

                // Always release this property's request lock.
                pendingVisibilityWrites.delete(id);

                if (pendingVisibilityWrites.size === 0) {

                    lastRefresh =
                        uncertainVisibility.size > 0
                            ? 0
                            : Date.now();
                }

                renderCatalogue();
                syncControls();
                void propertyHistory.refresh();
            }
        }
    }

    function changeSession(requested) {

        if (!selectedId) return;

        void changeCardVisibility(
            selectedId,
            requested,
            !requested
        );
    }

    $("endSuspendedSession").addEventListener(
        "click",
        () => changeSession(false)
    );

    $("locationForm").addEventListener("submit", event => {
        event.preventDefault();

        if (!ready || !session || session.live ||
            busy || pendingVisibilityWrites.size > 0 ||
            $("locationForm").hidden) return;

        const proposed =
            window.OnlyRoomsLocationPicker?.getProposal(selectedId);

        if (!proposed) {

            message(
                "Choose a complete proposed map location first.",
                true
            );

            return;
        }

        const form = new FormData(event.currentTarget);

        const payload = {
            ...proposed,
            reason: String(form.get("reason") ?? "").trim()
        };

        if (!Number.isFinite(payload.latitude) ||
            !Number.isFinite(payload.longitude) ||
            payload.latitude < -90 || payload.latitude > 90 ||
            payload.longitude < -180 || payload.longitude > 180 ||
            payload.reason.length < 5 ||
            !payload.address || !payload.city ||
            !payload.state || !payload.postalCode) {
            message("Check the proposed location and reason.", true);
            return;
        }

        void run(async () => {

            const picker = window.OnlyRoomsLocationPicker;

            picker?.setSubmitting(true);

            try {

                await api(
                    propertyPath(selectedId) + "/location-change-requests",
                    { method: "POST", body: payload }
                );

                await loadProperty(true);

                message("Location change request submitted.");

            } finally {
                picker?.setSubmitting(false);
            }
        });
    });

    // Fallback polling does not depend on the SSE connection.
    setInterval(() => {

        if (token && !document.hidden &&
            Date.now() - lastRefresh >=
                REFRESH_FALLBACK_MS) {

            requestBackgroundRefresh();
        }

    }, REFRESH_FALLBACK_MS);

    document.addEventListener("visibilitychange", () => {

        if (token && !document.hidden) {
            requestBackgroundRefresh();
        }
    });

    hostOnboarding = window.OnlyRoomsHostOnboarding.create({
        api,
        authenticate,
        acceptLogin: acceptLandlordLogin,
        onViewChange: (view, focus) => {
            const previousView = activeHostView;
            activeHostView = view;
            landlordRequests.setView(view, focus);
            if (view === "properties" && previousView !== view && catalogueInitialized) {
                catalogueFresh = false;
                lastRefresh = 0;
                backgroundNextAt = 0;
                requestBackgroundRefresh();
            }
        },
        getSelectedProperty: () => current,
        onProfileChanged: () => syncControls(),
        reconcileProperties: async () => {
            const data = await api("/api/landlord/properties");
            properties = window.OnlyRoomsLandlordRequests.catalogue(data);
            activeFilter = "all";
            $("propertySearch").value = "";
            clearSelection();
            renderCatalogue();
            syncControls();
            requestBackgroundRefresh();
        },
        onPropertySaved: async (property, action) => {
            landlordRequests.refresh();
            properties = properties.filter(item => item.id !== property.id);
            properties.unshift(property);
            activeFilter = "pending";
            $("propertySearch").value = "";
            selectedId = property.id;
            current = property;
            session = null;
            ready = false;
            renderCatalogue();
            syncControls();
            await run(refresh);
            requestBackgroundRefresh();
            message(action === "created" ? "Property submitted for review." : "Property changes submitted for review.");
        }
    });

    // A reload closes connections but keeps this tab's expiry-bound session.
    // Explicit Sign out and server authentication failures clear it.
    window.addEventListener("pagehide", () => logout("", {keepStored: true, preserveRoute: true}));
    window.addEventListener("pageshow", event => {
        if (event.persisted) void restoreLandlordSession();
    });
    void restoreLandlordSession();

})();
