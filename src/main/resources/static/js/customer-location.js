(function (root, factory) {
    "use strict";
    if (typeof module === "object" && module.exports) module.exports = {create: factory};
    else root.OnlyRoomsCustomerLocation = factory(root);
})(typeof window !== "undefined" ? window : globalThis, function (env) {
    "use strict";
    let generation = 0;
    let controller = null;
    let timeout = null;
    let activeButton = null;

    function cancel() {
        generation += 1;
        controller?.abort(); controller = null;
        if (timeout !== null) env.clearTimeout(timeout);
        timeout = null;
        if (activeButton) {
            activeButton.disabled = false;
            activeButton.removeAttribute("aria-busy");
        }
        activeButton = null;
    }

    function begin(options) {
        cancel();
        activeButton = options.button || null;
        if (activeButton) {
            activeButton.disabled = true;
            activeButton.setAttribute("aria-busy", "true");
        }
        return generation;
    }

    function finish(version) {
        if (version === generation) cancel();
    }

    function point(coordinates) {
        if (!Array.isArray(coordinates) || coordinates.length < 2 ||
            typeof coordinates[0] !== "number" || typeof coordinates[1] !== "number" ||
            !Number.isFinite(coordinates[0]) || !Number.isFinite(coordinates[1]) ||
            Math.abs(coordinates[0]) > 180 || Math.abs(coordinates[1]) > 90) {
            throw new Error("The location service returned invalid coordinates.");
        }
        return [coordinates[0], coordinates[1]];
    }

    async function search(query, options) {
        const text = String(query || "").trim();
        if (text.length < 3 || text.length > 160) {
            cancel(); options.onStatus("Enter a location between 3 and 160 characters."); return;
        }
        const version = begin(options);
        const pending = new AbortController();
        controller = pending;
        let timedOut = false;
        timeout = env.setTimeout(() => { timedOut = true; pending.abort(); }, 12000);
        options.onStatus("Searching for location…");
        try {
            const response = await env.fetch("/api/public/locations/search?q=" + encodeURIComponent(text), {
                headers: {Accept: "application/json"}, credentials: "omit", redirect: "error",
                cache: "no-store", signal: pending.signal
            });
            if (version !== generation) return;
            if (!response.ok) {
                if (response.status === 429) throw new Error("Location search is busy. Please try again in a moment.");
                if (response.status === 503) throw new Error("Location search is temporarily unavailable. You can still use the location button.");
                throw new Error("Location search failed. Please try again.");
            }
            const data = await response.json();
            if (version !== generation) return;
            const feature = data?.features?.find(value => value?.geometry?.type === "Point");
            if (!feature) throw new Error("Location not found. Try another city or area.");
            options.onLocation(point(feature.geometry.coordinates), 13);
        } catch (error) {
            if (version === generation && (!pending.signal.aborted || timedOut)) {
                options.onStatus(timedOut ? "Location search timed out. Please try again." : error.message || "Location search failed. Please try again.");
            }
        } finally { finish(version); }
    }

    function locate(options) {
        const version = begin(options);
        if (!env.navigator?.geolocation) {
            options.onStatus("Location detection is unavailable. Search for a city or area.");
            finish(version); return;
        }
        options.onStatus("Finding your current location…");
        timeout = env.setTimeout(() => {
            if (version !== generation) return;
            options.onStatus("Location detection timed out. Search for a city or area, or try again.");
            finish(version);
        }, 14000);
        try {
            env.navigator.geolocation.getCurrentPosition(position => {
                if (version !== generation) return;
                try {
                    options.onLocation(point([position.coords.longitude, position.coords.latitude]), 13);
                } catch (error) { options.onStatus(error.message); }
                finally { finish(version); }
            }, error => {
                if (version !== generation) return;
                options.onStatus(error.code === 1
                    ? "Allow location access in your browser, or search for a city or area."
                    : "Unable to detect your location. Search for a city or area, or try again.");
                finish(version);
            }, {enableHighAccuracy: false, maximumAge: 30000, timeout: 12000});
        } catch {
            if (version === generation) options.onStatus("Location detection is unavailable. Search for a city or area.");
            finish(version);
        }
    }

    env.addEventListener?.("pagehide", cancel);
    return Object.freeze({search, locate, cancel});
});
