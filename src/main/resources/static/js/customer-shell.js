/* OnlyRooms customer header. Keeps the existing map controls and listeners. */
(function (root, factory) {
    "use strict";
    const shell = factory();
    if (typeof module === "object" && module.exports) {
        module.exports = shell;
    } else {
        root.OnlyRoomsCustomerShell = shell;
        const start = () => shell.mount(root.document, root);
        if (root.document.readyState === "loading") {
            root.document.addEventListener("DOMContentLoaded", start, {once: true});
        } else {
            start();
        }
    }
})(typeof window !== "undefined" ? window : globalThis, function () {
    "use strict";

    const mounted = new WeakSet();
    const SVG_NS = "http://www.w3.org/2000/svg";

    function isPasswordRecoveryLink(link, baseUrl) {
        if (!link || link.tagName !== "A") return false;
        try {
            const base = new URL(baseUrl);
            const target = new URL(link.getAttribute("href") || "", base);
            return target.origin === base.origin &&
                /(?:^|\/)forgot-password(?:\.html)?\/?$/i.test(target.pathname);
        } catch {
            return false;
        }
    }

    function targetIcon(document) {
        const svg = document.createElementNS(SVG_NS, "svg");
        svg.setAttribute("viewBox", "0 0 24 24");
        svg.setAttribute("width", "21");
        svg.setAttribute("height", "21");
        svg.setAttribute("fill", "none");
        svg.setAttribute("stroke", "currentColor");
        svg.setAttribute("stroke-width", "1.8");
        svg.setAttribute("stroke-linecap", "round");
        svg.setAttribute("aria-hidden", "true");
        svg.setAttribute("focusable", "false");
        for (const radius of [7, 2.5]) {
            const circle = document.createElementNS(SVG_NS, "circle");
            circle.setAttribute("cx", "12");
            circle.setAttribute("cy", "12");
            circle.setAttribute("r", String(radius));
            svg.appendChild(circle);
        }
        const path = document.createElementNS(SVG_NS, "path");
        path.setAttribute("d", "M12 2v3m0 14v3M2 12h3m14 0h3");
        svg.appendChild(path);
        return svg;
    }

    function mount(document, window) {
        if (!document?.body || mounted.has(document)) return false;
        const header = document.querySelector(".topbar") ||
            document.querySelector(".hotel-topbar");
        const actions = header?.querySelector(".topbar-actions");
        if (!header || !actions) return false;

        document.body.classList.add("or-customer-shell");
        const controls = document.querySelector(".map-controls") ||
            document.querySelector(".customer-search");
        const input = document.getElementById("locationSearch");
        const searchButton = document.getElementById("searchLocationBtn");
        const locationButton = document.getElementById("locateMeBtn");

        if (controls && input && searchButton && locationButton &&
                controls.contains(input) && controls.contains(searchButton) &&
                controls.contains(locationButton)) {
            // Move the nodes themselves: map.js retains its exact references,
            // typed query, focus, and already-attached event listeners.
            controls.classList.remove("map-controls");
            controls.classList.add("customer-search");
            controls.setAttribute("role", "search");
            controls.setAttribute("aria-label", "Search locations");
            header.insertBefore(controls, actions);
            header.classList.add("customer-header-with-search");

            locationButton.setAttribute("type", "button");
            locationButton.setAttribute("aria-label", "Find current location");
            locationButton.setAttribute("title", "Find current location");
            locationButton.replaceChildren(targetIcon(document));
        }

        // Recovery remains available in the sign-in dialog and its own page.
        for (const link of actions.querySelectorAll("a")) {
            if (isPasswordRecoveryLink(link, window.location.href)) link.remove();
        }

        const host = document.getElementById("becomeHostBtn");
        if (host && header.contains(host)) {
            if (host.tagName === "A") {
                host.setAttribute("href", "/dashboard");
            } else {
                host.setAttribute("type", "button");
                host.addEventListener("click", () => {
                    window.location.assign("/dashboard");
                });
            }
        }

        const account = document.getElementById("accountBtn");
        if (account && header.contains(account)) {
            account.setAttribute("type", "button");
            account.setAttribute("aria-haspopup", "dialog");
            const notice = document.createElement("p");
            notice.className = "customer-header-notice";
            notice.setAttribute("role", "status");
            notice.setAttribute("aria-live", "polite");
            notice.hidden = true;
            header.appendChild(notice);

            const showFailure = () => {
                notice.textContent = "Account could not open. Please try again.";
                notice.hidden = false;
            };
            account.addEventListener("click", event => {
                event.preventDefault();
                notice.hidden = true;
                try {
                    const customer = window.OnlyRoomsCustomerAccount;
                    if (typeof customer?.open !== "function") {
                        showFailure();
                        return;
                    }
                    Promise.resolve(customer.open("menu")).catch(showFailure);
                } catch {
                    showFailure();
                }
            });
        }

        mounted.add(document);
        return true;
    }

    return Object.freeze({mount, isPasswordRecoveryLink});
});
