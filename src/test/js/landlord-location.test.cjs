const {test} = require("node:test");
const assert = require("node:assert/strict");

const {
    validPoint,
    normalizeLocation,
    completeLocation
} = require(
    "../../main/resources/static/js/landlord-location.js"
);

const feature = {
    geometry: {
        coordinates: [88.36, 22.57]
    },
    properties: {
        street: "Main Road",
        city: "Kolkata",
        state: "West Bengal",
        postcode: "700001"
    }
};

test("Longitude and latitude remain in correct order", () => {

    const location = normalizeLocation(
        feature, 88.3639, 22.5726
    );

    assert.equal(location.longitude, 88.3639);
    assert.equal(location.latitude, 22.5726);
});

test("Selected pin coordinates are preserved", () => {

    const location = normalizeLocation(
        feature, 88.4, 22.6
    );

    assert.equal(location.longitude, 88.4);
    assert.equal(location.latitude, 22.6);
});

test("Valid reverse-geocoded location is complete", () => {

    assert.equal(
        completeLocation(
            normalizeLocation(feature, 88.36, 22.57)
        ),
        true
    );
});

test("Missing postal code prevents submission", () => {

    const location = normalizeLocation({
        properties: {
            ...feature.properties,
            postcode: ""
        }
    }, 88.36, 22.57);

    assert.equal(completeLocation(location), false);
});

test("Invalid coordinates are rejected", () => {

    assert.equal(validPoint(181, 22), false);
    assert.equal(validPoint(88, 91), false);
    assert.equal(validPoint(NaN, 22), false);
    assert.equal(validPoint(null, null), false);
    assert.equal(validPoint("", ""), false);
});

test("Backend address limits are enforced", () => {

    const location = normalizeLocation(
        feature, 88.36, 22.57
    );

    assert.equal(
        completeLocation({
            ...location,
            address: "a".repeat(301)
        }),
        false
    );

    assert.equal(
        completeLocation({
            ...location,
            postalCode: "1".repeat(13)
        }),
        false
    );
});

test("Missing geocoding fields are not fabricated", () => {

    const location = normalizeLocation(
        {}, 88.36, 22.57
    );

    assert.equal(location.address, "");
    assert.equal(location.city, "");
    assert.equal(location.state, "");
    assert.equal(location.postalCode, "");

    assert.equal(completeLocation(location), false);
});
