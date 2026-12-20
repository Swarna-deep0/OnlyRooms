(function () {
    "use strict";

    const api = Object.freeze({

        defaultFilter: "verified",

        previewUrl(value, origin) {

            if (typeof value !== "string" ||
                !value.trim()) return null;

            try {

                const url = new URL(value, origin);

                if (url.username || url.password) {
                    return null;
                }

                if (url.protocol === "https:") {
                    return url.href;
                }

                if (url.protocol === "http:" &&
                    url.origin === origin) {
                    return url.href;
                }

                return null;

            } catch {
                return null;
            }
        },

        locationAllowsActivation(property) {
            return property?.locationApprovalStatus === "VERIFIED";
        },

        locationApprovalLabel(property) {

            switch (property?.locationApprovalStatus) {

                case "VERIFIED":
                    return "Location verified";

                case "PENDING_VERIFICATION":
                    return "Location pending verification";

                case "PENDING_REVIEW":
                    return "Location change under review";

                case "INCONSISTENT":
                    return "Location requires administrator review";

                default:
                    return "Checking location approval";
            }
        },

        matches(property, filter, search) {

            if (filter === "verified" && (
                property.verificationStatus !== "VERIFIED" ||
                property.archived ||
                property.status !== "ACTIVE")) {
                return false;
            }

            if (filter === "archived" &&
                !property.archived) {
                return false;
            }

            if (filter === "pending" && (
                property.verificationStatus !== "PENDING" ||
                property.archived)) {
                return false;
            }

            const text = [
                property.propertyName,
                property.address,
                property.city,
                property.state,
                property.postalCode
            ].filter(Boolean).join(" ").toLowerCase();

            return text.includes(
                String(search || "").trim().toLowerCase()
            );
        },

        canActivate(property, session, pending) {

            return Boolean(
                property &&
                session &&
                session.live === false &&
                !property.archived &&
                !property.adminSuspended &&
                property.verificationStatus === "VERIFIED" &&
                property.status === "ACTIVE" &&
                !session.activityPending &&
                !pending
            );
        },

        presentation(property, enabled, live) {

            if (property.adminSuspended) {
                return {
                    label: "Red Flagged",
                    tone: "suspended"
                };
            }

            if (property.archived) {
                return {
                    label: "Archived",
                    tone: "archived"
                };
            }

            if (property.verificationStatus === "PENDING") {
                return {
                    label: "Pending review",
                    tone: "pending"
                };
            }

            if (property.verificationStatus === "REJECTED") {
                return {
                    label: "Verification rejected",
                    tone: "suspended"
                };
            }

            if (!enabled || typeof live !== "boolean") {
                return {
                    label: "Session unavailable",
                    tone: "neutral"
                };
            }

            return live
                ? { label: "Live", tone: "live" }
                : { label: "Offline", tone: "offline" };
        },

        visibility(property, live, pending) {

            if (!property || typeof live !== "boolean") {
                return "Current visibility is unavailable.";
            }

            if (property.adminSuspended) {
                return "Hidden from customers by administrator.";
            }

            if (property.archived) {
                return "Archived and hidden from customers.";
            }

            if (!live) {
                return "Offline and hidden from customer discovery.";
            }

            if (property.verificationStatus !== "VERIFIED" ||
                property.status !== "ACTIVE" ||
                property.availabilityStatus !== "AVAILABLE" ||
                pending) {

                return "Session ON, but currently ineligible for customer discovery.";
            }

            return "Session ON. Discovery is subject to server eligibility and search filters.";
        }
    });

    if (typeof module === "object" && module.exports) {
        module.exports = api;
    } else {
        window.OnlyRoomsLandlordState = api;
    }
})();
