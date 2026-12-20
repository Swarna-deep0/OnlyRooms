const { test } = require("node:test");
const assert = require("node:assert/strict");

const State = require(
    "../../main/resources/static/js/landlord-state.js"
);

const property = {
    propertyName: "OnlyRooms Test Hotel",
    city: "Kolkata",
    verificationStatus: "VERIFIED",
    status: "ACTIVE",
    availabilityStatus: "AVAILABLE",
    archived: false,
    adminSuspended: false
};

const offline = {
    live: false,
    activityPending: false
};

test("All properties filter includes verified and pending", () => {

    assert.equal(
        State.matches(property, "all", ""),
        true
    );

    assert.equal(
        State.matches(
            {...property, verificationStatus: "PENDING"},
            "all",
            ""
        ),
        true
    );
});

test("Verified and pending filters are independent", () => {

    assert.equal(
        State.matches(property, "verified", ""),
        true
    );

    assert.equal(
        State.matches(property, "pending", ""),
        false
    );

    assert.equal(
        State.matches(
            {...property, verificationStatus: "PENDING"},
            "pending",
            ""
        ),
        true
    );
});

test("Search and selected filter work together", () => {

    assert.equal(
        State.matches(property, "verified", "kolkata"),
        true
    );

    assert.equal(
        State.matches(property, "pending", "kolkata"),
        false
    );

    assert.equal(
        State.matches(property, "verified", "Delhi"),
        false
    );
});

test("Eligible offline property can be activated", () => {

    assert.equal(
        State.canActivate(property, offline, false),
        true
    );
});

test("Suspended property cannot be activated", () => {

    assert.equal(
        State.canActivate(
            {...property, adminSuspended: true},
            offline,
            false
        ),
        false
    );
});

test("Pending, archived and inactive properties cannot activate", () => {

    for (const changes of [
        {verificationStatus: "PENDING"},
        {archived: true},
        {status: "INACTIVE"}
    ]) {

        assert.equal(
            State.canActivate(
                {...property, ...changes},
                offline,
                false
            ),
            false
        );
    }
});

test("Pending location and activity synchronization block activation", () => {

    assert.equal(
        State.canActivate(property, offline, true),
        false
    );

    assert.equal(
        State.canActivate(
            property,
            {...offline, activityPending: true},
            false
        ),
        false
    );
});

test("Suspension overrides the displayed live badge", () => {

    assert.deepEqual(
        State.presentation(
            {...property, adminSuspended: true},
            true,
            true
        ),
        {
            label: "Red Flagged",
            tone: "suspended"
        }
    );
});

test("Live and offline badges follow server state", () => {

    assert.equal(
        State.presentation(property, true, true).label,
        "Live"
    );

    assert.equal(
        State.presentation(property, true, false).label,
        "Offline"
    );

    assert.equal(
        State.presentation(property, false, true).label,
        "Session unavailable"
    );
});

test("Offline and suspended visibility is correctly described", () => {

    assert.match(
        State.visibility(property, false, false),
        /hidden/
    );

    assert.match(
        State.visibility(
            {...property, adminSuspended: true},
            true,
            false
        ),
        /Hidden/
    );

    assert.match(
        State.visibility(
            {...property, availabilityStatus: "OCCUPIED"},
            true,
            false
        ),
        /ineligible/
    );
});


test("Verified properties are the default dashboard view", () => {

    assert.equal(State.defaultFilter, "verified");

    assert.equal(
        State.matches(property, State.defaultFilter, ""),
        true
    );

    assert.equal(
        State.matches(
            {...property, verificationStatus: "PENDING"},
            State.defaultFilter,
            ""
        ),
        false
    );
});

test("Thumbnail URLs reject unsafe protocols and credentials", () => {

    const origin = "http://localhost:8081";

    for (const value of [
        "javascript:alert(1)",
        "data:text/html,test",
        "file:///tmp/photo.jpg",
        "https://user:password@example.com/photo.jpg",
        "http://external.example/photo.jpg"
    ]) {

        assert.equal(
            State.previewUrl(value, origin),
            null
        );
    }

    assert.equal(
        State.previewUrl("/images/hotel.jpg", origin),
        origin + "/images/hotel.jpg"
    );

    assert.equal(
        State.previewUrl(
            "https://example.com/photo.jpg",
            origin
        ),
        "https://example.com/photo.jpg"
    );
});


test("Archived properties are excluded from verified view", () => {

    const archived = {
        ...property,
        archived: true
    };

    assert.equal(
        State.matches(archived, "verified", ""),
        false
    );

    assert.equal(
        State.matches(archived, "archived", ""),
        true
    );

    assert.equal(
        State.matches(archived, "all", ""),
        true
    );
});

test("Offline verified properties remain in the main catalogue", () => {

    assert.equal(
        State.matches(
            {...property, liveSession: false},
            "verified",
            ""
        ),
        true
    );
});
