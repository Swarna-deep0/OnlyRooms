(function () {
    "use strict";

    const fields = [
        "address", "city", "state", "postalCode",
        "latitude", "longitude"
    ];

    const clean = value =>
        typeof value === "string" ? value.trim() : "";

    function validPoint(lng, lat) {

        return Number.isFinite(lng) &&
            Number.isFinite(lat) &&
            lng >= -180 && lng <= 180 &&
            lat >= -90 && lat <= 90;
    }

    const SAME_LOCATION_METRES = 5;
    const EARTH_RADIUS_METRES = 6371008.8;

    function isSameRegisteredLocation(property, lng, lat) {

        if (!property ||
            !validPoint(property.longitude, property.latitude) ||
            !validPoint(lng, lat)) {

            return false;
        }

        const radians = degrees =>
            degrees * Math.PI / 180;

        const lat1 = radians(property.latitude);
        const lat2 = radians(lat);

        const deltaLat =
            radians(lat - property.latitude);

        const deltaLon =
            radians(lng - property.longitude);

        const sinLat = Math.sin(deltaLat / 2);
        const sinLon = Math.sin(deltaLon / 2);

        const a = Math.max(0, Math.min(1,
            sinLat * sinLat +
            Math.cos(lat1) * Math.cos(lat2) *
            sinLon * sinLon
        ));

        const distance =
            2 * EARTH_RADIUS_METRES *
            Math.asin(Math.sqrt(a));

        return distance <= SAME_LOCATION_METRES;
    }

    function displayCoordinate(value) {

        return Number.isFinite(value)
            ? value.toFixed(5)
            : "";
    }

    function normalizeLocation(feature, lng, lat) {

        if (!validPoint(lng, lat)) return null;

        const p = feature?.properties || {};
        const a = p.address || {};

        const street = [
            clean(p.housenumber || a.house_number),
            clean(p.street || a.road ||
                a.pedestrian || a.residential)
        ].filter(Boolean).join(" ");

        const address = [...new Set([
            clean(p.name),
            street,
            clean(p.district ||
                a.neighbourhood || a.suburb)
        ].filter(Boolean))].join(", ");

        return {
            address,
            city: clean(p.city || a.city ||
                p.town || a.town ||
                p.village || a.village ||
                p.municipality || a.municipality),
            state: clean(p.state || a.state),
            postalCode: clean(p.postcode || a.postcode),
            latitude: lat,
            longitude: lng
        };
    }

    function completeLocation(value) {

        if (!value ||
            !validPoint(value.longitude, value.latitude)) {
            return false;
        }

        const limits = {
            address: 300,
            city: 100,
            state: 100,
            postalCode: 12
        };

        return Object.entries(limits).every(
            ([name, maximum]) => {
                const text = clean(value[name]);

                return text.length > 0 &&
                    text.length <= maximum;
            }
        );
    }

    // Independently testable address normalization.
    if (typeof module === "object" && module.exports) {

        module.exports = {
            validPoint,
            normalizeLocation,
            completeLocation,
            isSameRegisteredLocation
        };

        return;
    }

    const $ = id => document.getElementById(id);

    const form = $("locationForm");
    const workspace = $("locationMapWorkspace");
    const status = $("locationMapStatus");

    let property = null;
    let propertyKey = "";
    let proposal = null;

    let map = null;
    let currentMarker = null;
    let proposedMarker = null;

    let mapLoaded = false;
    let writable = false;
    let editing = false;
    let submitting = false;
    let eligible = false;
    let canInteract = false;
    let mapAttempted = false;
    let mapGeneration = 0;
    let sequence = 0;

    let deviceRequest = null;
    let selectedPoint = null;
    let resolvingPoint = false;

    let lookupQueue = Promise.resolve();
    let lastLookupStarted = -Infinity;

    const LOOKUP_INTERVAL_MS = 1100;

    const manualAddressFields = [
        "address",
        "city",
        "state",
        "postalCode"
    ];
    let authenticatedLookup = null;
    let assetPromise = null;

    const MAP_JS =
        "https://unpkg.com/maplibre-gl@4.7.1/dist/maplibre-gl.js";

    const MAP_CSS =
        "https://unpkg.com/maplibre-gl@4.7.1/dist/maplibre-gl.css";

    function loadAsset(tag, url) {

        return new Promise((resolve, reject) => {

            const node = document.createElement(tag);

            let settled = false;

            function finish(ok) {

                if (settled) return;
                settled = true;

                clearTimeout(timer);

                if (ok) {
                    resolve();
                } else {
                    node.remove();
                    reject(new Error("Map assets unavailable."));
                }
            }

            const timer = setTimeout(
                () => finish(false), 15000
            );

            node.onload = () => finish(true);
            node.onerror = () => finish(false);

            if (tag === "script") {
                node.src = url;
            } else {
                node.rel = "stylesheet";
                node.href = url;
            }

            document.head.appendChild(node);
        });
    }

    function loadAssets() {

        if (!assetPromise) {

            assetPromise = Promise.all([
                window.maplibregl
                    ? Promise.resolve()
                    : loadAsset("script", MAP_JS),
                loadAsset("link", MAP_CSS)
            ]).catch(error => {
                assetPromise = null;
                throw error;
            });
        }

        return assetPromise;
    }

    function setStatus(text) {
        if (status.textContent !== text) {
            status.textContent = text;
        }
    }

    function renderMode() {

        workspace.classList.toggle("is-editing", editing);

        for (const id of [
            "locationSearchRow",
            "locationSearchResults",
            "locationEditingActions",
            "locationProposedLegend",
            "locationProposedPreview",
            "locationEditingHint",
            "locationReasonSection",
            "locationSubmit",
            "locationCancelEdit",
            "locationSubmitActions"
        ]) {

            $(id).hidden = !editing;
        }

        $("openLocationPicker").hidden =
            editing || !eligible;
    }

    function updateControls() {

        const enabled = Boolean(
            writable && property && !form.hidden
        );

        $("openLocationPicker").disabled =
            !eligible || !mapLoaded || submitting;

        $("locationCancelEdit").disabled =
            submitting;

        $("locationRetryMap").disabled =
            !property || form.hidden;

        form.elements.namedItem("reason").disabled =
            submitting;

        for (const id of [
            "locationPlaceSearch",
            "locationSearchAction"
        ]) {

            $(id).disabled =
                !enabled || !mapLoaded;
        }

        $("locationUseDevice").disabled =
            !enabled ||
            !mapLoaded ||
            resolvingPoint ||
            deviceRequest !== null;

        $("locationUseDevice").setAttribute(
            "aria-busy",
            String(deviceRequest !== null)
        );

        for (const button of
            $("locationSearchResults")
                .querySelectorAll("button")) {

            button.disabled =
                !enabled || !mapLoaded;
        }

        const manualEnabled = Boolean(
            enabled &&
            mapLoaded &&
            selectedPoint &&
            !resolvingPoint &&
            deviceRequest === null &&
            !submitting
        );

        for (const name of manualAddressFields) {

            const field =
                form.elements.namedItem(name);

            field.readOnly = !manualEnabled;
        }

        if (proposedMarker) {

            const draggable =
                enabled && mapLoaded;

            if (proposedMarker.isDraggable() !== draggable) {
                proposedMarker.setDraggable(draggable);
            }
        }

        $("locationSubmit").disabled =
            !enabled ||
            !canInteract ||
            submitting ||
            resolvingPoint ||
            deviceRequest !== null ||
            !completeLocation(proposal);
    }

    function clearProposal() {

        proposal = null;
        selectedPoint = null;
        resolvingPoint = false;

        for (const name of fields) {
            form.elements.namedItem(name).value = "";
        }

        updateControls();
    }

    function invalidate() {

        if (deviceRequest?.timer) {
            clearTimeout(deviceRequest.timer);
        }

        deviceRequest = null;

        sequence++;

        clearProposal();

        return sequence;
    }

    function destroyMap() {

        mapGeneration++;

        currentMarker?.remove();
        proposedMarker?.remove();

        currentMarker = null;
        proposedMarker = null;

        map?.remove();
        map = null;

        mapLoaded = false;
        workspace.hidden = true;
    }

    function reset(nextProperty) {

        editing = false;
        eligible = false;
        canInteract = false;
        writable = false;
        mapAttempted = false;

        invalidate();
        destroyMap();

        property = nextProperty || null;

        propertyKey = fingerprint(property);

        form.reset();

        $("locationSearchResults").replaceChildren();

        $("locationRetryMap").hidden = true;

        $("locationPlaceSearch").value = "";

        setStatus("");

        renderMode();
        updateControls();
    }

    function fingerprint(p) {

        if (!p) return "";

        return JSON.stringify([
            p.id, p.address, p.city, p.state,
            p.postalCode, p.latitude, p.longitude
        ]);
    }

    function cancelEditing() {

        editing = false;
        writable = false;

        invalidate();

        proposedMarker?.remove();
        proposedMarker = null;

        form.elements.namedItem("reason").value = "";

        $("locationPlaceSearch").value = "";
        $("locationSearchResults").replaceChildren();

        if (map && property &&
            validPoint(property.longitude, property.latitude)) {

            map.jumpTo({
                center: [property.longitude, property.latitude],
                zoom: 16
            });
        }

        setStatus("");

        renderMode();
        updateControls();
    }

    function sync(
            nextProperty, session, enabled,
            canRequest, requestApi) {

        authenticatedLookup = requestApi;

        if (fingerprint(nextProperty) !== propertyKey) {
            reset(nextProperty);
        }

        property = nextProperty || null;
        canInteract = Boolean(enabled && property);

        $("locationPickerContext").hidden = !property;

        if (!property) {
            updateControls();
            return;
        }

        // Retain the visible editor during transient reads.
        // Disable mutations until fresh state is available.
        if (canInteract) {

            eligible = Boolean(canRequest);

            if (editing && !eligible) {
                cancelEditing();
            }
        }

        writable = Boolean(
            editing && eligible && property && !submitting
        );

        const approved =
            property.locationApprovalStatus === "VERIFIED";

        const badge = $("locationCurrentBadge");

        badge.textContent = approved
            ? "Verified location"
            : "Current stored location - approval required";

        badge.className = approved
            ? "current-location-verified"
            : "current-location-pending";

        $("locationCurrentAddress").textContent = [
            property.address,
            property.city,
            property.state,
            property.postalCode
        ].filter(Boolean).join(", ");

        $("locationCurrentCoordinates").textContent =
            "Latitude: " + (property.latitude ?? "Unavailable") +
            " | Longitude: " + (property.longitude ?? "Unavailable");

        $("locationPickerRestriction").textContent =
            property.archived
                ? "Archived properties cannot request changes."
                : property.adminSuspended
                    ? "Location changes are restricted by the administrator."
                    : session?.live === true
                        ? "Switch OFF to change location."
                        : !eligible
                            ? "Location change is not currently available."
                            : "";

        renderMode();
        updateControls();

        // Initialize once per selected property.
        // Do not resize or recreate the map on every API refresh.
        if (!mapAttempted && !form.hidden) {
            void open();
        }
    }

    async function open() {

        if (!property || form.hidden) return;

        if (map && mapLoaded) return;

        if (map) destroyMap();

        mapAttempted = true;

        const key = propertyKey;
        const generation = mapGeneration;

        $("locationRetryMap").hidden = true;

        workspace.hidden = false;

        setStatus("Loading property map...");

        try {

            await loadAssets();

            if (generation !== mapGeneration ||
                key !== propertyKey ||
                form.hidden || !property) return;

            if (map) return;

            const lng = property.longitude;
            const lat = property.latitude;

            const hasCurrent = validPoint(lng, lat);

            map = new window.maplibregl.Map({
                container: "landlordLocationMap",
                style: "https://basemaps.cartocdn.com/gl/positron-gl-style/style.json",
                center: hasCurrent
                    ? [lng, lat]
                    : [78.9629, 20.5937],
                zoom: hasCurrent ? 16 : 4,
                renderWorldCopies: false
            });

            const activeMap = map;

            map.addControl(
                new window.maplibregl.NavigationControl({
                    showCompass: false,
                    showZoom: true
                }),
                "top-right"
            );

            // Do not trap the page's normal scrolling.
            map.scrollZoom.disable();

            map.on("load", () => {

                if (map !== activeMap) return;

                mapLoaded = true;

                if (hasCurrent) {

                    currentMarker =
                        new window.maplibregl.Marker({
                            color: "#15803d",
                            draggable: false
                        })
                        .setLngLat([lng, lat])
                        .addTo(map);
                }

                setStatus(
                    editing
                        ? "Select a proposed map location."
                        : ""
                );

                $("locationRetryMap").hidden = true;

                updateControls();
            });

            map.on("click", event => {

                if (!mapLoaded || !writable || form.hidden) return;

                void choose(
                    event.lngLat.lng,
                    event.lngLat.lat
                );
            });

            map.on("error", () => {

                if (map === activeMap && !mapLoaded) {

                    setStatus(
                        "Map unavailable. Use Retry loading map."
                    );

                    $("locationRetryMap").hidden = false;
                }
            });

        } catch (error) {

            if (generation === mapGeneration &&
                key === propertyKey) {

                destroyMap();

                workspace.hidden = false;

                $("locationRetryMap").hidden = false;

                setStatus(
                    "Unable to load the map. Please retry."
                );

                updateControls();
            }
        }
    }

    async function lookup(path, params, requestSequence) {

        if (typeof authenticatedLookup !== "function") {
            throw new Error("Location service unavailable.");
        }

        const endpoint = path === "/reverse"
            ? "/api/landlord/geocoding/reverse"
            : "/api/landlord/geocoding/search";

        const query = path === "/reverse"
            ? new URLSearchParams({
                lat: String(params.lat),
                lon: String(params.lon)
            })
            : new URLSearchParams({
                q: params.q
            });

        const request = lookupQueue.then(async () => {

            if (requestSequence !== sequence ||
                !property || !writable || form.hidden) {

                return null;
            }

            const delay = Math.max(
                0,
                LOOKUP_INTERVAL_MS -
                    (performance.now() - lastLookupStarted)
            );

            if (delay > 0) {

                await new Promise(resolve =>
                    setTimeout(resolve, delay)
                );
            }

            if (requestSequence !== sequence ||
                !property || !writable || form.hidden) {

                return null;
            }

            lastLookupStarted = performance.now();

            const data = await authenticatedLookup(
                endpoint + "?" + query.toString()
            );

            if (requestSequence !== sequence) {
                return null;
            }

            if (!Array.isArray(data?.features)) {
                throw new Error(
                    "Invalid location response."
                );
            }

            return data.features;
        });

        // Keep the queue usable after a failed request.
        lookupQueue = request.catch(() => {});

        return request;
    }

    async function choose(lng, lat, selectedFeature = null) {

        if (!mapLoaded || !writable || form.hidden ||
            !validPoint(lng, lat)) return;

        // Clear the previous draft and invalidate any
        // outstanding geocoding response first.
        const requestSequence = invalidate();

        if (isSameRegisteredLocation(property, lng, lat)) {

            proposedMarker?.remove();
            proposedMarker = null;

            $("locationSearchResults").replaceChildren();

            setStatus("Location unchanged.");

            updateControls();

            // Keep the registered green marker.
            // Do not request reverse geocoding.
            return;
        }

        $("locationSearchResults").replaceChildren();

        if (!proposedMarker) {

            proposedMarker =
                new window.maplibregl.Marker({
                    color: "#d97706",
                    draggable: true
                }).setLngLat([lng, lat]).addTo(map);

            proposedMarker.on("dragstart", () => {
                invalidate();
                setStatus("Move the proposed pin.");
            });

            proposedMarker.on("dragend", () => {

                const point = proposedMarker.getLngLat();

                void choose(point.lng, point.lat);
            });

        } else {

            proposedMarker.setLngLat([lng, lat]);
        }

        form.elements.namedItem("latitude").value =
            displayCoordinate(lat);

        form.elements.namedItem("longitude").value =
            displayCoordinate(lng);

        selectedPoint = {
            latitude: lat,
            longitude: lng
        };

        resolvingPoint = true;

        updateControls();

        setStatus("Detecting address...");

        try {

            const direct = normalizeLocation(
                selectedFeature, lng, lat
            );

            const results = completeLocation(direct)
                ? [selectedFeature]
                : await lookup(
                    "/reverse",
                    {lat, lon: lng, limit: 1},
                    requestSequence
                );

            if (requestSequence !== sequence || !results) {
                return;
            }

            const candidate = normalizeLocation(
                results[0], lng, lat
            );

            if (candidate) {

                for (const name of fields) {
                    form.elements.namedItem(name).value =
                        name === "latitude" ||
                        name === "longitude"
                            ? displayCoordinate(candidate[name])
                            : candidate[name] ?? "";
                }
            }

            if (!completeLocation(candidate)) {

                setStatus(
                    "Incomplete address or postal code. " +
                    "Choose a more precise map location."
                );

                return;
            }

            proposal = candidate;

            setStatus(
                "Proposed location detected. " +
                "Review the details before submitting."
            );

        } catch (error) {

            if (requestSequence === sequence) {

                setStatus(
                    error.name === "AbortError"
                        ? "Address detection timed out. Select the pin again."
                        : error.message +
                            " Select the pin again to retry."
                );
            }

        } finally {

            if (requestSequence === sequence) {

                resolvingPoint = false;

                if (!completeLocation(proposal)) {

                    setStatus(
                        "Enter or correct the address and PIN code."
                    );
                }

                updateControls();
            }
        }
    }

    function updateManualProposal() {

        if (!writable ||
            !selectedPoint ||
            resolvingPoint ||
            deviceRequest !== null ||
            submitting ||
            form.hidden) {

            return;
        }

        const candidate = {
            latitude: selectedPoint.latitude,
            longitude: selectedPoint.longitude
        };

        for (const name of manualAddressFields) {

            candidate[name] = clean(
                form.elements.namedItem(name).value
            );
        }

        if (isSameRegisteredLocation(
                property,
                candidate.longitude,
                candidate.latitude
            )) {

            proposal = null;

            setStatus("Location unchanged.");

        } else if (completeLocation(candidate)) {

            proposal = candidate;

            setStatus("Review proposed location.");

        } else {

            proposal = null;

            setStatus(
                "Complete the required address fields."
            );
        }

        updateControls();
    }

    for (const name of manualAddressFields) {

        form.elements.namedItem(name)
            .addEventListener(
                "input",
                updateManualProposal
            );
    }

    async function search() {

        if (!mapLoaded || !writable || form.hidden) return;

        const query = $("locationPlaceSearch").value.trim();

        if (!query) {

            setStatus("Enter a place or address.");
            return;
        }

        const requestSequence = invalidate();

        const container = $("locationSearchResults");

        container.replaceChildren();

        setStatus("Searching for places...");

        try {

            const results = await lookup(
                "/api/",
                {q: query, limit: 5},
                requestSequence
            );

            if (requestSequence !== sequence || !results) {
                return;
            }

            for (const feature of results) {

                const coordinates = feature.geometry?.coordinates;

                if (!Array.isArray(coordinates) ||
                    !validPoint(coordinates[0], coordinates[1])) {
                    continue;
                }

                const details = feature.properties || {};

                const label = [
                    details.name,
                    details.street,
                    details.city,
                    details.state,
                    details.country
                ].filter(Boolean).join(", ");

                const button = document.createElement("button");

                button.type = "button";
                button.textContent = details.display_name || label || "Select map location";

                button.addEventListener("click", () => {

                    if (!writable || form.hidden) return;

                    map.jumpTo({
                        center: coordinates,
                        zoom: 17
                    });

                    void choose(coordinates[0], coordinates[1], feature);
                });

                container.appendChild(button);
            }

            setStatus(container.children.length
                ? "Select a search result."
                : "No matching locations found.");

        } catch (error) {

            if (requestSequence === sequence) {
                setStatus("Location search failed. Please retry.");
            }

        } finally {
            updateControls();
        }
    }

    $("openLocationPicker").addEventListener(
        "click", () => {

            if (!eligible || submitting ||
                !mapLoaded || form.hidden) return;

            editing = true;
            writable = true;

            clearProposal();

            renderMode();
            updateControls();

            setStatus(
                "Search a place or select a proposed map pin."
            );

            $("locationPlaceSearch").focus({
                preventScroll: true
            });
        }
    );

    $("locationCancelEdit").addEventListener(
        "click", cancelEditing
    );

    $("locationRetryMap").addEventListener(
        "click", () => void open()
    );

    $("locationSearchAction").addEventListener(
        "click", () => void search()
    );

    $("locationPlaceSearch").addEventListener(
        "keydown", event => {

            if (event.key === "Enter") {
                event.preventDefault();
                void search();
            }
        }
    );



    $("locationUseDevice").addEventListener("click", () => {

        if (!mapLoaded || !map ||
            !writable || !property ||
            resolvingPoint || form.hidden ||
            deviceRequest !== null) {

            return;
        }

        if (!window.isSecureContext) {

            setStatus(
                "Location access requires a secure connection."
            );
            return;
        }

        if (!navigator.geolocation) {

            setStatus(
                "Device location is unavailable."
            );
            return;
        }

        const request = {
            sequence: ++sequence,
            propertyKey,
            timer: null
        };

        deviceRequest = request;

        updateControls();

        setStatus("Detecting location...");

        function finish() {

            if (deviceRequest !== request) {
                return false;
            }

            clearTimeout(request.timer);

            const valid =
                request.sequence === sequence &&
                request.propertyKey === propertyKey &&
                mapLoaded &&
                writable &&
                !form.hidden;

            deviceRequest = null;

            updateControls();

            return valid;
        }

        function fail(error) {

            if (!finish()) return;

            const messages = {
                1: "Allow location access in browser settings.",
                2: "Device location unavailable. Select the map manually.",
                3: "Location detection timed out. Try again."
            };

            setStatus(
                messages[error?.code] ||
                    "Unable to detect location."
            );
        }

        request.timer = setTimeout(
            () => fail({code: 3}),
            25000
        );

        try {

            navigator.geolocation.getCurrentPosition(

                position => {

                    if (!finish()) return;

                    const coords = position?.coords;

                    if (!validPoint(
                            coords?.longitude,
                            coords?.latitude
                        )) {

                        setStatus(
                            "Invalid device location."
                        );
                        return;
                    }

                    try {

                        map.jumpTo({
                            center: [
                                coords.longitude,
                                coords.latitude
                            ],
                            zoom: 17
                        });

                        const expected = sequence + 1;

                        Promise.resolve(
                            choose(
                                coords.longitude,
                                coords.latitude
                            )
                        ).then(() => {

                            if (sequence === expected &&
                                propertyKey === request.propertyKey &&
                                selectedPoint &&
                                completeLocation(proposal) &&
                                Number.isFinite(coords.accuracy)) {

                                setStatus(
                                    "Location accuracy: " +
                                    Math.ceil(coords.accuracy) +
                                    " m."
                                );
                            }

                        }).catch(() => {

                            if (propertyKey === request.propertyKey &&
                                sequence === expected) {

                                resolvingPoint = false;
                                updateControls();

                                setStatus(
                                    "Select the proposed pin again."
                                );
                            }
                        });

                    } catch (error) {

                        setStatus(
                            "Unable to display device location."
                        );
                    }
                },

                fail,

                {
                    enableHighAccuracy: true,
                    maximumAge: 0,
                    timeout: 20000
                }
            );

        } catch (error) {

            fail(error);
        }
    });

    // Clear obsolete drafts on logout or cleared selection.
    const observer = new MutationObserver(() => {

        if ($("propertyPanel").hidden && property) {
            reset(null);
        }
    });

    observer.observe($("propertyPanel"), {
        attributes: true,
        attributeFilter: ["hidden"]
    });

    window.addEventListener("pagehide", () => {
        invalidate();
        destroyMap();
    });

    if (typeof ResizeObserver === "function") {

        let previousSize = "";

        const resizeObserver = new ResizeObserver(entries => {

            const entry = entries[0];

            if (!entry) return;

            const {width, height} = entry.contentRect;

            if (width <= 0 || height <= 0) return;

            const size = width + "x" + height;

            if (size === previousSize) return;

            previousSize = size;

            if (map && mapLoaded) {
                map.resize();
            }
        });

        resizeObserver.observe($("landlordLocationMap"));
    }

    window.OnlyRoomsLocationPicker = Object.freeze({

        reset,
        sync,

        setSubmitting(value) {

            submitting = Boolean(value);

            writable = Boolean(
                editing && eligible &&
                property && !submitting
            );

            updateControls();
        },

        focus() {

            const context = $("locationMapWorkspace");

            if (!property || context.hidden) return;

            context.focus({preventScroll: true});

            context.scrollIntoView({
                behavior: window.matchMedia(
                    "(prefers-reduced-motion: reduce)"
                ).matches ? "auto" : "smooth",
                block: "start"
            });

            if (!form.hidden && !mapAttempted) {
                void open();
            }
        },

        getProposal(propertyId) {

            if (resolvingPoint ||
                deviceRequest !== null ||
                !selectedPoint) {

                return null;
            }

            if (!writable || !canInteract ||
                submitting || form.hidden ||
                property?.id !== propertyId ||
                !completeLocation(proposal) ||
                isSameRegisteredLocation(
                    property,
                    proposal?.longitude,
                    proposal?.latitude
                )) {
                return null;
            }

            return {...proposal};
        }
    });
})();
