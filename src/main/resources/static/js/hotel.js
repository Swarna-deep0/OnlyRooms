"use strict";

// ==========================================
// ONLYROOMS - HOTEL DETAILS PAGE
// ==========================================

// ==========================================
// 1. DOM ELEMENT REFERENCES
// ==========================================

const hotelLoading = document.getElementById("hotelLoading");
const hotelError = document.getElementById("hotelError");
const hotelErrorMessage = document.getElementById("hotelErrorMessage");
const hotelContent = document.getElementById("hotelContent");

const hotelName = document.getElementById("hotelName");
const hotelType = document.getElementById("hotelType");
const hotelAddress = document.getElementById("hotelAddress");
const hotelAvailability = document.getElementById("hotelAvailability");

const hotelMainImage = document.getElementById("hotelMainImage");
const hotelGalleryPlaceholder = document.getElementById("hotelGalleryPlaceholder");
const galleryPreviousBtn = document.getElementById("galleryPreviousBtn");
const galleryNextBtn = document.getElementById("galleryNextBtn");
const galleryCounter = document.getElementById("galleryCounter");
const hotelThumbnailList = document.getElementById("hotelThumbnailList");

const hotelDescription = document.getElementById("hotelDescription");
const roomDescription = document.getElementById("roomDescription");
const hotelAmenities = document.getElementById("hotelAmenities");

const hotelFullAddress = document.getElementById("hotelFullAddress");
const hotelDistance = document.getElementById("hotelDistance");
const hotelLocationMap = document.getElementById("hotelLocationMap");
const openDirectionsBtn = document.getElementById("openDirectionsBtn");

const hotelPrice = document.getElementById("hotelPrice");
const bookingPropertyType = document.getElementById("bookingPropertyType");
const bookingAvailability = document.getElementById("bookingAvailability");
const bookingDistance = document.getElementById("bookingDistance");

const requestBookingBtn = document.getElementById("requestBookingBtn");


// ==========================================
// 2. URL PARAMETERS
// ==========================================

const urlParams = new URLSearchParams(window.location.search);

const propertyId = urlParams.get("id");

const originLatitude = Number(urlParams.get("originLat"));
const originLongitude = Number(urlParams.get("originLng"));

const hasValidOrigin =
    urlParams.has("originLat") &&
    urlParams.has("originLng") &&
    Number.isFinite(originLatitude) &&
    Number.isFinite(originLongitude) &&
    originLatitude >= -90 &&
    originLatitude <= 90 &&
    originLongitude >= -180 &&
    originLongitude <= 180;


// ==========================================
// 3. PAGE STATE
// ==========================================

let currentHotel = null;

let hotelPhotos = [];

let currentPhotoIndex = 0;

let hotelMap = null;

let hotelMapMarker = null;


// ==========================================
// 4. API CONFIGURATION
// ==========================================

const HOTEL_API_URL = "/api/properties/public/";


// ==========================================
// 5. PAGE STATE HELPERS
// ==========================================

function showLoading() {
    hotelLoading.hidden = false;
    hotelError.hidden = true;
    hotelContent.hidden = true;
}

function showHotelContent() {
    hotelLoading.hidden = true;
    hotelError.hidden = true;
    hotelContent.hidden = false;
}

function showError(message) {
    window.OnlyRoomsCustomerAccount?.setProperty(null);
    hotelLoading.hidden = true;
    hotelContent.hidden = true;
    hotelError.hidden = false;

    hotelErrorMessage.textContent = message;
}


// ==========================================
// 6. SAFE TEXT HELPERS
// ==========================================

function setText(element, value, fallback = "Not provided") {
    if (!element) return;

    if (
        value === null ||
        value === undefined ||
        String(value).trim() === ""
    ) {
        element.textContent = fallback;
        return;
    }

    element.textContent = String(value);
}


function formatPropertyType(type) {
    if (!type) return "Property";

    return String(type)
        .toLowerCase()
        .split("_")
        .map(word =>
            word.charAt(0).toUpperCase() + word.slice(1)
        )
        .join(" ");
}


// ==========================================
// 7. PRICE FORMATTING
// ==========================================

function formatHotelPrice(price) {
    const numericPrice = Number(price);

    if (
        price === null ||
        price === undefined ||
        price === "" ||
        !Number.isFinite(numericPrice) ||
        numericPrice <= 0
    ) {
        return "Price not provided";
    }

    return `₹${numericPrice.toLocaleString("en-IN")} / night`;
}


// ==========================================
// 8. ADDRESS FORMATTING
// ==========================================

function getFullAddress(hotel) {
    return [
        hotel.address,
        hotel.city,
        hotel.state
    ]
        .filter(value =>
            value !== null &&
            value !== undefined &&
            String(value).trim() !== ""
        )
        .join(", ");
}


// ==========================================
// 9. HOTEL HEADER
// ==========================================

function displayHotelHeader(hotel) {

    setText(
        hotelName,
        hotel.propertyName,
        "Unnamed hotel"
    );

    const formattedType = formatPropertyType(hotel.propertyType);

    setText(hotelType, formattedType);

    setText(hotelAddress, getFullAddress(hotel));

    setText(hotelFullAddress, getFullAddress(hotel));

    const isAvailable =
        hotel.availabilityStatus === "AVAILABLE";

    setText(
        hotelAvailability,
        isAvailable ? "Available" : "Unavailable"
    );

    hotelAvailability.classList.toggle(
        "availability-badge",
        true
    );

    bookingPropertyType.textContent = formattedType;

    bookingAvailability.textContent =
        isAvailable ? "Available" : "Unavailable";

    hotelPrice.textContent =
        formatHotelPrice(hotel.nightlyPrice);

    document.title =
        `${hotel.propertyName || "Hotel Details"} | OnlyRooms`;
}


// ==========================================
// 10. HOTEL DESCRIPTION
// ==========================================

function displayHotelDescription(hotel) {

    setText(
        hotelDescription,
        hotel.description,
        "No hotel description has been provided."
    );

    setText(
        roomDescription,
        hotel.roomDescription,
        "Room information has not been provided by the hotel partner."
    );
}


// ==========================================
// 11. PHOTO URL VALIDATION
// ==========================================

function isValidPhotoUrl(value) {

    if (typeof value !== "string" || !value.trim()) {
        return false;
    }

    try {
        const url = new URL(value);

        return (
            url.protocol === "https:" ||
            url.protocol === "http:"
        );

    } catch {
        return false;
    }
}


// ==========================================
// 12. HOTEL PHOTO GALLERY
// ==========================================

function displayHotelGallery(photos) {

    hotelPhotos = Array.isArray(photos)
        ? photos.filter(isValidPhotoUrl)
        : [];

    currentPhotoIndex = 0;

    hotelThumbnailList.replaceChildren();

    if (hotelPhotos.length === 0) {

        hotelMainImage.hidden = true;
        hotelMainImage.removeAttribute("src");

        hotelGalleryPlaceholder.hidden = false;

        galleryPreviousBtn.hidden = true;
        galleryNextBtn.hidden = true;
        galleryCounter.hidden = true;

        return;
    }

    hotelGalleryPlaceholder.hidden = true;

    hotelMainImage.hidden = false;

    galleryPreviousBtn.hidden = hotelPhotos.length < 2;
    galleryNextBtn.hidden = hotelPhotos.length < 2;

    hotelPhotos.forEach((photoUrl, index) => {

        const thumbnailButton = document.createElement("button");

        thumbnailButton.type = "button";
        thumbnailButton.className = "hotel-thumbnail";

        thumbnailButton.setAttribute(
            "aria-label",
            `View photograph ${index + 1}`
        );

        const image = document.createElement("img");

        image.src = photoUrl;
        image.alt = `Hotel photograph ${index + 1}`;
        image.loading = "lazy";

        image.onerror = () => {
            thumbnailButton.remove();
        };

        thumbnailButton.appendChild(image);

        thumbnailButton.addEventListener("click", () => {
            currentPhotoIndex = index;
            updateMainPhoto();
        });

        hotelThumbnailList.appendChild(thumbnailButton);
    });

    updateMainPhoto();
}


function updateMainPhoto() {

    if (hotelPhotos.length === 0) {
        return;
    }

    const photoUrl = hotelPhotos[currentPhotoIndex];

    hotelMainImage.hidden = false;
    hotelGalleryPlaceholder.hidden = true;

    hotelMainImage.onload = () => {
        hotelMainImage.hidden = false;
        hotelGalleryPlaceholder.hidden = true;
    };

    hotelMainImage.onerror = () => {

        hotelMainImage.hidden = true;

        hotelGalleryPlaceholder.hidden = false;

        hotelGalleryPlaceholder.querySelector("p").textContent =
            "Photograph unavailable";

        galleryCounter.hidden = true;
    };

    hotelMainImage.src = photoUrl;

    galleryCounter.hidden = false;

    galleryCounter.textContent =
        `${currentPhotoIndex + 1} / ${hotelPhotos.length}`;

    const thumbnails =
        hotelThumbnailList.querySelectorAll(".hotel-thumbnail");

    thumbnails.forEach((thumbnail, index) => {

        thumbnail.classList.toggle(
            "active",
            index === currentPhotoIndex
        );

    });
}


// Previous photograph

galleryPreviousBtn.addEventListener("click", () => {

    if (hotelPhotos.length < 2) return;

    currentPhotoIndex =
        (currentPhotoIndex - 1 + hotelPhotos.length) %
        hotelPhotos.length;

    updateMainPhoto();
});


// Next photograph

galleryNextBtn.addEventListener("click", () => {

    if (hotelPhotos.length < 2) return;

    currentPhotoIndex =
        (currentPhotoIndex + 1) %
        hotelPhotos.length;

    updateMainPhoto();
});


// ==========================================
// 13. AMENITIES
// ==========================================

function displayAmenities(amenities) {

    hotelAmenities.replaceChildren();

    if (!Array.isArray(amenities) || amenities.length === 0) {

        const message = document.createElement("p");

        message.className = "empty-message";

        message.textContent =
            "No amenities have been provided by the hotel partner.";

        hotelAmenities.appendChild(message);

        return;
    }

    amenities.forEach(amenity => {

        if (
            typeof amenity !== "string" ||
            !amenity.trim()
        ) {
            return;
        }

        const item = document.createElement("div");

        item.className = "amenity-item";

        const icon = document.createElement("span");

        icon.className = "amenity-icon";

        icon.textContent =
            amenity.trim().charAt(0).toUpperCase();

        const name = document.createElement("span");

        name.textContent = amenity.trim();

        item.appendChild(icon);
        item.appendChild(name);

        hotelAmenities.appendChild(item);
    });

    if (hotelAmenities.children.length === 0) {

        const message = document.createElement("p");

        message.className = "empty-message";

        message.textContent = "No amenities provided.";

        hotelAmenities.appendChild(message);
    }
}


// ==========================================
// 14. HAVERSINE DISTANCE CALCULATION
// ==========================================

function calculateDistanceKm(
    latitude1,
    longitude1,
    latitude2,
    longitude2
) {

    const toRadians = degrees =>
        degrees * Math.PI / 180;

    const lat1 = toRadians(latitude1);
    const lat2 = toRadians(latitude2);

    const differenceLatitude =
        toRadians(latitude2 - latitude1);

    const differenceLongitude =
        toRadians(longitude2 - longitude1);

    const a =
        Math.sin(differenceLatitude / 2) ** 2 +
        Math.cos(lat1) *
        Math.cos(lat2) *
        Math.sin(differenceLongitude / 2) ** 2;

    const c = 2 * Math.atan2(
        Math.sqrt(a),
        Math.sqrt(1 - a)
    );

    return 6371 * c;
}


function formatDistance(distanceKm) {

    if (!Number.isFinite(distanceKm)) {
        return "Distance unavailable";
    }

    if (distanceKm < 1) {
        return `${Math.round(distanceKm * 1000)} m away`;
    }

    return `${distanceKm.toFixed(1)} km away`;
}


// ==========================================
// 15. DISPLAY CUSTOMER DISTANCE
// ==========================================

function displayHotelDistance(hotel) {

    const latitude = Number(hotel.latitude);
    const longitude = Number(hotel.longitude);

    const hasValidHotelCoordinates =
        Number.isFinite(latitude) &&
        Number.isFinite(longitude) &&
        latitude >= -90 &&
        latitude <= 90 &&
        longitude >= -180 &&
        longitude <= 180;

    if (!hasValidOrigin || !hasValidHotelCoordinates) {

        setText(
            hotelDistance,
            null,
            "Distance unavailable"
        );

        setText(
            bookingDistance,
            null,
            "Unavailable"
        );

        return;
    }

    const distanceKm = calculateDistanceKm(
        originLatitude,
        originLongitude,
        latitude,
        longitude
    );

    const formattedDistance =
        formatDistance(distanceKm);

    hotelDistance.textContent =
        `From your selected location: ${formattedDistance}`;

    bookingDistance.textContent =
        formattedDistance;
}


// ==========================================
// 16. HOTEL LOCATION MAP
// ==========================================

function displayHotelMap(hotel) {

    const latitude = Number(hotel.latitude);
    const longitude = Number(hotel.longitude);

    if (
        !Number.isFinite(latitude) ||
        !Number.isFinite(longitude) ||
        latitude < -90 ||
        latitude > 90 ||
        longitude < -180 ||
        longitude > 180
    ) {

        hotelLocationMap.textContent =
            "Hotel location is unavailable.";

        hotelLocationMap.style.display = "grid";
        hotelLocationMap.style.placeItems = "center";

        return;
    }

    if (typeof maplibregl === "undefined") {

        hotelLocationMap.textContent =
            "Unable to load the location map.";

        return;
    }

    const coordinates = [longitude, latitude];

    const hotelMarker = document.createElement("div");

    hotelMarker.style.width = "32px";
    hotelMarker.style.height = "32px";
    hotelMarker.style.borderRadius = "50%";
    hotelMarker.style.background = "#2478D4";
    hotelMarker.style.border = "4px solid #FFFFFF";
    hotelMarker.style.boxShadow =
        "0 2px 9px rgba(0, 0, 0, 0.25)";

    try {

        hotelMap = new maplibregl.Map({

            container: "hotelLocationMap",

            style: "https://basemaps.cartocdn.com/gl/positron-gl-style/style.json",

            center: coordinates,

            zoom: 14,

            attributionControl: {
                compact: true
            }

        });

        hotelMap.addControl(
            new maplibregl.NavigationControl(),
            "top-right"
        );

        hotelMapMarker = new maplibregl.Marker({
            element: hotelMarker,
            anchor: "center"
        })
            .setLngLat(coordinates)
            .addTo(hotelMap);

        hotelMap.on("error", event => {
            console.error(
                "[OnlyRooms] Hotel map error:",
                event.error
            );
        });

    } catch (error) {

        console.error(
            "[OnlyRooms] Could not initialize hotel map:",
            error
        );

        hotelLocationMap.textContent =
            "Unable to display the hotel location map.";
    }

    // Google Maps directions link

    openDirectionsBtn.href =
        `https://www.google.com/maps/dir/?api=1&destination=${latitude},${longitude}`;
}


// ==========================================
// 17. DISPLAY ALL HOTEL INFORMATION
// ==========================================

function displayHotelDetails(hotel) {

    currentHotel = hotel;

    displayHotelHeader(hotel);

    displayHotelDescription(hotel);

    displayHotelGallery(hotel.roomPhotos);

    displayAmenities(hotel.amenities);

    displayHotelDistance(hotel);

    // Public availability remains authoritative; submission rechecks it on the server.
    window.OnlyRoomsCustomerAccount?.setProperty(hotel);

    // Make the hotel details section visible first.
    showHotelContent();

    // Initialize the map after its container becomes visible.
    displayHotelMap(hotel);

    // Recalculate the map dimensions after browser layout.
    requestAnimationFrame(() => {
        if (hotelMap) {
            hotelMap.resize();
        }
    });
}


// ==========================================
// 18. FETCH HOTEL DETAILS FROM BACKEND
// ==========================================

async function fetchHotelDetails() {

    showLoading();

    if (!propertyId || !propertyId.trim()) {

        showError(
            "No hotel ID was provided. Please return to the hotel map and select a hotel."
        );

        return;
    }

    try {

        const response = await fetch(
            `${HOTEL_API_URL}${encodeURIComponent(propertyId)}`,
            {
                method: "GET",

                headers: {
                    "Accept": "application/json"
                }
            }
        );

        if (response.status === 404) {

            showError(
                "This hotel is unavailable or is no longer listed on OnlyRooms."
            );

            return;
        }

        if (!response.ok) {

            console.error(
                "[OnlyRooms] Hotel API HTTP status:",
                response.status
            );

            showError(
                "Unable to retrieve hotel information. Please try again later."
            );

            return;
        }

        const hotel = await response.json();

        console.log(
            "[OnlyRooms] Hotel details received:",
            hotel
        );

        if (
            !hotel ||
            !hotel.id ||
            hotel.id !== propertyId
        ) {

            showError(
                "The hotel information returned by the server is invalid."
            );

            return;
        }

        displayHotelDetails(hotel);

    } catch (error) {

        console.error(
            "[OnlyRooms] Hotel details request failed:",
            error
        );

        showError(
            "Unable to connect to OnlyRooms. Check your internet connection and try again."
        );
    }
}


// ==========================================
// 19. PAGE INITIALIZATION
// ==========================================

document.addEventListener("DOMContentLoaded", () => {

    console.log("[OnlyRooms] Hotel details page initialized.");

    console.log(
        "[OnlyRooms] Selected hotel ID:",
        propertyId
    );

    console.log(
        "[OnlyRooms] Customer location available:",
        hasValidOrigin
    );

    void fetchHotelDetails();

});

/* Revalidate an already displayed public property. */

let publicVisibilityCheckRunning = false;

async function revalidatePublicHotelVisibility() {

    if (document.hidden ||
        publicVisibilityCheckRunning ||
        !propertyId ||
        !hotelLoading.hidden) return;

    publicVisibilityCheckRunning = true;

    try {

        const response = await fetch(
            HOTEL_API_URL + encodeURIComponent(propertyId),
            {
                headers: {Accept: "application/json"},
                cache: "no-store",
                credentials: "omit",
                redirect: "error",
                signal: AbortSignal.timeout(10000)
            }
        );

        if (response.status === 404) {

            currentHotel = null;

            showError(
                "This property is currently unavailable on OnlyRooms."
            );

            return;
        }

        if (!response.ok) {

            currentHotel = null;

            showError(
                "Current property availability could not be verified."
            );

            return;
        }

        const hotel = await response.json();

        if (hotel?.id !== propertyId) {
            throw new Error("Invalid property response.");
        }

        if (!currentHotel || hotelContent.hidden) {
            displayHotelDetails(hotel);
        }

    } catch (error) {

        currentHotel = null;

        showError(
            "Unable to verify current property availability."
        );

    } finally {
        publicVisibilityCheckRunning = false;
    }
}

// ONLYROOMS HOTEL REFRESH COORDINATOR

let hotelRefreshPending = false;
let hotelRefreshRunning = false;
let hotelRefreshTimer = null;
let hotelLastRefresh = -Infinity;

function requestHotelVisibilityRefresh() {

    hotelRefreshPending = true;

    scheduleHotelVisibilityRefresh();
}

function scheduleHotelVisibilityRefresh() {

    if (!hotelRefreshPending ||
        document.hidden ||
        !propertyId ||
        hotelRefreshRunning ||
        hotelRefreshTimer !== null) {

        return;
    }

    const delay = Math.max(
        150,
        1000 - (performance.now() - hotelLastRefresh),
        publicVisibilityCheckRunning || !hotelLoading.hidden
            ? 500 : 0
    );

    hotelRefreshTimer = setTimeout(() => {

        hotelRefreshTimer = null;

        if (document.hidden || !propertyId) return;

        if (publicVisibilityCheckRunning ||
            !hotelLoading.hidden) {

            scheduleHotelVisibilityRefresh();
            return;
        }

        void executeHotelVisibilityRefresh();

    }, delay);
}

async function executeHotelVisibilityRefresh() {

    if (hotelRefreshRunning || document.hidden) return;

    hotelRefreshPending = false;
    hotelRefreshRunning = true;
    hotelLastRefresh = performance.now();

    try {

        await revalidatePublicHotelVisibility();

    } catch (error) {

        console.warn("Property synchronization failed.");

    } finally {

        hotelRefreshRunning = false;

        // Retain notifications received during the request.
        scheduleHotelVisibilityRefresh();
    }
}

let hotelDiscoverySubscribed = false;

try {

    if (typeof window.OnlyRoomsDiscoveryRefresh?.subscribe
            === "function") {

        window.OnlyRoomsDiscoveryRefresh.subscribe(
            requestHotelVisibilityRefresh
        );

        hotelDiscoverySubscribed = true;
    }

} catch (error) {

    console.warn("Using periodic property synchronization.");
}

// Controlled fallback for missed events.
const HOTEL_FALLBACK_MS =
    hotelDiscoverySubscribed ? 15000 : 5000;

setInterval(() => {

    if (!hotelDiscoverySubscribed &&
        !document.hidden && propertyId &&
        (hotelRefreshPending ||
         performance.now() - hotelLastRefresh >=
            HOTEL_FALLBACK_MS)) {

        requestHotelVisibilityRefresh();
    }

}, HOTEL_FALLBACK_MS);

document.addEventListener("visibilitychange", () => {

    if (!document.hidden) {

        if (!hotelDiscoverySubscribed) {
            requestHotelVisibilityRefresh();
        }

    } else if (hotelRefreshTimer !== null) {

        clearTimeout(hotelRefreshTimer);
        hotelRefreshTimer = null;
    }
});

