/* global maplibregl */
"use strict";

/**
 * @typedef {Object} MapLibreMarker
 * @property {function([number, number]): MapLibreMarker} setLngLat
 * @property {function(Object): MapLibreMarker} addTo
 * @property {function(): void} remove
 */

/**
 * @typedef {Object} HotelItem
 * @property {string=} id
 * @property {number|string=} nightlyPrice
 * @property {string[]=} roomPhotos
 * @property {string=} propertyName
 * @property {string=} propertyType
 * @property {string=} address
 * @property {string=} city
 * @property {string=} state
 * @property {string=} description
 * @property {string=} availabilityStatus
 * @property {number|string=} latitude
 * @property {number|string=} longitude
 */

// ==========================================
// 1. DOM ELEMENTS
// ==========================================

const mapStatus = document.getElementById("mapStatus");
const radiusSlider = document.getElementById("radiusSlider");
const radiusValue = document.getElementById("radiusValue");
const MIN_SEARCH_RADIUS_KM = 1;
const MAX_SEARCH_RADIUS_KM = 25;

// Enforce the supported range even if the static HTML still contains an old max.
radiusSlider.min = String(MIN_SEARCH_RADIUS_KM);
radiusSlider.max = String(MAX_SEARCH_RADIUS_KM);
radiusSlider.value = String(Math.min(
    MAX_SEARCH_RADIUS_KM,
    Math.max(MIN_SEARCH_RADIUS_KM, Number(radiusSlider.value) || 5)
));

// Keep the visible endpoint labels synchronized with the native range input.
const radiusLimitLabels = document.querySelector(".radius-limits");
if (radiusLimitLabels && radiusLimitLabels.children.length >= 2) {
    radiusLimitLabels.children[0].textContent = `${MIN_SEARCH_RADIUS_KM} km`;
    radiusLimitLabels.children[radiusLimitLabels.children.length - 1].textContent =
        `${MAX_SEARCH_RADIUS_KM} km`;
}
const locationSearch = document.getElementById("locationSearch");
const searchLocationBtn = document.getElementById("searchLocationBtn");
const locateMeBtn = document.getElementById("locateMeBtn");
const refreshBtn = document.getElementById("refreshBtn");
const resultsSummary = document.getElementById("resultsSummary");
const hourlyStayToggle = document.getElementById("hourlyStayToggle");
const discoveryHeading = document.getElementById("discoveryHeading");
const hotelResults = document.getElementById("hotelResults");
const hotelDetails = document.getElementById("hotelDetails");
const closeDetailsBtn = document.getElementById("closeDetailsBtn");
const previewImage = document.getElementById("previewImage");
const previewImagePlaceholder = document.getElementById("previewImagePlaceholder");
const previewPreviousBtn = document.getElementById("previewPreviousBtn");
const previewNextBtn = document.getElementById("previewNextBtn");
const previewPhotoCounter = document.getElementById("previewPhotoCounter");

const previewAvailability = document.getElementById("previewAvailability");
const previewHotelName = document.getElementById("previewHotelName");
const previewHotelType = document.getElementById("previewHotelType");
const previewHotelAddress = document.getElementById("previewHotelAddress");
const previewHotelPrice = document.getElementById("previewHotelPrice");
const previewHotelDistance = document.getElementById("previewHotelDistance");

const viewHotelDetailsBtn = document.getElementById("viewHotelDetailsBtn");

// ==========================================
// 2. CONFIGURATION AND STATE
// ==========================================

const API_URL = "/api/properties/nearby";

const DEFAULT_CENTER = [78.9629, 20.5937]; // India
const DEFAULT_ZOOM = 4;

const EARTH_RADIUS_METERS = 6371008.8;
const CIRCLE_SEGMENTS = 72;

let map;
let mapLoaded = false;
let apartmentsSelected = false;
let currentLocation = null;
let radiusKm = Number(radiusSlider.value) || 5;

/** @type {MapLibreMarker|null} */
let userMarker = null;
/** @type {MapLibreMarker[]} */
let hotelMarkers = [];

// STAGGERED MARKER REMOVAL

const hotelMarkerRecords = new Map();
const MARKER_REMOVAL_INTERVAL_MS = 300;

let markerRemovalTimer = null;
let markerRemovalGeneration = 0;
let pendingMarkerRemovalQueue = [];

// Detached visual copies are used for exit animations. The real MapLibre
// markers remain attached until their 300 ms transition has completed.
const activeMarkerExitAnimations = new Map();

// PROGRESSIVE HOTEL MARKER RENDERING


const MARKER_APPEAR_INTERVAL_MS = 500;

let markerRenderTimer = null;
let markerRenderGeneration = 0;
let pendingMarkerQueue = [];

let requestController = null;
let searchTimer = null;
let selectedHotel = null;
let selectedHotelDistance = null;
let selectedHotelMarkerElement = null;
let currentPhotoIndex = 0;

let hotelPreviewPopup = null;
let previewCloseTimer = null;
let previewPinned = false;

const appContainer = document.querySelector(".app-container");

// ==========================================
// 3. MAP INITIALIZATION
// ==========================================

map = new maplibregl.Map({
    container: "map",
    style: "https://basemaps.cartocdn.com/gl/positron-gl-style/style.json",
    center: DEFAULT_CENTER,
    zoom: DEFAULT_ZOOM
});

map.addControl(
    new maplibregl.NavigationControl(),
    "bottom-right"
);

// 3A. RESPONSIVE MAP CONTAINER RESIZE
// ==========================================

let mapResizeObserver = null;
const mapContainer = map.getContainer();
let lastMapViewport = `${mapContainer.clientWidth}:${mapContainer.clientHeight}`;

function resizeMapViewport() {
    const width = mapContainer.clientWidth;
    const height = mapContainer.clientHeight;
    const next = `${width}:${height}`;
    if (width <= 0 || height <= 0 || next === lastMapViewport) return;
    lastMapViewport = next;
    map.resize();
    if (mapLoaded && currentLocation && !hotelPreviewPopup &&
        !radiusEditPending && radiusMotionFrame === null) {
        fitMapToSearchRadius();
    }
}

if (window.ResizeObserver && mapContainer) {
    mapResizeObserver = new ResizeObserver(resizeMapViewport);
    mapResizeObserver.observe(mapContainer);
}


map.on("load", () => {
    mapLoaded = true;

    initializeRadiusCircle();

    updateRadiusDisplay();

    setMapStatus(
        "Allow location access or search for a location to find available hotels."
    );

    requestCurrentLocation();
});

map.on("error", (event) => {
    console.error("MapLibre error:", event.error || event);
});

// GeoJSON is processed by a MapLibre worker. Only expose new search results
// after the latest circle has reached the renderer, not just after setData().
map.on("sourcedata", event => {
    if (event.sourceId === "search-radius") confirmRadiusGeometry();
});

// ==========================================
// 4. MAP STATUS
// ==========================================

function setMapStatus(message) {
    if (mapStatus && mapStatus.textContent !== message) {
        mapStatus.textContent = message;
    }
}

// ==========================================
// 5. GEOGRAPHIC RADIUS CIRCLE
// ==========================================

function initializeRadiusCircle() {
    map.addSource("search-radius", {
        type: "geojson",
        data: {
            type: "FeatureCollection",
            features: []
        }
    });

    // Blue translucent circle fill
    map.addLayer({
        id: "search-radius-fill",
        type: "fill",
        source: "search-radius",
        paint: {
            "fill-color": "#4A9BDA",
            "fill-opacity": 0.14
        }
    });

    // Blue circle boundary
    map.addLayer({
        id: "search-radius-outline",
        type: "line",
        source: "search-radius",
        paint: {
            "line-color": "#4A9BDA",
            "line-width": 2,
            "line-opacity": 0.9
        }
    });
}

function createRadiusPolygon(center, radiusMeters) {
    const longitude = center[0] * Math.PI / 180;
    const latitude = center[1] * Math.PI / 180;

    const angularDistance = radiusMeters / EARTH_RADIUS_METERS;

    const coordinates = [];

    for (let i = 0; i <= CIRCLE_SEGMENTS; i++) {
        const bearing = (2 * Math.PI * i) / CIRCLE_SEGMENTS;

        const destinationLatitude = Math.asin(
            Math.sin(latitude) * Math.cos(angularDistance) +
            Math.cos(latitude) * Math.sin(angularDistance) *
            Math.cos(bearing)
        );

        const destinationLongitude = longitude + Math.atan2(
            Math.sin(bearing) *
            Math.sin(angularDistance) *
            Math.cos(latitude),

            Math.cos(angularDistance) -
            Math.sin(latitude) *
            Math.sin(destinationLatitude)
        );

        const longitudeDegrees =
            ((destinationLongitude * 180 / Math.PI + 540) % 360) - 180;

        const latitudeDegrees =
            destinationLatitude * 180 / Math.PI;

        coordinates.push([
            longitudeDegrees,
            latitudeDegrees
        ]);
    }

    return {
        type: "Feature",
        geometry: {
            type: "Polygon",
            coordinates: [coordinates]
        },
        properties: {}
    };
}

function updateRadiusCircle(visualRadiusKm = radiusKm) {
    if (!mapLoaded || !currentLocation) {
        return false;
    }

    const source = map.getSource("search-radius");

    if (!source) {
        radiusGeometryPending = true;
        radiusGeometryFailed = true;
        radiusGeometryWriteAccepted = false;
        updateNearbyStatus();
        return false;
    }

    const polygon = createRadiusPolygon(
        currentLocation,
        visualRadiusKm * 1000
    );

    radiusGeometryPending = true;
    radiusGeometryFailed = false;
    radiusGeometryWriteAccepted = false;
    radiusGeometrySource = source;
    radiusGeometrySubmittedKm = visualRadiusKm;
    radiusGeometryOrigin = currentLocation.join(":");
    clearTimeout(radiusGeometryTimeout);
    radiusGeometryTimeout = setTimeout(() => {
        radiusGeometryTimeout = null;
        if (radiusGeometryPending) {
            radiusGeometryFailed = true;
            updateNearbyStatus();
        }
    }, 4000);
    try {
        source.setData({
            type: "FeatureCollection",
            features: [polygon]
        });
        radiusGeometryWriteAccepted = true;
        return true;
    } catch (_) {
        radiusGeometryFailed = true;
        updateNearbyStatus();
        return false;
    }
}

// ==========================================
// 5A. AUTOMATIC SEARCH RADIUS CAMERA
// ==========================================

// ONLYROOMS RADIUS CAMERA V2
let radiusZoomTimer = null;
let radiusEditPending = false;
const RADIUS_SETTLE_MS = 180;

// ONLYROOMS RADIUS SYNC V4
// Animation never issues a request. REST uses the selected integer radius;
// the circle and camera have complementary, time-based visual transitions.
const RADIUS_MOTION_MS = 700;
const RADIUS_FRAME_INTERVAL_MS = 1000 / 24;
let radiusMotionFrame = null;
let renderedRadiusKm = radiusKm;
let radiusMotionFrom = radiusKm;
let radiusCameraKm = radiusKm;
let radiusCameraFrom = radiusKm;
let radiusMotionStartedAt = 0;
let radiusLastPaintAt = -Infinity;
let radiusNativeDragging = false;
let radiusGeometryPending = false;
let radiusGeometrySubmittedKm = radiusKm;
let radiusGeometryConfirmedKm = radiusKm;
let radiusGeometryOrigin = "";
let radiusGeometryTimeout = null;
let radiusGeometryFailed = false;
let radiusGeometryWriteAccepted = false;
let radiusGeometrySource = null;

function confirmRadiusGeometry() {
    if (!mapLoaded || !currentLocation || !radiusGeometryWriteAccepted ||
        map.getSource("search-radius") !== radiusGeometrySource ||
        !map.isSourceLoaded("search-radius")) return;
    radiusGeometryPending = false;
    radiusGeometryFailed = false;
    clearTimeout(radiusGeometryTimeout);
    radiusGeometryTimeout = null;
    radiusGeometryConfirmedKm = radiusGeometrySubmittedKm;
    reconcileNearbyPresentation();
}

function resetRadiusMotion() {
    if (radiusMotionFrame !== null) {
        cancelAnimationFrame(radiusMotionFrame);
    }
    radiusMotionFrame = null;
    renderedRadiusKm = radiusKm;
    radiusMotionFrom = radiusKm;
    radiusCameraKm = radiusKm;
    radiusCameraFrom = radiusKm;
    radiusLastPaintAt = -Infinity;
}

function radiusEase(value) {
    const t = Math.max(0, Math.min(1, value));
    return t * t * (3 - 2 * t);
}

function interpolateRadius(from, to, amount) {
    // Log interpolation matches geographic scale/zoom across a 1–25 km jump.
    return from * Math.pow(to / from, amount);
}

function paintRadiusMotion(timestamp) {
    radiusMotionFrame = null;
    if (!mapLoaded || !currentLocation || !map) {
        resetRadiusMotion();
        return;
    }

    const reducedMotion = window.matchMedia?.(
        "(prefers-reduced-motion: reduce)"
    )?.matches;
    const progress = reducedMotion ? 1 : Math.max(0, Math.min(1,
        (timestamp - radiusMotionStartedAt) / RADIUS_MOTION_MS
    ));

    // Preserve fractional time: a 60 Hz display can schedule 24 logical updates
    // per second instead of rounding every interval down to 20 updates/second.
    const elapsed = timestamp - radiusLastPaintAt;
    if (!reducedMotion && elapsed < RADIUS_FRAME_INTERVAL_MS) {
        radiusMotionFrame = requestAnimationFrame(paintRadiusMotion);
        return;
    }
    radiusLastPaintAt = Number.isFinite(elapsed)
        ? timestamp - (elapsed % RADIUS_FRAME_INTERVAL_MS) : timestamp;

    const growing = radiusKm >= radiusMotionFrom;
    // Expansion: the camera makes room first, then the circle fills that view.
    // Contraction: the circle shrinks first, then the camera tightens the view.
    // Fitting to exactly the circle at every frame would cancel its visible size change.
    const circleProgress = radiusEase(growing ? progress : progress / 0.72);
    const cameraProgress = radiusEase(growing ? progress / 0.48 : (progress - 0.35) / 0.65);
    const visualRadius = progress === 1 ? radiusKm
        : interpolateRadius(radiusMotionFrom, radiusKm, circleProgress);
    const cameraRadius = progress === 1 ? radiusKm : Math.max(visualRadius,
        interpolateRadius(radiusCameraFrom, radiusKm, cameraProgress));

    try {
        if (!updateRadiusCircle(visualRadius)) {
            throw new Error("Search radius could not be rendered");
        }
        renderedRadiusKm = visualRadius;
        fitMapToSearchRadius(cameraRadius);
        radiusCameraKm = cameraRadius;
    } catch (error) {
        // A transient map/style failure must not strand the REST coordinator.
        resetRadiusMotion();
        console.warn("Unable to update radius rendering.", error);
        setMapStatus("Map display could not update. Move the radius control to retry.");
        return;
    }

    if (progress < 1) {
        radiusMotionFrame = requestAnimationFrame(paintRadiusMotion);
    }
    // During motion this may remove records, but it cannot introduce records
    // from an old query or ahead of the worker-confirmed circle.
    reconcileNearbyPresentation();
}

function animateSelectedRadius() {
    if (!mapLoaded || !currentLocation || !map) {
        resetRadiusMotion();
        return;
    }

    // Retarget the existing animation from its last painted value.
    // Never create a second active animation loop.
    radiusMotionFrom = renderedRadiusKm;
    radiusCameraFrom = Math.max(renderedRadiusKm, radiusCameraKm);
    radiusMotionStartedAt = performance.now();
    if (radiusMotionFrame === null) {
        radiusMotionFrame = requestAnimationFrame(paintRadiusMotion);
    }
}

function fitMapToSearchRadius(visualRadiusKm = radiusKm) {
    if (!mapLoaded || !currentLocation || !map) {
        return;
    }

    const [longitude, latitude] = currentLocation;
    const radiusMeters = visualRadiusKm * 1000;

    // Calculate the four geographic extremes of the radius.
    const angularDistance = radiusMeters / EARTH_RADIUS_METERS;
    const latitudeRadians = latitude * Math.PI / 180;

    const latitudeDelta = angularDistance * 180 / Math.PI;

    const longitudeDelta =
        Math.asin(
            Math.min(
                1,
                Math.sin(angularDistance) /
                Math.max(0.000001, Math.cos(latitudeRadians))
            )
        ) * 180 / Math.PI;

    const south = Math.max(-90, latitude - latitudeDelta);
    const north = Math.min(90, latitude + latitudeDelta);
    const west = longitude - longitudeDelta;
    const east = longitude + longitudeDelta;

    const bounds = new maplibregl.LngLatBounds(
        [west, south],
        [east, north]
    );

    const container = map.getContainer();
    const shortSide = Math.min(container.clientWidth, container.clientHeight);
    if (shortSide < 80) return;

    // Keep a small symmetric border around the complete scanning circle.
    const margin = Math.round(Math.max(12, Math.min(56, shortSide * 0.07)));
    const zero = {top: 0, bottom: 0, left: 0, right: 0};

    map.stop();
    const previous = map.getPadding();
    if (Object.values(previous).some(value => value !== 0)) {
        map.setPadding(zero);
    }

    const camera = map.cameraForBounds(bounds, {
        padding: margin,
        bearing: 0,
        maxZoom: 17
    });
    if (!camera || !Number.isFinite(camera.zoom)) return;

    // Explicit center and zero padding avoid inherited popup offsets.
    map.jumpTo({
        center: [longitude, latitude],
        zoom: Math.max(map.getMinZoom(), camera.zoom - 0.04),
        bearing: 0,
        pitch: 0,
        padding: zero
    });
}

function scheduleRadiusCameraFit() {
    clearTimeout(radiusZoomTimer);
    radiusZoomTimer = setTimeout(() => {
        radiusZoomTimer = null;
        if (radiusEditPending && !radiusArcDragging && !radiusNativeDragging) {
            void fetchNearbyHotels();
        }
    }, RADIUS_SETTLE_MS);
}

function finishRadiusUpdate() {
    clearTimeout(radiusZoomTimer);
    radiusZoomTimer = null;
    radiusEditPending = false;
    if (hotelPreviewPopup) closeHotelPreview();
    // Selection already pruned the display synchronously. Fetching does not
    // control the animation, redraw the dashboard, or move the camera.
}

// 6. USER LOCATION MARKER

function updateUserMarker() {
    if (!currentLocation) {
        return;
    }
    const element = document.createElement("div");
    element.className = "user-location-marker";
    element.setAttribute("aria-label", "Your selected location");

    // Create a compact map pin using SVG.
    const svgNS = "http://www.w3.org/2000/svg";

    const svg = document.createElementNS(svgNS, "svg");
    svg.setAttribute("viewBox", "0 0 32 40");
    svg.setAttribute("width", "28");
    svg.setAttribute("height", "36");
    svg.setAttribute("aria-hidden", "true");

    // Main green pin shape. Its bottom tip is the coordinate anchor.
    const pin = document.createElementNS(svgNS, "path");
    pin.setAttribute(
        "d",
        "M16 39 C13 34 2 22 2 15 C2 7.3 8.3 1 16 1 C23.7 1 30 7.3 30 15 C30 22 19 34 16 39 Z"
    );
    pin.setAttribute("fill", "#23834d");
    pin.setAttribute("stroke", "#ffffff");
    pin.setAttribute("stroke-width", "1.5");

    // White centre.
    const centre = document.createElementNS(svgNS, "circle");
    centre.setAttribute("cx", "16");
    centre.setAttribute("cy", "15");
    centre.setAttribute("r", "5");
    centre.setAttribute("fill", "#ffffff");

    // Subtle green pulse ring.
    const pulse = document.createElementNS(svgNS, "circle");
    pulse.setAttribute("cx", "16");
    pulse.setAttribute("cy", "15");
    pulse.setAttribute("r", "9");
    pulse.setAttribute("class", "location-pin-pulse");

    svg.append(pulse, pin, centre);
    element.appendChild(svg);

    if (userMarker) {
        userMarker.remove();
    }

    userMarker = new maplibregl.Marker({
        element: element,
        anchor: "bottom"
    })
        .setLngLat(currentLocation)
        .addTo(map);
}

// ==========================================
// 7. CURRENT LOCATION
// ==========================================

function requestCurrentLocation() {
    window.OnlyRoomsCustomerLocation.locate({
        button: locateMeBtn,
        onStatus: setMapStatus,
        onLocation: setCurrentLocation
    });
}

function setCurrentLocation(coordinates, zoomLevel = 13) {
    currentLocation = coordinates;
    resetRadiusMotion();
    invalidateNearbySelection();

    updateUserMarker();
    updateRadiusCircle();

    if (hotelPreviewPopup) closeHotelPreview();
    fitMapToSearchRadius();

    void fetchNearbyHotels();

}

// ==========================================
// 8. DISTANCE CALCULATION
// ==========================================

function calculateDistanceKm(
    latitude1,
    longitude1,
    latitude2,
    longitude2
) {
    const toRadians = (degrees) => degrees * Math.PI / 180;

    const lat1 = toRadians(latitude1);
    const lat2 = toRadians(latitude2);

    const differenceLatitude = toRadians(latitude2 - latitude1);
    const differenceLongitude = toRadians(longitude2 - longitude1);

    const a =
        Math.sin(differenceLatitude / 2) ** 2 +
        Math.cos(lat1) *
        Math.cos(lat2) *
        Math.sin(differenceLongitude / 2) ** 2;

    const c = 2 * Math.atan2(
        Math.sqrt(a),
        Math.sqrt(1 - a)
    );

    return (EARTH_RADIUS_METERS / 1000) * c;
}

function formatDistance(distanceKm) {
    if (distanceKm < 1) {
        return `${Math.round(distanceKm * 1000)} m`;
    }

    return `${distanceKm.toFixed(1)} km`;
}

function getSelectedPropertyCategory() {

    return {
        apartmentsSelected,

        singular: apartmentsSelected
            ? "apartment"
            : "hotel",

        plural: apartmentsSelected
            ? "apartments"
            : "hotels",

        heading: apartmentsSelected
            ? "Apartments around you"
            : "Hotels around you"
    };
}

// ==========================================
// 9. FETCH NEARBY HOTELS
// ==========================================

let visibilityPollSnapshot = null;
let visibilityReadInProgress = null;
let lastNearbySnapshot = null;
let nearbySelectionRevision = 0;
let displayedNearbyHotels = [];
let displayedNearbyContext = "";
let nearbyReadState = "idle";
let nearbyPresentationSignature = null;
const hotelCardRecords = new Map();

function cancelNearbyMarkerWork() {
    cancelActiveHotelMarkerExitAnimations();
    clearTimeout(markerRenderTimer);
    clearTimeout(markerRemovalTimer);
    markerRenderTimer = null;
    markerRemovalTimer = null;
    markerRenderGeneration++;
    markerRemovalGeneration++;
    pendingMarkerQueue = [];
    pendingMarkerRemovalQueue = [];
}

function invalidateNearbySelection(staggerHourlyRemovals = false) {
    // A generation also rejects 17→9→17 responses, even when URLs match again.
    nearbySelectionRevision++;
    requestController?.abort();
    radiusEditPending = true;
    visibilityPollSnapshot = null;
    nearbyReadState = "pending";
    cancelNearbyMarkerWork();
    reconcileNearbyPresentation(staggerHourlyRemovals);
}

function nearbySearchParams() {
    return new URLSearchParams({
        latitude: String(Number(currentLocation[1])),
        longitude: String(Number(currentLocation[0])),
        radiusKm: String(radiusKm),
        hourlyStay: String(hourlyStayToggle.checked),
        apartmentsOnly: String(getSelectedPropertyCategory().apartmentsSelected)
    });
}

function nearbyContext(params) {
    const context = new URLSearchParams(params);
    context.delete("radiusKm");
    return context.toString();
}

function nearbyPresentationRadius() {
    if (!currentLocation || radiusGeometryOrigin !== currentLocation.join(":")) return 0;
    return Math.min(radiusKm, renderedRadiusKm, radiusGeometryConfirmedKm);
}

function eligibleNearbyHotel(hotel, limitKm) {
    if (!hotel || hotel.id == null || hotel.availabilityStatus !== "AVAILABLE") return false;
    const coordinates = [hotel.latitude, hotel.longitude];
    if (coordinates.some(value => value == null || String(value).trim() === "" ||
        !Number.isFinite(Number(value)))) return false;
    const latitude = Number(hotel.latitude);
    const longitude = Number(hotel.longitude);
    if (Math.abs(latitude) > 90 || Math.abs(longitude) > 180) return false;
    if (hotel.propertyType !== (apartmentsSelected ? "APARTMENT" : "HOTEL")) return false;
    if (hourlyStayToggle.checked ? hotel.hourlyStayAvailable !== true :
        hotel.dailyStayAvailable === false) return false;
    return calculateDistanceKm(currentLocation[1], currentLocation[0], latitude, longitude)
        <= limitKm + 0.001;
}

function reconcileNearbyPresentation(staggerHourlyRemovals = false) {
    if (!currentLocation) return 0;
    const params = nearbySearchParams();
    const context = nearbyContext(params);
    const previous = new URLSearchParams(displayedNearbyContext);
    const sameOrigin = ["latitude", "longitude"].every(name => previous.get(name) === params.get(name));
    const canIntroduceResults = !radiusEditPending && radiusMotionFrame === null &&
        !radiusGeometryPending && !radiusArcDragging && !radiusNativeDragging &&
        lastNearbySnapshot?.revision === nearbySelectionRevision &&
        lastNearbySnapshot?.queryKey === params.toString();

    // Retained records may stay while a new query is in progress. Previously
    // excluded records can return only from a fresh response for this selection.
    const pool = canIntroduceResults ? lastNearbySnapshot.hotels :
        sameOrigin ? displayedNearbyHotels : [];
    const limit = nearbyPresentationRadius();
    const seen = new Set();
    displayedNearbyHotels = pool.filter(hotel => {
        if (!eligibleNearbyHotel(hotel, limit)) return false;
        const id = String(hotel.id);
        if (seen.has(id)) return false;
        seen.add(id);
        return true;
    });
    displayedNearbyContext = context;
    const count = displayHotels(displayedNearbyHotels,
        staggerHourlyRemovals && radiusMotionFrame === null &&
        !radiusArcDragging && !radiusNativeDragging);
    updateNearbyStatus(count);
    return count;
}

function updateNearbyStatus(count = displayedNearbyHotels.length) {
    const category = getSelectedPropertyCategory();
    if (radiusGeometryFailed) {
        setMapStatus("Map display could not update. Move the radius control to retry.");
    } else if (nearbyReadState === "error") {
        setMapStatus("Could not update availability. Try the search again.");
    } else if (radiusEditPending || nearbyReadState === "pending" ||
        radiusMotionFrame !== null || radiusGeometryPending) {
        setMapStatus(`Updating ${radiusKm} km search…`);
    } else {
        const noun = count === 1 ? category.singular : category.plural;
        setMapStatus(`${count} available ${noun} within ${radiusKm} km.`);
    }
}

async function fetchNearbyHotels({
    staggerHourlyRemovals = false,
    background = false
} = {}) {

    if (document.hidden || radiusArcDragging || radiusNativeDragging) return false;
    if (background && (visibilityReadInProgress || radiusEditPending)) return false;
    if (radiusEditPending) finishRadiusUpdate();
    if (!currentLocation) {
        setMapStatus("Select a location to find available hotels.");
        return;
    }

    if (requestController) {
        requestController.abort();
    }

    requestController = new AbortController();

    const visibilityRequest = requestController;
    visibilityReadInProgress = visibilityRequest;

    const category = getSelectedPropertyCategory();
    const params = nearbySearchParams();
    const queryKey = params.toString();
    const revision = nearbySelectionRevision;
    const isCurrent = () => !visibilityRequest.signal.aborted &&
        visibilityRequest === requestController && !radiusEditPending &&
        revision === nearbySelectionRevision && currentLocation &&
        nearbySearchParams().toString() === queryKey;

    if (!background) {
        nearbyReadState = "pending";
        setMapStatus(`Searching for available ${category.plural}...`);
    }

    try {
        const response = await fetch(
            `${API_URL}?${params.toString()}`,
            {
                method: "GET",
                headers: {
                    "Accept": "application/json"
                },
                cache: "no-store",
                signal: AbortSignal.any([
                    visibilityRequest.signal,
                    AbortSignal.timeout(15000)
                ])
            }
        );

        if (!isCurrent()) return;
        if (!response.ok) {
            throw new Error(`Property search HTTP ${response.status}`);
        }

        const hotels = await response.json();

        if (!isCurrent()) return;

        if (!Array.isArray(hotels)) {
            throw new Error("Invalid property search response.");
        }

        const signature = JSON.stringify([
            params.toString(),
            hotels
        ]);

        nearbyReadState = "ready";
        hotelResults.querySelector(".loading-state")?.remove();
        lastNearbySnapshot = {
            context: nearbyContext(params),
            queryKey,
            revision,
            hotels: hotels.filter(hotel => eligibleNearbyHotel(hotel, radiusKm))
        };
        visibilityPollSnapshot = signature;
        // A refresh may revoke/move an existing record even during animation.
        // Apply those removals/updates now, and defer additions to the drawn circle.
        const currentRecords = new Map(lastNearbySnapshot.hotels.map(hotel => [String(hotel.id), hotel]));
        displayedNearbyHotels = displayedNearbyHotels
            .map(hotel => currentRecords.get(String(hotel.id)))
            .filter(Boolean);
        reconcileNearbyPresentation(background ? false : staggerHourlyRemovals);

    } catch (error) {
        if (!isCurrent() || error.name === "AbortError") return;
        visibilityPollSnapshot = null;
        nearbyReadState = "error";
        hotelResults.querySelector(".loading-state")?.remove();
        console.error("Hotel search failed:", error);
        reconcileNearbyPresentation();
    } finally {

        if (visibilityReadInProgress === visibilityRequest) {
            visibilityReadInProgress = null;
        }
    }
}

// Shared customer discovery reconciliation.

let mapDiscoverySubscribed = false;
let lastMapBackgroundRead = -Infinity;

function refreshCustomerDiscovery() {

    if (document.hidden || !currentLocation) {
        return;
    }

    // Preserve the existing busy-response contract.
    if (visibilityReadInProgress || radiusEditPending) {
        return false;
    }

    lastMapBackgroundRead = performance.now();

    return fetchNearbyHotels({
        background: true
    });
}

// Lightweight fallback check.
// A timer tick does not necessarily produce an API call.

setInterval(() => {

    if (mapDiscoverySubscribed) return;

    if (performance.now() - lastMapBackgroundRead
            >= 5000) {

        void refreshCustomerDiscovery();
    }

}, 5000);

// ==========================================
// 10. HOTEL MARKERS
function cancelActiveHotelMarkerExitAnimations() {
    for (const animationRecord of activeMarkerExitAnimations.values()) {
        clearTimeout(animationRecord.fallbackTimer);

        if (animationRecord.clone && animationRecord.handleAnimationEnd) {
            animationRecord.clone.removeEventListener(
                "animationend",
                animationRecord.handleAnimationEnd
            );
        }

        animationRecord.overlay?.remove();

        // Restore the real marker if a newer search cancels its animation.
        if (animationRecord.element?.isConnected) {
            animationRecord.element.style.visibility =
                animationRecord.originalVisibility ?? "";
        }
    }

    activeMarkerExitAnimations.clear();
}

function clearHotelMarkers() {

    // Cancel visual copies before removing the real MapLibre markers.
    cancelActiveHotelMarkerExitAnimations();

    // Cancel any previously scheduled staggered removals.
    clearTimeout(markerRemovalTimer);

    markerRemovalTimer = null;
    markerRemovalGeneration++;
    pendingMarkerRemovalQueue = [];

    // Remove the old selected marker styling.
    if (selectedHotelMarkerElement) {
        selectedHotelMarkerElement.classList.remove("selected");
        selectedHotelMarkerElement = null;
    }

    // Remove existing property markers.
    hotelMarkers.forEach(marker => marker.remove());

    // Reset marker collections.
    hotelMarkers = [];
    hotelMarkerRecords.clear();
}

/**
 * Create and register one visible hotel marker.
 * Each property can have only one marker on the map.
 *
 * @param {HotelItem} hotel
 * @param {number} distanceKm
 */
function getHotelMarkerKey(hotel) {
    if (hotel.id !== undefined && hotel.id !== null) {
        return String(hotel.id);
    }

    // Fallback for properties without an ID.
    return `${Number(hotel.longitude)}:${Number(hotel.latitude)}`;
}


/**
 * @param {HotelItem} hotel
 * @param {number} distanceKm
 */
function createHotelMarker(hotel, distanceKm) {

    const markerKey = getHotelMarkerKey(hotel);

    // Avoid creating a duplicate marker for the same property.
    // Refresh its source data so radius checks always use current coordinates.
    const existingRecord = hotelMarkerRecords.get(markerKey);

    if (existingRecord) {
        existingRecord.hotel = hotel;
        existingRecord.distanceKm = distanceKm;
        existingRecord.marker.setLngLat([Number(hotel.longitude), Number(hotel.latitude)]);
        existingRecord.element.title = hotel.propertyName || "Available hotel";
        existingRecord.element.setAttribute("aria-label", `View ${hotel.propertyName || "available hotel"}`);
        return existingRecord.element;
    }

    const element = document.createElement("button");

    element.type = "button";
    element.className = "hotel-marker";
    element.textContent = "✓";
    element.title = hotel.propertyName || "Available hotel";

    element.setAttribute(
        "aria-label",
        `View ${hotel.propertyName || "available hotel"}`
    );

    const openCurrentRecord = pinned => {
        const latest = hotelMarkerRecords.get(markerKey);
        if (latest && eligibleNearbyHotel(latest.hotel, nearbyPresentationRadius())) {
            showHotelDetails(latest.hotel, latest.distanceKm, element, pinned);
        }
    };
    element.addEventListener("mouseenter", () => openCurrentRecord(false));

    element.addEventListener("mouseleave", () => {
        scheduleHotelPreviewClose();
    });

    element.addEventListener("click", () => openCurrentRecord(true));
    element.addEventListener("focus", () => openCurrentRecord(false));

    /** @type {MapLibreMarker} */
    const marker = new maplibregl.Marker({
        element: element,
        anchor: "bottom"
    });

    marker
        .setLngLat([
            Number(hotel.longitude),
            Number(hotel.latitude)
        ])
        .addTo(map);

    if (selectedHotel?.id === hotel.id) {
        selectedHotelMarkerElement = element;
        element.classList.add("selected");
    }

    hotelMarkers.push(marker);

    hotelMarkerRecords.set(markerKey, {
        marker,
        element,
        hotel,
        distanceKm
    });

    return element;
}
function removeHotelMarkerByKey(markerKey) {

    const record = hotelMarkerRecords.get(markerKey);

    if (!record) return;

    record.marker.remove();

    hotelMarkers = hotelMarkers.filter(
        marker => marker !== record.marker
    );

    hotelMarkerRecords.delete(markerKey);

    if (selectedHotelMarkerElement === record.element) {
        record.element.classList.remove("selected");
        selectedHotelMarkerElement = null;
    }
}

// Animate an excluded marker at its live geographic screen position.
// The original MapLibre marker stays attached until the 300 ms exit finishes.
// A positioned visual clone prevents MapLibre's marker transform from being
// overwritten by the CSS animation (the source of the (0, 0) jump).
function animateHotelMarkerRemovalByKey(markerKey, generation, onComplete = null) {
    const record = hotelMarkerRecords.get(markerKey);

    if (!record) {
        if (typeof onComplete === "function") onComplete();
        return;
    }

    const element = record.element;
    const hotel = record.hotel;

    if (!element || !element.isConnected || !hotel || !map || !mapLoaded) {
        if (
            generation === markerRemovalGeneration &&
            hotelMarkerRecords.get(markerKey) === record
        ) {
            removeHotelMarkerByKey(markerKey);
        }
        if (typeof onComplete === "function") onComplete();
        return;
    }

    const longitude = Number(hotel.longitude);
    const latitude = Number(hotel.latitude);

    if (!Number.isFinite(longitude) || !Number.isFinite(latitude)) {
        removeHotelMarkerByKey(markerKey);
        if (typeof onComplete === "function") onComplete();
        return;
    }

    // Capture the marker's current projected position before any DOM changes.
    // MapLibre's project() coordinates are relative to the map container.
    const projectedPoint = map.project([longitude, latitude]);

    if (
        !projectedPoint ||
        !Number.isFinite(projectedPoint.x) ||
        !Number.isFinite(projectedPoint.y)
    ) {
        removeHotelMarkerByKey(markerKey);
        if (typeof onComplete === "function") onComplete();
        return;
    }

    const overlay = document.createElement("div");
    overlay.className = "hotel-marker-exit-overlay";
    Object.assign(overlay.style, {
        position: "absolute",
        left: `${projectedPoint.x}px`,
        top: `${projectedPoint.y}px`,
        transform: "translate(-50%, -100%)",
        pointerEvents: "none",
        zIndex: "1000",
        width: `${element.getBoundingClientRect().width}px`,
        height: `${element.getBoundingClientRect().height}px`
    });

    // Clone only the marker's visual DOM. Event listeners are not copied.
    const clone = element.cloneNode(true);
   // Preserve the original marker's appearance, including selected styling.
    clone.classList.add("hotel-marker-droplet-exit");
    clone.setAttribute("aria-hidden", "true");
    clone.removeAttribute("id");
    clone.tabIndex = -1;
    clone.disabled = true;

    // The MapLibre transform belongs to the original marker; the clone is
    // positioned by the overlay wrapper and must not inherit that transform.
    Object.assign(clone.style, {
        position: "relative",
        left: "0",
        top: "0",
        margin: "0",
        transform: "none",
        pointerEvents: "none",
        animation: "hotel-marker-droplet-exit 300ms ease-in forwards"
    });

    // Save and hide the original marker so only the animated clone is visible.
    const originalVisibility = element.style.visibility;
    element.style.visibility = "hidden";

    overlay.appendChild(clone);
    map.getContainer().appendChild(overlay);

    let completed = false;
    let fallbackTimer = null;

    const finishRemoval = () => {
        if (completed) return;
        completed = true;

        clone.removeEventListener("animationend", handleAnimationEnd);
        clearTimeout(fallbackTimer);
        overlay.remove();

        const activeRecord = activeMarkerExitAnimations.get(markerKey);
        if (activeRecord?.overlay === overlay) {
            activeMarkerExitAnimations.delete(markerKey);
        }

        // Remove the real MapLibre marker only after the exit transition ends.
        if (
            generation === markerRemovalGeneration &&
            hotelMarkerRecords.get(markerKey) === record
        ) {
            removeHotelMarkerByKey(markerKey);
        }

        if (typeof onComplete === "function") onComplete();
    };

    const handleAnimationEnd = (event) => {
        if (
            event.target === clone &&
            event.animationName === "hotel-marker-droplet-exit"
        ) {
            finishRemoval();
        }
    };

    clone.addEventListener("animationend", handleAnimationEnd);

    activeMarkerExitAnimations.set(markerKey, {
        overlay,
        clone,
        element,
        originalVisibility,
        handleAnimationEnd,
        fallbackTimer: null
    });

    // Fallback handles reduced-motion styles, interrupted animations, and
    // browsers that do not dispatch animationend for a removed visual clone.
    fallbackTimer = setTimeout(finishRemoval, 380);
    const activeRecord = activeMarkerExitAnimations.get(markerKey);
    if (activeRecord) activeRecord.fallbackTimer = fallbackTimer;
}

// Cancel pending work and reconcile visible markers
// against the latest eligible property results.
function reconcileHotelMarkers(preparedHotels) {

    // Invalidate the previous rendering sequence.
    clearTimeout(markerRenderTimer);

    markerRenderTimer = null;

    markerRenderGeneration++;

    const currentGeneration = markerRenderGeneration;

    pendingMarkerQueue = [];

    const eligibleKeys = new Set(
        preparedHotels.map(({ hotel }) => getHotelMarkerKey(hotel))
    );

    // Immediately remove properties that are no longer eligible.
    for (const markerKey of hotelMarkerRecords.keys()) {

        if (!eligibleKeys.has(markerKey)) {
            removeHotelMarkerByKey(markerKey);
        }
    }

    // Keep existing markers and update their latest property data.
    // Only properties without visible markers enter the queue.
    for (const item of preparedHotels) {

        const markerKey = getHotelMarkerKey(item.hotel);

        const existingRecord = hotelMarkerRecords.get(markerKey);

        if (existingRecord) {

            existingRecord.hotel = item.hotel;
            existingRecord.distanceKm = item.distanceKm;

            existingRecord.marker.setLngLat([
                Number(item.hotel.longitude),
                Number(item.hotel.latitude)
            ]);

        } else {

            pendingMarkerQueue.push(item);
        }
    }

    // preparedHotels is already sorted by distance.
    // Therefore newly entering properties are queued nearest-first.

    function renderNextMarker() {

        if (currentGeneration !== markerRenderGeneration) {
            return;
        }

        const nextItem = pendingMarkerQueue.shift();

        if (!nextItem) {
            markerRenderTimer = null;
            return;
        }

        const markerKey = getHotelMarkerKey(nextItem.hotel);

        // Recheck before rendering to prevent duplicates.
        if (
            eligibleKeys.has(markerKey) &&
            !hotelMarkerRecords.has(markerKey)
        ) {
            createHotelMarker(
                nextItem.hotel,
                nextItem.distanceKm
            );
        }

        if (pendingMarkerQueue.length > 0) {

            markerRenderTimer = setTimeout(
                renderNextMarker,
                MARKER_APPEAR_INTERVAL_MS
            );

        } else {

            markerRenderTimer = null;
        }
    }

    // Display the nearest newly eligible property immediately.
    // Subsequent markers appear at 500 ms intervals.
    renderNextMarker();
}

// ==========================================
// 11. DISPLAY HOTEL RESULTS
// ==========================================

/**
 * @param {HotelItem[]} hotels
 * @param {boolean} staggerHourlyRemovals
 */
function displayHotels(hotels, staggerHourlyRemovals = false) {

    const availableHotels = hotels.filter((hotel) => {
        return (
            hotel.availabilityStatus === "AVAILABLE" &&
            Number.isFinite(Number(hotel.latitude)) &&
            Number.isFinite(Number(hotel.longitude))
        );
    });

    // Calculate distance first, then apply the active radius locally.
    // Only this in-radius set may be shown or considered for hourly animation.
    const preparedHotels = availableHotels.map((hotel) => {

        const distanceKm = calculateDistanceKm(
            currentLocation[1],
            currentLocation[0],
            Number(hotel.latitude),
            Number(hotel.longitude)
        );

        return {
            hotel,
            distanceKm
        };
    }).filter(({ distanceKm }) => distanceKm <= radiusKm + 0.001);

    preparedHotels.sort(
        (a, b) => a.distanceKm - b.distanceKm
    );

    const signature = JSON.stringify([displayedNearbyContext, preparedHotels]);
    if (signature === nearbyPresentationSignature) return preparedHotels.length;

    // Close a preview if its property is no longer available or is outside radius.
    if (selectedHotel) {
        const selectedHotelStillEligible = preparedHotels.some(
            ({ hotel }) => String(hotel.id) === String(selectedHotel.id)
        );

        if (!selectedHotelStillEligible) {
            closeHotelPreview();
        }
    }

    // Cancel stale animation overlays before reconciling the latest response.
    // Their original markers remain attached and can be reused by this result set.
    cancelActiveHotelMarkerExitAnimations();
    clearTimeout(markerRenderTimer);
    markerRenderTimer = null;
    markerRenderGeneration++;
    pendingMarkerQueue = [];

    // Cancel any older removal sequence before reconciling the latest response.
    clearTimeout(markerRemovalTimer);
    markerRemovalTimer = null;
    markerRemovalGeneration++;
    pendingMarkerRemovalQueue = [];

    if (staggerHourlyRemovals) {

        const currentGeneration = markerRemovalGeneration;
        const eligibleKeys = new Set(
            preparedHotels.map(({ hotel }) => getHotelMarkerKey(hotel))
        );

        // Refresh or create markers that remain eligible after hourly filtering.
        preparedHotels.forEach(({ hotel, distanceKm }) => {
            const markerKey = getHotelMarkerKey(hotel);
            const existingRecord = hotelMarkerRecords.get(markerKey);

            if (existingRecord) {
                existingRecord.hotel = hotel;
                existingRecord.distanceKm = distanceKm;
                existingRecord.marker.setLngLat([
                    Number(hotel.longitude),
                    Number(hotel.latitude)
                ]);
            } else {
                createHotelMarker(hotel, distanceKm);
            }
        });

        // Classify every previously visible marker before building the animation queue.
        // Outside-radius markers are removed immediately and never animate.
        for (const [markerKey, record] of Array.from(hotelMarkerRecords.entries())) {

            if (eligibleKeys.has(markerKey)) {
                continue;
            }

            const markerHotel = record.hotel;
            const markerDistanceKm = markerHotel
                ? calculateDistanceKm(
                    currentLocation[1],
                    currentLocation[0],
                    Number(markerHotel.latitude),
                    Number(markerHotel.longitude)
                )
                : Infinity;

            if (!Number.isFinite(markerDistanceKm) || markerDistanceKm > radiusKm + 0.001) {
                removeHotelMarkerByKey(markerKey);
                continue;
            }

            // Only in-radius markers excluded by the hourly filter reach this queue.
            pendingMarkerRemovalQueue.push(markerKey);
        }

        // Existing marker keys are iterated in insertion order; retain that order.
        function removeNextHourlyMarker() {

            if (currentGeneration !== markerRemovalGeneration) {
                return;
            }

            const markerKey = pendingMarkerRemovalQueue.shift();

            if (markerKey === undefined) {
                markerRemovalTimer = null;
                return;
            }

            const record = hotelMarkerRecords.get(markerKey);

            // Recheck both generation and active-radius membership immediately
            // before starting each animation.
            if (record && record.hotel) {
                const latestDistanceKm = calculateDistanceKm(
                    currentLocation[1],
                    currentLocation[0],
                    Number(record.hotel.latitude),
                    Number(record.hotel.longitude)
                );

                if (latestDistanceKm <= radiusKm + 0.001 && !eligibleKeys.has(markerKey)) {
                    // Start this marker's exit now. Do not wait for its completion
                    // before scheduling the next marker: the 300 ms cadence is the
                    // intended stagger, and transitions may overlap slightly.
                    animateHotelMarkerRemovalByKey(markerKey, currentGeneration);

                    markerRemovalTimer = pendingMarkerRemovalQueue.length > 0
                        ? setTimeout(removeNextHourlyMarker, MARKER_REMOVAL_INTERVAL_MS)
                        : null;
                    return;
                }

                // A marker that moved outside the active radius is removed without animation.
                removeHotelMarkerByKey(markerKey);
            }

            if (pendingMarkerRemovalQueue.length > 0) {
                markerRemovalTimer = setTimeout(
                    removeNextHourlyMarker,
                    MARKER_REMOVAL_INTERVAL_MS
                );
            } else {
                markerRemovalTimer = null;
            }
        }

        // Trigger the first eligible exit synchronously with the filtered
        // result reconciliation. Later exits are staggered at 300 ms intervals.
        if (pendingMarkerRemovalQueue.length > 0) {
            removeNextHourlyMarker();
        }

    } else {
        // Reuse markers that are still eligible. Background refreshes must not
        // remove and re-add the entire map layer or reset hover/focus state.
        const eligibleKeys = new Set(preparedHotels.map(({hotel}) => getHotelMarkerKey(hotel)));
        for (const key of hotelMarkerRecords.keys()) {
            if (!eligibleKeys.has(key)) removeHotelMarkerByKey(key);
        }
        preparedHotels.forEach(({ hotel, distanceKm }) => {
            createHotelMarker(hotel, distanceKm);
        });
    }

    // Keep unaffected card nodes mounted; only changed records are replaced.
    const eligibleCardKeys = new Set(preparedHotels.map(({hotel}) => getHotelMarkerKey(hotel)));
    for (const [key, record] of hotelCardRecords) {
        if (!eligibleCardKeys.has(key)) {
            record.element.remove();
            hotelCardRecords.delete(key);
        }
    }
    if (preparedHotels.length) hotelResults.querySelector(".empty-results")?.remove();
    preparedHotels.forEach(({ hotel, distanceKm }, index) => {
        const markerKey = getHotelMarkerKey(hotel);
        const markerRecord = hotelMarkerRecords.get(markerKey);
        const cardSignature = JSON.stringify([hotel, distanceKm]);
        let record = hotelCardRecords.get(markerKey);
        if (!record || record.signature !== cardSignature) {
            const element = createHotelCard(hotel, distanceKm, markerRecord?.element || null);
            record?.element.remove();
            record = {element, signature: cardSignature};
            hotelCardRecords.set(markerKey, record);
        }
        const position = hotelResults.children[index] || null;
        if (position !== record.element) hotelResults.insertBefore(record.element, position);
    });

    const category = getSelectedPropertyCategory();

    if (resultsSummary) {
        const count = preparedHotels.length;
        const noun = count === 1
            ? category.singular
            : category.plural;

        const summary = `${count} available ${noun}`;
        if (resultsSummary.textContent !== summary) resultsSummary.textContent = summary;
    }

    if (preparedHotels.length === 0) {
        const emptyMessage = hotelResults.querySelector(".empty-results") || document.createElement("p");
        emptyMessage.className = "empty-results";
        emptyMessage.textContent =
            `No available ${category.plural} found in this area. Try increasing the search radius.`;
        if (!emptyMessage.parentNode) hotelResults.appendChild(emptyMessage);
    }
    const selectedUpdate = selectedHotel && preparedHotels.find(({hotel}) =>
        String(hotel.id) === String(selectedHotel.id));
    if (selectedUpdate && JSON.stringify(selectedHotel) !== JSON.stringify(selectedUpdate.hotel)) {
        showHotelDetails(selectedUpdate.hotel, selectedUpdate.distanceKm,
            hotelMarkerRecords.get(getHotelMarkerKey(selectedUpdate.hotel))?.element || null,
            previewPinned);
    }
    nearbyPresentationSignature = signature;
    return preparedHotels.length;
}

// ==========================================
// 12. HOTEL RESULT CARDS
// ==========================================

/**
 * @param {HotelItem} hotel
 * @param {number} distanceKm
 * @param {HTMLElement} markerElement
 */
function createHotelCard(hotel, distanceKm, markerElement) {
    const card = document.createElement("article");

    card.className = "hotel-card";
    card.dataset.propertyId = String(hotel.id);

    const name = document.createElement("h3");
    name.textContent = hotel.propertyName || "Unnamed hotel";

    const type = document.createElement("p");
    type.textContent = hotel.propertyType || "Hotel";

    const address = document.createElement("p");
    address.textContent = [
        hotel.address,
        hotel.city,
        hotel.state
    ].filter(Boolean).join(", ");

    const distance = document.createElement("p");
    distance.textContent =
        `${formatDistance(distanceKm)} away · Straight-line distance`;

    const availability = document.createElement("p");
    availability.textContent = "✓ Available";

    const viewButton = document.createElement("button");

    viewButton.type = "button";
    viewButton.className = "view-hotel-btn";
    viewButton.textContent = "View details";

    viewButton.addEventListener("click", () => {

        const coordinates = [
            Number(hotel.longitude),
            Number(hotel.latitude)
        ];

        if (
            !Number.isFinite(coordinates[0]) ||
            !Number.isFinite(coordinates[1])
        ) {
            return;
        }

        // Open and attach the hotel preview first.
        showHotelDetails(
            hotel,
            distanceKm,
            markerElement,
            true
        );

        // Measure the actual preview and map dimensions.
        requestAnimationFrame(() => {
            if (radiusEditPending || radiusMotionFrame !== null ||
                selectedHotel?.id !== hotel.id || !hotelPreviewPopup) return;

            const mapHeight = map.getContainer().clientHeight;
            const previewHeight = hotelDetails.getBoundingClientRect().height;

            // Reserve enough space above the marker for the preview.
            const topPadding = Math.min(
                previewHeight + 40,
                mapHeight * 0.65
            );

            // Move to the hotel using a controlled zoom level.
            map.flyTo({
                center: coordinates,
                zoom: 12.5,
                padding: {
                    top: topPadding,
                    bottom: 24,
                    left: 24,
                    right: 24
                },
                duration: 1000,
                essential: true,
                retainPadding: false
            });
        });
    });

    card.append(
        name,
        type,
        address,
        distance,
        availability,
        viewButton
    );

    return card;
}

// ==========================================
// 13. MAP-ANCHORED HOTEL PREVIEW
// ==========================================

function displayPreviewPhoto() {
    const photos = selectedHotel?.roomPhotos || [];
    const photoUrl = photos[currentPhotoIndex];

    previewImage.hidden = true;
    previewImage.removeAttribute("src");
    previewImagePlaceholder.hidden = false;
    previewImagePlaceholder.textContent = "No hotel photographs available";

    if (!photoUrl) {
        previewPhotoCounter.textContent = "";
        return;
    }

    previewImage.onload = () => {
        previewImage.hidden = false;
        previewImagePlaceholder.hidden = true;
    };

    previewImage.onerror = () => {
        previewImage.hidden = true;
        previewImagePlaceholder.hidden = false;
        previewImagePlaceholder.textContent = "Photograph unavailable";
    };

    previewImage.src = photoUrl;

    previewPhotoCounter.textContent =
        `${currentPhotoIndex + 1} / ${photos.length}`;
}

function updatePreviewGalleryControls() {
    const count = selectedHotel?.roomPhotos?.length || 0;

    previewPreviousBtn.hidden = count < 2;
    previewNextBtn.hidden = count < 2;
    previewPhotoCounter.hidden = count === 0;
}

function scheduleHotelPreviewClose() {
    clearTimeout(previewCloseTimer);

    if (previewPinned) return;

    previewCloseTimer = setTimeout(() => {
        if (!previewPinned) {
            closeHotelPreview();
        }
    }, 220);
}

function closeHotelPreview() {
    window.OnlyRoomsCustomerAccount?.setMapProperty(null);
    clearTimeout(previewCloseTimer);

    hotelDetails.hidden = true;
    document.querySelector(".map-section")?.classList.remove("preview-active");

    if (hotelPreviewPopup) {
        const popup = hotelPreviewPopup;
        hotelPreviewPopup = null;
        popup.remove();
    }

    if (appContainer && hotelDetails.parentElement !== appContainer) {
        appContainer.appendChild(hotelDetails);
    }

    if (selectedHotelMarkerElement) {
        selectedHotelMarkerElement.classList.remove("selected");
    }

    selectedHotelMarkerElement = null;
    selectedHotel = null;
    selectedHotelDistance = null;
    previewPinned = false;
}

/**
 * Show a hotel preview anchored to its map coordinates.
 */
function showHotelDetails(
    hotel,
    distanceKm,
    markerElement = null,
    pinned = false
) {
    clearTimeout(previewCloseTimer);

    if (radiusEditPending || radiusMotionFrame !== null ||
        !eligibleNearbyHotel(hotel, nearbyPresentationRadius())) return;
    const sameHotel = selectedHotel?.id === hotel.id;

    if (!sameHotel && hotelPreviewPopup) {
        closeHotelPreview();
    }

    window.OnlyRoomsCustomerAccount?.setMapProperty(hotel);

    if (!sameHotel) {
        previewPinned = pinned;
        currentPhotoIndex = 0;
    } else if (pinned) {
        previewPinned = true;
    }
    selectedHotel = hotel;
    selectedHotelDistance = distanceKm;
    currentPhotoIndex = Math.min(currentPhotoIndex, Math.max(0, (hotel.roomPhotos?.length || 0) - 1));

    if (
        selectedHotelMarkerElement &&
        selectedHotelMarkerElement !== markerElement
    ) {
        selectedHotelMarkerElement.classList.remove("selected");
    }

    if (markerElement) {
        selectedHotelMarkerElement = markerElement;
        markerElement.classList.add("selected");
    }

    previewHotelName.textContent =
        hotel.propertyName || "Unnamed hotel";

    previewHotelType.textContent =
        hotel.propertyType || "Hotel";

    previewHotelAddress.textContent = [
        hotel.address,
        hotel.city,
        hotel.state
    ].filter(Boolean).join(", ");

    previewAvailability.textContent = "Available";

    previewHotelDistance.textContent =
        `${formatDistance(distanceKm)} away`;

    const price = Number(hotel.nightlyPrice);

    previewHotelPrice.textContent =
        Number.isFinite(price) && price > 0
            ? `₹${price.toLocaleString("en-IN")} / night`
            : "Price not provided";

    displayPreviewPhoto();
    updatePreviewGalleryControls();

    const coordinates = [
        Number(hotel.longitude),
        Number(hotel.latitude)
    ];

    if (!Number.isFinite(coordinates[0]) ||
        !Number.isFinite(coordinates[1])) {
        return;
    }

    if (hotelPreviewPopup) {
        hotelPreviewPopup.setLngLat(coordinates);
        return;
    }

    hotelDetails.hidden = false;
    document.querySelector(".map-section")?.classList.add("preview-active");

    hotelPreviewPopup = new maplibregl.Popup({
        closeButton: false,
        closeOnClick: false,
        closeOnMove: false,
        anchor: "bottom",
        offset: 18,
        maxWidth: "340px",
        className: "onlyrooms-hotel-popup"
    });

    hotelPreviewPopup
        .setLngLat(coordinates)
        .setDOMContent(hotelDetails)
        .addTo(map);

    const popupElement = hotelPreviewPopup.getElement();

    popupElement.addEventListener("mouseenter", () => {
        clearTimeout(previewCloseTimer);
    });

    popupElement.addEventListener("mouseleave", () => {
        scheduleHotelPreviewClose();
    });
}

// Photo navigation

previewPreviousBtn.addEventListener("click", () => {
    const photos = selectedHotel?.roomPhotos || [];

    if (photos.length < 2) return;

    currentPhotoIndex =
        (currentPhotoIndex - 1 + photos.length) % photos.length;

    displayPreviewPhoto();
});

previewNextBtn.addEventListener("click", () => {
    const photos = selectedHotel?.roomPhotos || [];

    if (photos.length < 2) return;

    currentPhotoIndex =
        (currentPhotoIndex + 1) % photos.length;

    displayPreviewPhoto();
});

// ==========================================
// MOBILE PREVIEW — TOUCH SWIPE GALLERY
// ==========================================

const previewGallery = document.querySelector(".preview-gallery");

let galleryTouchStartX = 0;
let galleryTouchStartY = 0;

if (previewGallery) {

    previewGallery.addEventListener("touchstart", (event) => {

        if (event.touches.length !== 1) return;

        galleryTouchStartX = event.touches[0].clientX;
        galleryTouchStartY = event.touches[0].clientY;

    }, { passive: true });

    previewGallery.addEventListener("touchend", (event) => {

        if (event.changedTouches.length !== 1) return;

        const differenceX =
            event.changedTouches[0].clientX - galleryTouchStartX;

        const differenceY =
            event.changedTouches[0].clientY - galleryTouchStartY;

        // Ignore vertical scrolling and small accidental movements.
        if (
            Math.abs(differenceX) < 40 ||
            Math.abs(differenceX) < Math.abs(differenceY)
        ) {
            return;
        }

        const photos = selectedHotel?.roomPhotos || [];

        if (photos.length < 2) return;

        if (differenceX < 0) {
            // Swipe left: next photograph.
            currentPhotoIndex =
                (currentPhotoIndex + 1) % photos.length;
        } else {
            // Swipe right: previous photograph.
            currentPhotoIndex =
                (currentPhotoIndex - 1 + photos.length) % photos.length;
        }

        displayPreviewPhoto();

    }, { passive: true });
}

// Close preview

closeDetailsBtn.addEventListener("click", () => {
    closeHotelPreview();
});

// Navigate to dedicated hotel page

viewHotelDetailsBtn.addEventListener("click", () => {
    if (!selectedHotel?.id) {
        setMapStatus("Hotel details are unavailable.");
        return;
    }

    const params = new URLSearchParams();

    params.set("id", selectedHotel.id);

    // Preserve the customer's selected search location.
    if (
        Array.isArray(currentLocation) &&
        currentLocation.length === 2
    ) {
        params.set("originLat", String(currentLocation[1]));
        params.set("originLng", String(currentLocation[0]));
    }

    window.location.href = `/hotel.html?${params.toString()}`;
});

// ==========================================
// 14. RADIUS SLIDER
// ==========================================

function updateRadiusDisplay() {
    if (radiusValue) {
        radiusValue.textContent = `${radiusKm} km`;
    }
}
radiusSlider.addEventListener("input", () => {
    const value = Number(radiusSlider.value);
    const next = Number.isFinite(value)
        ? Math.max(MIN_SEARCH_RADIUS_KM, Math.min(MAX_SEARCH_RADIUS_KM, Math.round(value)))
        : radiusKm;
    radiusSlider.value = String(next);
    if (next === radiusKm) return;
    radiusKm = next;
    if (hotelPreviewPopup) closeHotelPreview();
    invalidateNearbySelection();
    updateRadiusDisplay();
    animateSelectedRadius();
    updateNearbyStatus();
    if (radiusArcDragging || radiusNativeDragging) {
        clearTimeout(radiusZoomTimer);
        radiusZoomTimer = null;
    } else {
        scheduleRadiusCameraFit();
    }
});

radiusSlider.addEventListener("change", () => {
    if (radiusEditPending && !radiusArcDragging && !radiusNativeDragging) {
        scheduleRadiusCameraFit();
    }
});

// ==========================================
// MOBILE RADIUS SLIDER — TOUCH FEEDBACK
// ==========================================

let lastHapticRadius = radiusKm;

// Enlarge the slider thumb while the user touches it.
radiusSlider.addEventListener("pointerdown", () => {
    radiusNativeDragging = true;
    clearTimeout(radiusZoomTimer);
    radiusZoomTimer = null;
    radiusSlider.classList.add("is-sliding");
});

function finishNativeRadiusDrag() {
    if (!radiusNativeDragging) return;
    radiusNativeDragging = false;
    radiusSlider.classList.remove("is-sliding");
    if (radiusEditPending) scheduleRadiusCameraFit();
}

window.addEventListener("pointerup", finishNativeRadiusDrag);
window.addEventListener("pointercancel", finishNativeRadiusDrag);
radiusSlider.addEventListener("lostpointercapture", finishNativeRadiusDrag);

// Light haptic feedback after every 2 km of radius change.
radiusSlider.addEventListener("input", () => {
    const currentRadius = Number(radiusSlider.value);

    if (Math.abs(currentRadius - lastHapticRadius) >= 2) {
        if ("vibrate" in navigator) {
            navigator.vibrate(8);
        }

        lastHapticRadius = currentRadius;
    }
});

// ==========================================
// RADIUS — RESPONSIVE CURVED GLIDER
// ==========================================

const radiusArcControl = document.getElementById("radiusArcControl");
const radiusArcSvg = radiusArcControl.querySelector(".radius-arc-svg");
const radiusArcTrack = radiusArcControl.querySelector(".radius-arc-track");
const radiusArcTicks = document.getElementById("radiusArcTicks");
const radiusArcValue = document.getElementById("radiusArcValue");
const radiusArcProgress = document.getElementById("radiusArcProgress");
const radiusArcThumb = document.getElementById("radiusArcThumb");

const radiusArcTickCount = 25;
const radiusArcIdleDelay = 850;

let radiusArcDragging = false;
let radiusArcStartValue = Number(radiusSlider.value);
let radiusArcIdleTimer = null;
let radiusArcTrackLength = 0;
let radiusArcSamples = [];
let radiusArcTickKey = "";
function updateRadiusArcGeometry() {
    const isPhone = window.matchMedia("(max-width: 700px)").matches;

    const trackPath = isPhone
        ? "M 46 174 Q 4 90 46 6"
        : "M 34 168 Q 14 90 34 12";

    if (radiusArcSamples.length && radiusArcTrack.getAttribute("d") === trackPath) return;
    radiusArcTrack.setAttribute("d", trackPath);
    radiusArcProgress.setAttribute("d", trackPath);

    radiusArcTrackLength = radiusArcTrack.getTotalLength();
    radiusArcSamples = Array.from({length: 101}, (_, index) => {
        const percentage = index / 100;
        return {percentage, point: getRadiusArcPoint(percentage)};
    });
    radiusArcTickKey = "";
}

updateRadiusArcGeometry();


// Find the position on the curve corresponding to the current radius.
function getRadiusArcPoint(percentage) {
    const distance = percentage * radiusArcTrackLength;
    return radiusArcTrack.getPointAtLength(distance);
}


// Synchronize the label, thumb, progress and accessibility value.
function updateRadiusArcDisplay() {
    const minimum = Number(radiusSlider.min) || 1;
    const maximum = Number(radiusSlider.max) || MAX_SEARCH_RADIUS_KM;
    const currentRadius = Number(radiusSlider.value);
    const percentage = (currentRadius - minimum) / (maximum - minimum);
    const distance = percentage * radiusArcTrackLength;

    radiusArcValue.textContent = `${currentRadius} km`;

    radiusArcControl.setAttribute("aria-valuenow", String(currentRadius));
    radiusArcControl.setAttribute(
        "aria-valuetext",
        `${currentRadius} kilometres`
    );

    const point = getRadiusArcPoint(percentage);

    radiusArcThumb.setAttribute("cx", String(point.x));
    radiusArcThumb.setAttribute("cy", String(point.y));

    radiusArcProgress.style.strokeDasharray =
        `${distance} ${radiusArcTrackLength}`;
}


// Render three subtle idle ticks or the complete 25-tick scale.
function renderRadiusArcTicks() {
    const isActive = radiusArcControl.classList.contains("is-active");
    const tickKey = isActive ? `active:${radiusSlider.value}` : "idle";
    if (tickKey === radiusArcTickKey) return;
    radiusArcTickKey = tickKey;

    radiusArcTicks.replaceChildren();

    const namespace = "http://www.w3.org/2000/svg";

    for (let i = 0; i < radiusArcTickCount; i++) {
        // Idle state: show only three guide ticks.
        if (!isActive && i !== 0 && i !== 12 && i !== 24) {
            continue;
        }

        const percentage = i / (radiusArcTickCount - 1);
        const distance = percentage * radiusArcTrackLength;

        const point = radiusArcTrack.getPointAtLength(distance);

        const before = radiusArcTrack.getPointAtLength(
            Math.max(0, distance - 0.5)
        );

        const after = radiusArcTrack.getPointAtLength(
            Math.min(radiusArcTrackLength, distance + 0.5)
        );

        const tangentX = after.x - before.x;
        const tangentY = after.y - before.y;
        const tangentLength = Math.hypot(tangentX, tangentY) || 1;

        const normalX = -tangentY / tangentLength;
        const normalY = tangentX / tangentLength;

        const currentPercentage =
            (Number(radiusSlider.value) - MIN_SEARCH_RADIUS_KM) /
            (MAX_SEARCH_RADIUS_KM - MIN_SEARCH_RADIUS_KM);

        const difference = Math.abs(
            percentage - currentPercentage
        );

        const influence = Math.max(0, 1 - difference / 0.18);
        const magnification = influence * influence;

        const tickLength = isActive
            ? 4 + magnification * 12
            : 3;

        const line = document.createElementNS(
            namespace,
            "line"
        );

        line.setAttribute(
            "x1",
            String(point.x - normalX * tickLength / 2)
        );

        line.setAttribute(
            "y1",
            String(point.y - normalY * tickLength / 2)
        );

        line.setAttribute(
            "x2",
            String(point.x + normalX * tickLength / 2)
        );

        line.setAttribute(
            "y2",
            String(point.y + normalY * tickLength / 2)
        );

        line.classList.add("radius-arc-tick");

        if (isActive) {
            line.classList.add("tick-active");
        }

        if (isActive && magnification > 0.12) {
            line.classList.add("tick-near");
        }

        radiusArcTicks.appendChild(line);
    }
}


// Convert pointer coordinates into SVG coordinates.
function getRadiusArcPointerPoint(event) {
    const screenMatrix = radiusArcSvg.getScreenCTM();

    if (!screenMatrix) return null;

    const point = radiusArcSvg.createSVGPoint();

    point.x = event.clientX;
    point.y = event.clientY;

    return point.matrixTransform(screenMatrix.inverse());
}


// Select the nearest position on the curved track.
function updateRadiusFromPointer(event) {
    const pointerPoint = getRadiusArcPointerPoint(event);

    if (!pointerPoint) return;

    let nearestPercentage = 0;
    let shortestDistance = Infinity;

    for (const {percentage, point} of radiusArcSamples) {

        const distance = Math.hypot(
            pointerPoint.x - point.x,
            pointerPoint.y - point.y
        );

        if (distance < shortestDistance) {
            shortestDistance = distance;
            nearestPercentage = percentage;
        }
    }

    const newRadius = Math.max(
        MIN_SEARCH_RADIUS_KM,
        Math.min(
            MAX_SEARCH_RADIUS_KM,
            Math.round(
                (Number(radiusSlider.min) || 1) +
                nearestPercentage *
                ((Number(radiusSlider.max) || MAX_SEARCH_RADIUS_KM) -
                    (Number(radiusSlider.min) || 1))
            )
        )
    );

    if (Number(radiusSlider.value) !== newRadius) {
        radiusSlider.value = String(newRadius);

        radiusSlider.dispatchEvent(
            new Event("input", { bubbles: true })
        );
    }
    // The input listener updates thumb, value and ticks once per new kilometre.
}


// Expand the control and cancel its collapse timer.
function activateRadiusArc() {
    clearTimeout(radiusArcIdleTimer);

    radiusArcControl.classList.add("is-active");

    renderRadiusArcTicks();
}

// ==========================================
// ADAPTIVE RADIUS CONTROL POSITION
// ==========================================

const radiusControlElement =
    document.querySelector(".radius-control");

const mapSectionElement =
    document.querySelector(".map-section");

// Close the selected property preview only when the user
// explicitly interacts outside the preview and radius control.
document.addEventListener("pointerdown", (event) => {
    if (!hotelPreviewPopup || hotelDetails.hidden) {
        return;
    }

    const target = event.target;

    if (!(target instanceof Element)) {
        return;
    }

    // Keep the preview open when interacting with:
    // 1. The property details popup.
    // 2. The radius slider.
    // 3. A property marker (its click handler selects the property).
    if (
        hotelDetails.contains(target) ||
        radiusControlElement?.contains(target) ||
        target.closest(".hotel-marker")
    ) {
        return;
    }

    closeHotelPreview();
});

let radiusPositionObserver = null;
let radiusPositionFrame = null;



function positionRadiusControl() {
    if (!radiusControlElement || !mapSectionElement) {
        return;
    }

    const mapRect = mapSectionElement.getBoundingClientRect();

    if (!mapRect.width || !mapRect.height) {
        return;
    }

    // Measure the actual visible zoom/navigation button group,
    // not its MapLibre corner-positioning wrapper.
    const navigationControl = document.querySelector(
        ".maplibregl-ctrl-bottom-right .maplibregl-ctrl-group"
    );

    const navRect = navigationControl
        ? navigationControl.getBoundingClientRect()
        : null;

    const controlWidth = 58;
    const controlHeight = 190;
    const edgeGap = 12;
    const verticalGap = 12;

    // Keep the slider close to the map's right edge.
    let rightOffset = edgeGap;

    // Align its right edge with the navigation group,
    // leaving a small horizontal gap.
    if (navRect && navRect.width) {
        rightOffset = mapRect.right - navRect.right + edgeGap;
    }

    // Prevent the slider from crossing the map's left edge.
    rightOffset = Math.max(
        edgeGap,
        Math.min(
            rightOffset,
            mapRect.width - controlWidth - edgeGap
        )
    );

    // Keep the slider directly above the visible navigation buttons.
    let bottomOffset = 112;

    if (navRect && navRect.height) {
        bottomOffset =
            mapRect.bottom - navRect.top + verticalGap;
    }

    // Keep the complete 190px slider inside the map vertically.
    const maximumBottomOffset = Math.max(
        edgeGap,
        mapRect.height - controlHeight - edgeGap
    );

    bottomOffset = Math.max(
        edgeGap,
        Math.min(bottomOffset, maximumBottomOffset)
    );

    radiusControlElement.style.setProperty(
        "position",
        "absolute",
        "important"
    );

    radiusControlElement.style.setProperty(
        "right",
        `${rightOffset}px`,
        "important"
    );

    radiusControlElement.style.setProperty(
        "bottom",
        `${bottomOffset}px`,
        "important"
    );

    radiusControlElement.style.setProperty(
        "left",
        "auto",
        "important"
    );

    radiusControlElement.style.setProperty(
        "top",
        "auto",
        "important"
    );
}

function scheduleRadiusPositionUpdate() {
    if (radiusPositionFrame !== null) {
        cancelAnimationFrame(radiusPositionFrame);
    }

    radiusPositionFrame = requestAnimationFrame(() => {
        radiusPositionFrame = null;
        positionRadiusControl();
    });
}

scheduleRadiusPositionUpdate();

window.addEventListener("resize", scheduleRadiusPositionUpdate);
window.addEventListener("orientationchange", scheduleRadiusPositionUpdate);

if (window.visualViewport) {
    window.visualViewport.addEventListener(
        "resize",
        scheduleRadiusPositionUpdate
    );
}

if (window.ResizeObserver && mapSectionElement) {
    radiusPositionObserver = new ResizeObserver(
        scheduleRadiusPositionUpdate
    );

    radiusPositionObserver.observe(mapSectionElement);

    const navigationControl = document.querySelector(
        ".maplibregl-ctrl-bottom-right .maplibregl-ctrl-group"
    );

    if (navigationControl) {
        radiusPositionObserver.observe(navigationControl);
    }
}

// Recalculate after MapLibre has completed its initial layout.
// Do not call map.resize() from a map resize callback: that can loop.
if (map) {
    map.once("load", scheduleRadiusPositionUpdate);
    map.on("resize", scheduleRadiusPositionUpdate);
}

// Collapse after the user stops interacting.
function scheduleRadiusArcCollapse() {
    clearTimeout(radiusArcIdleTimer);

    radiusArcIdleTimer = setTimeout(() => {
        if (radiusArcDragging) return;

        radiusArcControl.classList.remove("is-active");

        renderRadiusArcTicks();
    }, radiusArcIdleDelay);
}


// Pointer interaction: touch, mouse and stylus.
radiusArcControl.addEventListener("pointerdown", (event) => {
    if (event.button !== undefined && event.button !== 0) {
        return;
    }

    event.preventDefault();

    radiusArcDragging = true;
    clearTimeout(radiusZoomTimer);
    radiusZoomTimer = null;

    radiusArcStartValue = Number(radiusSlider.value);

    activateRadiusArc();

    try {
        radiusArcControl.setPointerCapture(event.pointerId);
    } catch (error) {
        // Pointer capture is an enhancement; pointer events still work without it.
    }

    updateRadiusFromPointer(event);
});


radiusArcControl.addEventListener("pointermove", (event) => {
    if (!radiusArcDragging) return;

    event.preventDefault();

    updateRadiusFromPointer(event);
});

function finishRadiusArcInteraction() {
    if (!radiusArcDragging) return;

    radiusArcDragging = false;

    const finalRadius = Number(radiusSlider.value);

    if (finalRadius !== radiusArcStartValue || radiusEditPending) {
        radiusSlider.dispatchEvent(
            new Event("change", { bubbles: true })
        );
    }
    scheduleRadiusArcCollapse();
}

radiusArcControl.addEventListener(
    "pointerup",
    finishRadiusArcInteraction
);

radiusArcControl.addEventListener(
    "pointercancel",
    finishRadiusArcInteraction
);
radiusArcControl.addEventListener(
    "lostpointercapture",
    finishRadiusArcInteraction
);

// A pointer released outside the window or a hidden tab must not leave a
// permanent drag lock. Visibility restoration commits the one queued query.
window.addEventListener("blur", () => {
    finishNativeRadiusDrag();
    finishRadiusArcInteraction();
});
document.addEventListener("visibilitychange", () => {
    if (document.hidden) {
        finishNativeRadiusDrag();
        finishRadiusArcInteraction();
    } else if (radiusEditPending) {
        scheduleRadiusCameraFit();
    }
});


// Mouse wheel interaction on desktop.
radiusArcControl.addEventListener("wheel", (event) => {
    event.preventDefault();

    activateRadiusArc();

    const currentRadius = Number(radiusSlider.value);
    const direction = Math.sign(event.deltaY);

    const newRadius = Math.max(
        MIN_SEARCH_RADIUS_KM,
        Math.min(MAX_SEARCH_RADIUS_KM, currentRadius - direction)
    );

    if (newRadius !== currentRadius) {
        radiusSlider.value = String(newRadius);

        radiusSlider.dispatchEvent(
            new Event("input", { bubbles: true })
        );

        radiusSlider.dispatchEvent(
            new Event("change", { bubbles: true })
        );
    }

    scheduleRadiusArcCollapse();
}, { passive: false });


// Keyboard accessibility.
radiusArcControl.addEventListener("keydown", (event) => {
    let value = Number(radiusSlider.value);

    if (event.key === "ArrowUp" || event.key === "ArrowRight") {
        value++;
    } else if (
        event.key === "ArrowDown" ||
        event.key === "ArrowLeft"
    ) {
        value--;
    } else if (event.key === "PageUp") {
        value += 5;
    } else if (event.key === "PageDown") {
        value -= 5;
    } else if (event.key === "Home") {
        value = Number(radiusSlider.min) || 1;
    } else if (event.key === "End") {
        value = Number(radiusSlider.max) || MAX_SEARCH_RADIUS_KM;
    } else {
        return;
    }

    event.preventDefault();

    value = Math.max(
        Number(radiusSlider.min) || 1,
        Math.min(Number(radiusSlider.max) || MAX_SEARCH_RADIUS_KM, value)
    );

    activateRadiusArc();

    radiusSlider.value = String(value);

    radiusSlider.dispatchEvent(
        new Event("input", { bubbles: true })
    );

    radiusSlider.dispatchEvent(
        new Event("change", { bubbles: true })
    );

    scheduleRadiusArcCollapse();
});


// Keep the glider synchronized if the original slider changes.
radiusSlider.addEventListener("input", () => {
    updateRadiusArcDisplay();
    renderRadiusArcTicks();
});


// Recalculate SVG geometry after a viewport resize.
window.addEventListener("resize", () => {
    updateRadiusArcGeometry();
    updateRadiusArcDisplay();
    renderRadiusArcTicks();
});


// Initial rendering.
updateRadiusArcDisplay();
renderRadiusArcTicks();
// 15. MANUAL LOCATION SEARCH

async function searchLocation() {
    return window.OnlyRoomsCustomerLocation.search(locationSearch.value, {
        button: searchLocationBtn,
        onStatus: setMapStatus,
        onLocation: setCurrentLocation
    });
}

searchLocationBtn.addEventListener("click", () => {
    void searchLocation();
});

locationSearch.addEventListener("keydown", (event) => {
    if (event.key === "Enter") {
        void searchLocation();
    }
});

// ==========================================
// 16. LOCATE ME AND REFRESH BUTTONS
// ==========================================

locateMeBtn.addEventListener("click", () => {
    requestCurrentLocation();
});

// Hourly filter
hourlyStayToggle.addEventListener("change", () => {
    invalidateNearbySelection(true);
    void fetchNearbyHotels({
        staggerHourlyRemovals: true
    });
});

// Category exchange button

refreshBtn.addEventListener("click", () => {

    apartmentsSelected = !apartmentsSelected;
    invalidateNearbySelection();

    const category = getSelectedPropertyCategory();

    discoveryHeading.textContent = category.heading;

    refreshBtn.setAttribute(
        "aria-label",
        apartmentsSelected
            ? "Switch to hotels"
            : "Switch to apartments"
    );

    // Do not interrupt an active radius transition for a category-only change.
    if (radiusMotionFrame === null && !radiusEditPending) {
        updateRadiusCircle();
        requestAnimationFrame(() => {
            if (radiusMotionFrame === null && !radiusEditPending && !hotelPreviewPopup) {
                fitMapToSearchRadius();
            }
        });
    }

// Keep the existing property search.
    void fetchNearbyHotels();
});


// ==========================================
// 17. RESPONSIVE MAP RESIZE
// ==========================================

window.addEventListener("resize", () => {
    if (!mapResizeObserver) resizeMapViewport();
});

// ONLYROOMS_LIVE_SYNC_V1: retain a refresh arriving during an existing map read.
try {

    if (typeof window.OnlyRoomsDiscoveryRefresh?.subscribe
            === "function") {

        window.OnlyRoomsDiscoveryRefresh.subscribe(
            refreshCustomerDiscovery
        );

        mapDiscoverySubscribed = true;
    }

} catch (error) {

    console.warn(
        "Discovery stream unavailable. Using periodic synchronization."
    );
}
