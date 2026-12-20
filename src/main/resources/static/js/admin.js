
(() => {
    "use strict";

    const API = {
        login: "/api/auth/login",
        pending: "/api/admin/properties/pending",
        hosted: "/api/admin/properties/hosted",
        locations: "/api/admin/properties/location-change-requests/pending",
        audit: "/api/admin/audit-logs",

        approve: id =>
            `/api/admin/properties/${encodeURIComponent(id)}/approve`,

        reject: id =>
            `/api/admin/properties/${encodeURIComponent(id)}/reject`,

        suspend: id =>
            `/api/admin/properties/${encodeURIComponent(id)}/suspend`,

        restore: id =>
            `/api/admin/properties/${encodeURIComponent(id)}/restore`,

        approveLocation: id =>
            `/api/admin/properties/location-change-requests/${encodeURIComponent(id)}/approve`,

        rejectLocation: id =>
            `/api/admin/properties/location-change-requests/${encodeURIComponent(id)}/reject`
    };

    const TOKEN_KEY = "onlyrooms_admin_access_token";
    const USER_KEY = "onlyrooms_admin_identity";

    const $ = id => document.getElementById(id);

    const el = {
        loginView: $("loginView"),
        dashboardView: $("dashboardView"),
        loginForm: $("loginForm"),
        email: $("email"),
        password: $("password"),
        loginBtn: $("loginBtn"),
        loginMessage: $("loginMessage"),
        logoutBtn: $("logoutBtn"),
        identity: $("adminIdentity"),
        dashboardMessage: $("dashboardMessage"),

        pendingCount: $("pendingCount"),
        hostedCount: $("hostedCount"),
        locationCount: $("locationCount"),
        sidebarPendingCount: $("sidebarPendingCount"),
        queueLabel: $("queueLabel"),

        pendingLoading: $("pendingLoading"),
        pendingEmpty: $("pendingEmpty"),
        pendingList: $("pendingList"),

        hostedLoading: $("hostedLoading"),
        hostedEmpty: $("hostedEmpty"),
        hostedList: $("hostedList"),

        locationLoading: $("locationLoading"),
        locationEmpty: $("locationEmpty"),
        locationList: $("locationList"),

        auditLoading: $("auditLoading"),
        auditEmpty: $("auditEmpty"),
        auditList: $("auditList"),
        auditPage: $("auditPage"),
        auditPrevious: $("auditPrevious"),
        auditNext: $("auditNext"),

        pendingTab: $("pendingTab"),
        hostedTab: $("hostedTab"),
        locationTab: $("locationTab"),

        pendingPanel: $("pendingPanel"),
        hostedPanel: $("hostedPanel"),
        locationPanel: $("locationPanel"),

        openQueueBtn: $("openQueueBtn"),
        verificationSection: $("verificationSection"),

        previewDialog: $("previewDialog"),
        previewTitle: $("previewTitle"),
        previewContent: $("previewContent"),
        previewActions: $("previewActions"),

        actionDialog: $("actionDialog"),
        actionForm: $("actionForm"),
        actionTitle: $("actionTitle"),
        actionDescription: $("actionDescription"),
        actionReasonLabel: $("actionReasonLabel"),
        actionReason: $("actionReason"),
        actionMessage: $("actionMessage"),
        actionSubmit: $("actionSubmit")
    };

    // ONLYROOMS_LIVE_SYNC_V1: explicit bridge, no tokens in event payloads.
    const ownerLiveMonitoring = window.OnlyRoomsOwnerMonitor.create({
        dashboard: el.dashboardView,
        getToken: token,
        onAuthExpired: () => {
            clearSession();
            showLogin("Administrator session expired. Please sign in again.");
        },
        onPropertyChanged: () => { void loadDashboard(); }
    });

    const customerRequestInbox = window.OnlyRoomsRequestInbox.create({
        container: el.dashboardView,
        getToken: token,
        role: "ADMIN",
        onAuthExpired: () => {
            clearSession();
            showLogin("Administrator session expired. Please sign in again.");
        }
    });

    const hostApplications = window.OnlyRoomsHostApplications.create({
        container: el.dashboardView,
        getToken: token,
        onAuthExpired: () => {
            clearSession();
            showLogin("Administrator session expired. Please sign in again.");
        },
        onReviewed: () => loadAudit()
    });

    let auditPage = 0;
    let auditTotalPages = 0;
    let auditLoading = false;
    let auditRead = null;
    let auditQueuedPage = null;
    let auditSessionToken = null;
    let auditGeneration = 0;
    let activeAction = null;

    let propertyCache = new Map();

    let loading = false;
    let refreshQueued = false;
    let activeTab = "pending";

    // --------------------------------------------------
    // TAB NAVIGATION
    // --------------------------------------------------

    function setActiveTab(tab) {
        const tabs = {
            pending: [el.pendingTab, el.pendingPanel],
            hosted: [el.hostedTab, el.hostedPanel],
            location: [el.locationTab, el.locationPanel]
        };

        if (!tabs[tab]) return;

        activeTab = tab;

        Object.entries(tabs).forEach(([key, pair]) => {
            const [tabButton, panel] = pair;
            const selected = key === tab;

            tabButton.classList.toggle("active", selected);

            tabButton.setAttribute(
                "aria-selected",
                String(selected)
            );

            tabButton.tabIndex = selected ? 0 : -1;
            panel.hidden = !selected;
        });
    }

    // --------------------------------------------------
    // AUTHENTICATION
    // --------------------------------------------------

    function token() {
        return sessionStorage.getItem(TOKEN_KEY);
    }

    function clearSession() {
        sessionStorage.removeItem(TOKEN_KEY);
        sessionStorage.removeItem(USER_KEY);
        resetAuditSession();
    }

    function message(text, isError = false) {
        el.dashboardMessage.textContent = text || "";

        el.dashboardMessage.classList.toggle(
            "error",
            isError
        );

        el.dashboardMessage.hidden = !text;
    }

    function loginMessage(text) {
        el.loginMessage.textContent = text || "";
    }

    function showLogin(text = "") {
        hostApplications.stop();
        customerRequestInbox.stop();
        clearLiveMonitoring();
        el.loginView.hidden = false;
        el.dashboardView.hidden = true;
        el.logoutBtn.hidden = true;
        el.identity.hidden = true;

        loginMessage(text);
        ownerLiveMonitoring.stop();
    }

    function showDashboard() {
        el.loginView.hidden = true;
        el.dashboardView.hidden = false;
        el.logoutBtn.hidden = false;
        el.identity.hidden = false;

        el.identity.textContent =
            sessionStorage.getItem(USER_KEY) || "Administrator";

        setActiveTab(activeTab);
        ownerLiveMonitoring.start();
        customerRequestInbox.start();
        void hostApplications.start();
    }

    async function readResponse(response) {
        const type = response.headers.get("content-type") || "";

        if (type.includes("application/json")) {
            return response.json();
        }

        const body = await response.text();

        return body ? { message: body } : {};
    }

    function getError(data, fallback) {
        if (typeof data === "string" && data.trim()) {
            return data;
        }

        if (data && typeof data === "object") {
            if (data.message) return data.message;
            if (data.error) return data.error;
        }

        return fallback;
    }

    async function request(url, options = {}, isCurrentSession = null) {
        const headers = new Headers(options.headers || {});

        headers.set("Accept", "application/json");

        if (options.body) {
            headers.set("Content-Type", "application/json");
        }

        if (token()) {
            headers.set("Authorization", `Bearer ${token()}`);
        }

        const response = await fetch(url, {
            ...options,
            headers
        });

        const data = await readResponse(response);

        // An old audit response must not clear a newer administrator login.
        if (isCurrentSession && !isCurrentSession()) {
            throw Object.assign(new Error("Session changed."), {name: "AbortError"});
        }

        if (response.status === 401 || response.status === 403) {
            clearSession();

            showLogin(
                response.status === 403
                    ? "Access denied. This account does not have administrator permission."
                    : "Your session has expired. Please sign in again."
            );

            throw new Error("Authentication failed.");
        }

        if (!response.ok) {
            throw new Error(
                getError(data, `Request failed (${response.status}).`)
            );
        }

        return data;
    }

    // --------------------------------------------------
    // DOM HELPERS
    // --------------------------------------------------

    function text(parent, tag, className, value) {
        const node = document.createElement(tag);

        if (className) {
            node.className = className;
        }

        node.textContent =
            value == null ? "" : String(value);

        parent.appendChild(node);

        return node;
    }

    function button(label, className, callback) {
        const node = document.createElement("button");

        node.type = "button";
        node.className = `btn ${className || "btn-outline"}`;
        node.textContent = label;

        node.addEventListener("click", callback);

        return node;
    }

    function safeImage(value) {
        if (typeof value !== "string" || !value.trim()) {
            return null;
        }

        try {
            const url = new URL(value, window.location.origin);

            return ["http:", "https:"].includes(url.protocol)
                ? url.href
                : null;

        } catch {
            return null;
        }
    }

    function date(value) {
        if (!value) return "Not available";

        const d = new Date(value);

        return Number.isNaN(d.getTime())
            ? "Not available"
            : new Intl.DateTimeFormat("en-IN", {
                dateStyle: "medium",
                timeStyle: "short"
            }).format(d);
    }

    function price(value) {
        const amount = Number(value);

        if (!Number.isFinite(amount)) {
            return "Price not provided";
        }

        return new Intl.NumberFormat("en-IN", {
            style: "currency",
            currency: "INR",
            maximumFractionDigits: 2
        }).format(amount);
    }

    function address(item) {
        return [
            item.address,
            item.city,
            item.state,
            item.postalCode
        ]
            .filter(value =>
                value != null && String(value).trim()
            )
            .join(", ") || "Address not provided";
    }

    function stayOptions(item) {
        const values = [];

        if (item.hourlyStayAvailable === true) {
            values.push("Hourly");
        }

        if (item.dailyStayAvailable === true) {
            values.push("Daily");
        }

        return values.length
            ? values.join(" · ")
            : "Not specified";
    }

    function statusPill(value) {
        const status = String(value || "UNKNOWN").toUpperCase();

        const span = document.createElement("span");

        span.className = "status-pill";

        if (
            ["VERIFIED", "APPROVED", "COMPLETED", "RESTORED"]
                .includes(status)
        ) {
            span.classList.add("success");

        } else if (
            ["REJECTED", "FAILED", "SUSPENDED"]
                .includes(status)
        ) {
            span.classList.add("danger");
        }

        span.textContent = status.replaceAll("_", " ");

        return span;
    }

    // --------------------------------------------------
    // PROPERTY PREVIEW
    // --------------------------------------------------

    function detail(parent, label, value) {
        const field = document.createElement("div");

        field.className = "preview-field";

        text(field, "strong", "", label);
        text(field, "span", "", value || "Not provided");

        parent.appendChild(field);
    }

    function propertyDetails(item, parent) {
        const grid = document.createElement("div");

        grid.className = "preview-grid";

        detail(grid, "Property ID", item.id);
        detail(grid, "Landlord ID", item.landlordId);
        detail(grid, "Property type", item.propertyType);
        detail(grid, "Address", address(item));
        detail(grid, "Nightly price", price(item.nightlyPrice));

        detail(
            grid,
            "Hourly stay",
            item.hourlyStayAvailable ? "Available" : "Not available"
        );

        detail(
            grid,
            "Daily stay",
            item.dailyStayAvailable ? "Available" : "Not available"
        );

        detail(grid, "Verification", item.verificationStatus);
        detail(grid, "Listing status", item.status);
        detail(grid, "Availability", item.availabilityStatus);
        detail(grid, "Submitted", date(item.createdAt));

        detail(
            grid,
            "Amenities",
            Array.isArray(item.amenities)
                ? item.amenities.join(", ")
                : "Not provided"
        );

        detail(grid, "Room description", item.roomDescription);
        detail(grid, "Description", item.description);

        detail(
            grid,
            "Admin suspension",
            item.adminSuspended ? "Suspended" : "Not suspended"
        );

        parent.appendChild(grid);

        const photos = Array.isArray(item.roomPhotos)
            ? item.roomPhotos
            : [];

        photos.forEach(photo => {
            const src = safeImage(
                typeof photo === "string"
                    ? photo
                    : photo?.url
            );

            if (!src) return;

            const image = document.createElement("img");

            image.className = "record-photo";
            image.src = src;
            image.alt = "Property photo";
            image.loading = "lazy";
            image.referrerPolicy = "no-referrer";

            parent.appendChild(image);
        });
    }

    function openPreview(item, mode) {
        el.previewTitle.textContent =
            item.propertyName || "Property preview";

        el.previewContent.replaceChildren();
        el.previewActions.replaceChildren();

        propertyDetails(item, el.previewContent);

        if (mode === "pending") {
            el.previewActions.append(
                button("Reject", "btn-outline", () =>
                    openAction("reject", item.id, "property")
                ),

                button("Approve", "btn-primary", () =>
                    openAction("approve", item.id, "property")
                )
            );

        } else if (mode === "hosted" && (!item.archived || item.adminSuspended)) {
            if (item.adminSuspended) {
                el.previewActions.append(
                    button("Restore listing", "btn-primary", () =>
                        openAction("restore", item.id, "property")
                    )
                );

            } else {
                el.previewActions.append(
                    button("Suspend listing", "btn-danger", () =>
                        openAction("suspend", item.id, "property")
                    )
                );
            }
        }

        el.previewDialog.showModal();
    }

    // --------------------------------------------------
    // PROPERTY CARDS
    // --------------------------------------------------

    function propertyCard(item, mode) {
        const card = document.createElement("article");

        card.className = "record-card";

        propertyCache.set(String(item.id), item);

        const main = document.createElement("div");

        main.className = "record-main";

        const photos = Array.isArray(item.roomPhotos)
            ? item.roomPhotos
            : [];

        const imageUrl = photos.length > 0
            ? safeImage(
                typeof photos[0] === "string"
                    ? photos[0]
                    : photos[0]?.url
            )
            : null;

        if (imageUrl) {
            const image = document.createElement("img");

            image.className = "record-thumbnail";
            image.src = imageUrl;

            image.alt =
                `Photo of ${item.propertyName || "property"}`;

            image.loading = "lazy";
            image.referrerPolicy = "no-referrer";

            image.addEventListener("error", () => {
                const placeholder = document.createElement("div");

                placeholder.className =
                    "record-thumbnail-placeholder";

                placeholder.textContent = "Image unavailable";

                image.replaceWith(placeholder);

            }, { once: true });

            main.appendChild(image);

        } else {
            const placeholder = document.createElement("div");

            placeholder.className =
                "record-thumbnail-placeholder";

            placeholder.textContent = "No photo";

            main.appendChild(placeholder);
        }

        const content = document.createElement("div");

        content.className = "record-content";

        const top = document.createElement("div");

        top.className = "record-top";

        text(
            top,
            "h3",
            "record-title",
            item.propertyName || "Unnamed property"
        );

        top.appendChild(
            statusPill(
                item.adminSuspended
                    ? "SUSPENDED"
                    : item.verificationStatus
            )
        );

        content.appendChild(top);

        text(
            content,
            "p",
            "record-address",
            address(item)
        );

        const meta = document.createElement("div");

        meta.className = "record-meta";

        const propertyType =
            String(item.propertyType || "PROPERTY").toUpperCase();

        text(
            meta,
            "span",
            "meta-chip",
            ["HOTEL", "APARTMENT"].includes(propertyType)
                ? propertyType
                : "PROPERTY"
        );

        if (item.hourlyStayAvailable === true) {
            text(meta, "span", "meta-chip", "Hourly");
        }

        if (item.dailyStayAvailable === true) {
            text(meta, "span", "meta-chip", "Daily");
        }

        text(
            meta,
            "span",
            "meta-chip",
            price(item.nightlyPrice)
        );

        content.appendChild(meta);

        if (item.description) {
            text(
                content,
                "p",
                "record-description",
                item.description
            );
        }

        main.appendChild(content);
        card.appendChild(main);

        const actions = document.createElement("div");

        actions.className = "record-actions";

        actions.appendChild(
            button("Preview", "btn-outline", () =>
                openPreview(item, mode)
            )
        );

        if (mode === "pending") {
            actions.append(
                button("Reject", "btn-outline", () =>
                    openAction("reject", item.id, "property")
                ),

                button("Approve", "btn-primary", () =>
                    openAction("approve", item.id, "property")
                )
            );
        }

        if (mode === "hosted" && (!item.archived || item.adminSuspended)) {
            if (item.adminSuspended) {
                actions.appendChild(
                    button("Restore", "btn-primary", () =>
                        openAction("restore", item.id, "property")
                    )
                );

            } else {
                actions.appendChild(
                    button("Suspend", "btn-danger", () =>
                        openAction("suspend", item.id, "property")
                    )
                );
            }
        }

        card.appendChild(actions);

        if (mode === "hosted" && item.verificationStatus === "VERIFIED" &&
            item.status === "ACTIVE" && item.liveSession === false &&
            !item.archived && !item.adminSuspended) {
            actions.appendChild(button("Verify location", "btn-outline", () =>
                ownerLiveMonitoring.reviewLocation(String(item.id))
            ));
        }

        return card;
    }

    // --------------------------------------------------
    // LOCATION REQUEST CARDS
    // --------------------------------------------------

    function locationCard(item) {
        const card = document.createElement("article");

        card.className = "record-card";

        const top = document.createElement("div");

        top.className = "record-top";

        text(
            top,
            "h3",
            "record-title",
            `Property ${item.propertyId || ""}`
        );

        top.appendChild(statusPill(item.status));

        card.appendChild(top);

        text(
            card,
            "p",
            "record-address",
            address(item)
        );

        text(
            card,
            "p",
            "record-description",
            item.reason || "No reason provided"
        );

        text(
            card,
            "p",
            "audit-meta",
            `Submitted: ${date(item.submittedAt)}`
        );

        const actions = document.createElement("div");

        actions.className = "record-actions";

        actions.append(
            button("Reject", "btn-outline", () =>
                openAction("rejectLocation", item.id, "location")
            ),

            button("Approve", "btn-primary", () =>
                openAction("approveLocation", item.id, "location")
            )
        );

        card.appendChild(actions);

        return card;
    }

    // --------------------------------------------------
    // ACTION DIALOG
    // --------------------------------------------------

    function openAction(type, id, entity) {
        activeAction = { type, id, entity };

        el.actionReason.value = "";
        el.actionMessage.textContent = "";

        const settings = {
            approve: [
                "Approve property",
                "This property will be marked as verified.",
                false,
                "Approve"
            ],

            reject: [
                "Reject property",
                "Provide the reason for rejecting this property.",
                true,
                "Reject property"
            ],

            suspend: [
                "Suspend listing",
                "This will hide this property from public discovery. It will remain in the database and admin listings.",
                true,
                "Suspend listing"
            ],

            restore: [
                "Restore listing",
                "This will remove the admin suspension from this property.",
                false,
                "Restore listing"
            ],

            approveLocation: [
                "Approve location change",
                "The submitted location change will be approved.",
                false,
                "Approve request"
            ],

            rejectLocation: [
                "Reject location change",
                "Provide the reason for rejecting this location change.",
                true,
                "Reject request"
            ]
        };

        const config = settings[type];

        el.actionTitle.textContent = config[0];
        el.actionDescription.textContent = config[1];

        el.actionReasonLabel.hidden = !config[2];
        el.actionReason.hidden = !config[2];
        el.actionReason.required = config[2];

        el.actionSubmit.textContent = config[3];

        el.actionSubmit.className =
            `btn ${
                type === "suspend" || type.startsWith("reject")
                    ? "btn-danger"
                    : "btn-primary"
            }`;

        if (el.previewDialog.open) {
            el.previewDialog.close();
        }

        el.actionDialog.showModal();
    }

    // --------------------------------------------------
    // ACTION SUBMISSION
    // --------------------------------------------------

    async function submitAction(event) {
        event.preventDefault();

        if (!activeAction) return;

        const { type, id } = activeAction;

        const reason = el.actionReason.value.trim();

        const requiresReason = [
            "reject",
            "suspend",
            "rejectLocation"
        ].includes(type);

        if (
            requiresReason &&
            (reason.length < 5 || reason.length > 500)
        ) {
            el.actionMessage.textContent =
                "The reason must contain 5–500 characters.";

            return;
        }

        const calls = {
            approve: () =>
                request(API.approve(id), {
                    method: "PATCH"
                }),

            reject: () =>
                request(API.reject(id), {
                    method: "PATCH",
                    body: JSON.stringify({
                        rejectionReason: reason
                    })
                }),

            suspend: () =>
                request(API.suspend(id), {
                    method: "PATCH",
                    body: JSON.stringify({
                        reason
                    })
                }),

            restore: () =>
                request(API.restore(id), {
                    method: "PATCH"
                }),

            approveLocation: () =>
                request(API.approveLocation(id), {
                    method: "PATCH"
                }),

            rejectLocation: () =>
                request(API.rejectLocation(id), {
                    method: "PATCH",
                    body: JSON.stringify({
                        rejectionReason: reason
                    })
                })
        };

        if (!calls[type]) {
            el.actionMessage.textContent =
                "Unsupported administrative action.";

            return;
        }

        el.actionSubmit.disabled = true;
        el.actionSubmit.textContent = "Submitting…";

        try {
            await calls[type]();

            el.actionDialog.close();

            activeAction = null;

            message("Action completed successfully.");

            // Refresh every list and counter.
            // loadDashboard retains the selected tab.
            await loadDashboard();

        } catch (error) {
            if (token()) {
                el.actionMessage.textContent =
                    error.message || "The action failed.";
            }

        } finally {
            el.actionSubmit.disabled = false;
        }
    }

    // --------------------------------------------------
    // LIST LOADING
    // --------------------------------------------------

    async function loadList(
        url,
        loadingNode,
        emptyNode,
        listNode,
        renderer
    ) {
        loadingNode.hidden = false;
        emptyNode.hidden = true;

        listNode.replaceChildren();

        try {
            const data = await request(url);

            if (!Array.isArray(data)) {
                throw new Error("Unexpected list response.");
            }

            const fragment =
                document.createDocumentFragment();

            data.forEach(item => {
                if (item && item.id != null) {
                    fragment.appendChild(renderer(item));
                }
            });

            listNode.appendChild(fragment);

            emptyNode.hidden =
                listNode.childElementCount !== 0;

            return data;

        } finally {
            loadingNode.hidden = true;
        }
    }

    // --------------------------------------------------
    // AUDIT HISTORY
    // --------------------------------------------------

    function auditIsCurrent(active) {
        return auditRead === active && active.generation === auditGeneration &&
            active.token === token() && !active.controller.signal.aborted;
    }

    function resetAuditSession() {
        auditGeneration++;
        auditRead?.controller.abort();
        auditRead = null;
        auditQueuedPage = null;
        auditSessionToken = null;
        auditLoading = false;
        auditPage = 0;
        auditTotalPages = 0;
        el.auditList.replaceChildren();
        el.auditLoading.hidden = true;
        el.auditEmpty.hidden = false;
        el.auditPage.textContent = "Page 0 of 0";
        el.auditPrevious.disabled = true;
        el.auditNext.disabled = true;
    }

    function loadAudit(targetPage) {
        const nextToken = token();
        if (!nextToken) return Promise.resolve();
        if (auditSessionToken !== nextToken) {
            resetAuditSession();
            auditSessionToken = nextToken;
        }

        // An invalidation arriving during navigation keeps that requested
        // page, and many invalidations coalesce into one follow-up read.
        auditQueuedPage = targetPage ?? auditQueuedPage ?? auditRead?.page ?? auditPage;
        if (auditRead) return auditRead.promise;

        const active = {
            token: nextToken,
            generation: auditGeneration,
            controller: new AbortController(),
            page: auditQueuedPage,
            promise: null
        };
        auditRead = active;
        auditLoading = true;
        el.auditLoading.hidden = false;
        el.auditPrevious.disabled = true;
        el.auditNext.disabled = true;
        active.promise = drainAudit(active);
        return active.promise;
    }

    async function drainAudit(active) {
        let failure = null;
        try {
            while (auditIsCurrent(active) && auditQueuedPage !== null) {
                active.page = auditQueuedPage;
                auditQueuedPage = null;
                try {
                    await readAuditPage(active, active.page);
                    failure = null;
                } catch (error) {
                    if (!auditIsCurrent(active) || error.name === "AbortError") return;
                    failure = error;
                }
            }
            if (failure) throw failure;
        } finally {
            if (auditRead === active) {
                auditRead = null;
                auditLoading = false;
                el.auditLoading.hidden = true;
                el.auditPrevious.disabled = !token() || auditPage <= 0;
                el.auditNext.disabled = !token() || auditPage + 1 >= auditTotalPages;
            }
        }
    }

    async function readAuditPage(active, targetPage) {
        const data = await request(
            `${API.audit}?page=${targetPage}&size=20`,
            {signal: active.controller.signal, cache: "no-store", credentials: "omit", redirect: "error"},
            () => auditIsCurrent(active)
        );

        if (!auditIsCurrent(active)) return;

        if (
            !data ||
            !Array.isArray(data.items) ||
            !Number.isInteger(data.page) ||
            data.page !== targetPage ||
            !Number.isInteger(data.totalPages) ||
            data.totalPages < 0
        ) {
            throw new Error("Unexpected audit history response.");
        }

        const items = data.items;
        const fragment = document.createDocumentFragment();

        items.forEach(item => {
            const row = document.createElement("div");

            row.className = "audit-item";

            text(
                row,
                "div",
                "audit-title",
                `${item.action || "Action"} · ${item.outcome || "UNKNOWN"}`
            );

            text(
                row,
                "div",
                "audit-meta",
                `${item.propertyName || item.propertyId || item.requestId || "Record"} · Admin: ${item.adminId || "Not available"} · ${date(item.occurredAt)}`
            );

            if (item.reason) {
                text(
                    row,
                    "div",
                    "audit-reason",
                    item.reason
                );
            }

            if (item.details) {
                text(
                    row,
                    "div",
                    "audit-meta",
                    item.details
                );
            }

            fragment.appendChild(row);
        });

        el.auditList.replaceChildren(fragment);

        auditPage = data.page;
        auditTotalPages = data.totalPages;

        el.auditEmpty.hidden = items.length !== 0;

        el.auditPage.textContent =
            `Page ${auditTotalPages ? auditPage + 1 : 0} of ${auditTotalPages}`;
    }

    // --------------------------------------------------
    // DASHBOARD DATA SYNCHRONIZATION
    // --------------------------------------------------

    // Read-only landlord visibility monitoring.

    let monitoringPage = 0;
    let monitoringTotalPages = 0;
    let monitoringRequest = null;
    let monitoringEpoch = 0;
    let monitoringRetryAt = 0;

    function monitoringText(tag, className, value) {

        const node = document.createElement(tag);
        node.className = className;
        node.textContent = String(value);
        return node;
    }

    function monitoringPanel() {

        let panel = document.getElementById(
            "propertyLiveMonitoring"
        );

        if (panel) return panel;

        panel = document.createElement("section");

        panel.id = "propertyLiveMonitoring";
        panel.className = "live-monitoring-panel";

        const heading = monitoringText(
            "h2", "", "Live properties"
        );

        const status = monitoringText(
            "p", "live-monitoring-status",
            "Loading property states..."
        );

        status.id = "liveMonitoringStatus";

        const list = document.createElement("div");
        list.id = "liveMonitoringList";
        list.className = "live-monitoring-list";

        const navigation = document.createElement("div");
        navigation.className = "live-monitoring-navigation";

        for (const [label, step, id] of [
            ["Previous", -1, "liveMonitoringPrevious"],
            ["Next", 1, "liveMonitoringNext"]
        ]) {

            const control = monitoringText(
                "button", "btn btn-outline", label
            );

            control.type = "button";
            control.id = id;
            control.disabled = true;

            control.addEventListener("click", () => {

                const nextPage = monitoringPage + step;

                if (monitoringRequest ||
                    nextPage < 0 ||
                    nextPage >= monitoringTotalPages) return;

                monitoringPage = nextPage;

                void refreshPropertyLiveMonitoring();
            });

            navigation.appendChild(control);
        }

        panel.append(heading, status, list, navigation);

        el.dashboardView.appendChild(panel);

        return panel;
    }

    function clearLiveMonitoring() {
        ownerLiveMonitoring.stop();
    }

    async function refreshPropertyLiveMonitoring() {
        ownerLiveMonitoring.start();
    }

    let monitoringRefreshTimer = null;

    function requestImmediateMonitoringRefresh() {

        if (!token() ||
            el.dashboardView.hidden ||
            document.hidden) return;

        if (monitoringRefreshTimer !== null) return;

        monitoringRefreshTimer = setTimeout(() => {

            monitoringRefreshTimer = null;

            if (monitoringRequest) {
                requestImmediateMonitoringRefresh();
                return;
            }

            void refreshPropertyLiveMonitoring();

        }, 150);
    }

    try {

        if (
            typeof window.OnlyRoomsDiscoveryRefresh?.subscribe
                !== "function" &&
            typeof BroadcastChannel === "function"
        ) {

            const monitoringChannel =
                new BroadcastChannel(
                    "onlyrooms-discovery-refresh"
                );

            monitoringChannel.addEventListener(
                "message",
                event => {

                    if (event.data === "refresh") {
                        requestImmediateMonitoringRefresh();
                    }
                }
            );
        }

    } catch {
        // Existing polling remains available.
    }

    document.addEventListener(
        "visibilitychange",
        () => {

            if (!document.hidden &&
                typeof window.OnlyRoomsDiscoveryRefresh?.subscribe
                    !== "function") {

                requestImmediateMonitoringRefresh();
            }
        }
    );


    async function loadDashboard() {
        if (!token()) return;

        // If another refresh is running, queue one more refresh.
        if (loading) {
            refreshQueued = true;
            return;
        }

        loading = true;

        propertyCache.clear();

        try {
            const [pending, hosted, locations] =
                await Promise.all([
                    loadList(
                        API.pending,
                        el.pendingLoading,
                        el.pendingEmpty,
                        el.pendingList,
                        item => propertyCard(item, "pending")
                    ),

                    loadList(
                        API.hosted,
                        el.hostedLoading,
                        el.hostedEmpty,
                        el.hostedList,
                        item => propertyCard(item, "hosted")
                    ),

                    loadList(
                        API.locations,
                        el.locationLoading,
                        el.locationEmpty,
                        el.locationList,
                        locationCard
                    )
                ]);

            // Counts use the same server responses used to render cards.
            el.pendingCount.textContent =
                String(pending.length);

            el.hostedCount.textContent =
                String(hosted.length);

            el.locationCount.textContent =
                String(locations.length);

            el.sidebarPendingCount.textContent =
                String(pending.length);

            el.queueLabel.textContent =
                `${pending.length} pending`;

            await loadAudit();

        } catch (error) {
            if (token()) {
                message(
                    error.message || "Dashboard loading failed.",
                    true
                );
            }

        } finally {
            loading = false;

            // Do not lose an action-triggered refresh that arrived
            // while a previous dashboard request was still running.
            if (refreshQueued) {
                refreshQueued = false;
                await loadDashboard();
            }
        }
    }

    // --------------------------------------------------
    // LOGIN
    // --------------------------------------------------

    async function login(event) {
        event.preventDefault();

        const email = el.email.value.trim();
        const password = el.password.value;

        if (!email || !password) {
            loginMessage(
                "Enter your email address and password."
            );

            return;
        }

        el.loginBtn.disabled = true;
        el.loginBtn.textContent = "Signing in…";

        try {
            const response = await fetch(API.login, {
                method: "POST",

                headers: {
                    "Content-Type": "application/json",
                    "Accept": "application/json"
                },

                body: JSON.stringify({
                    email,
                    password
                })
            });

            const data = await readResponse(response);

            if (!response.ok) {
                throw new Error(
                    getError(data, "Sign in failed.")
                );
            }

            if (
                data.role !== "ADMIN" ||
                !data.accessToken
            ) {
                clearSession();

                throw new Error(
                    "Only an ADMIN account can access this dashboard."
                );
            }

            sessionStorage.setItem(
                TOKEN_KEY,
                data.accessToken
            );

            sessionStorage.setItem(
                USER_KEY,
                data.fullName || "Administrator"
            );

            el.password.value = "";

            showDashboard();

            await loadDashboard();

        } catch (error) {
            loginMessage(
                error.message || "Unable to sign in."
            );

        } finally {
            el.loginBtn.disabled = false;
            el.loginBtn.textContent = "Sign in";
        }
    }

    // --------------------------------------------------
    // LOGOUT
    // --------------------------------------------------

    function logout() {
        clearSession();

        el.loginForm.reset();

        showLogin("You have signed out.");
    }

    // --------------------------------------------------
    // EVENT HANDLERS
    // --------------------------------------------------

    el.loginForm.addEventListener(
        "submit",
        login
    );

    el.logoutBtn.addEventListener(
        "click",
        logout
    );

    el.actionForm.addEventListener(
        "submit",
        submitAction
    );

    el.auditPrevious.addEventListener(
        "click",
        async () => {
            if (!auditLoading && auditPage > 0) {
                try {
                    await loadAudit(auditPage - 1);

                } catch (error) {
                    message(error.message, true);
                }
            }
        }
    );

    el.auditNext.addEventListener(
        "click",
        async () => {
            if (!auditLoading && auditPage + 1 < auditTotalPages) {
                try {
                    await loadAudit(auditPage + 1);

                } catch (error) {
                    message(error.message, true);
                }
            }
        }
    );

    // Summary cards act as mutually exclusive tabs.
    el.pendingTab.addEventListener(
        "click",
        () => setActiveTab("pending")
    );

    el.hostedTab.addEventListener(
        "click",
        () => setActiveTab("hosted")
    );

    el.locationTab.addEventListener(
        "click",
        () => setActiveTab("location")
    );

    // Pending shortcut switches to the pending tab.
    el.openQueueBtn.addEventListener(
        "click",
        () => {
            setActiveTab("pending");

            el.verificationSection?.scrollIntoView({
                behavior: "smooth",
                block: "start"
            });
        }
    );

    // Close dialog controls.
    document.querySelectorAll("[data-close]").forEach(btn => {
        btn.addEventListener("click", () => {
            const dialog = $(btn.dataset.close);

            if (dialog?.open) {
                dialog.close();
            }
        });
    });

    // Close dialogs when the backdrop is clicked.
    [
        el.previewDialog,
        el.actionDialog
    ].forEach(dialog => {
        dialog.addEventListener("click", event => {
            if (event.target === dialog) {
                dialog.close();
            }
        });
    });

    // --------------------------------------------------
    // INITIALIZATION
    // --------------------------------------------------

    function initialize() {
        setActiveTab("pending");

        if (!token()) {
            showLogin();
            return;
        }

        showDashboard();

        loadDashboard();
    }

    initialize();

})();
