const {test} = require("node:test");
const assert = require("node:assert/strict");

const {
    normalizeLocation,
    completeLocation
} = require(
    "../../main/resources/static/js/landlord-location.js"
);

const feature = {
    properties: {
        address: {
            road: "Bepin Behari Ganguly Street",
            city: "Kolkata",
            state: "West Bengal",
            postcode: "700012"
        }
    },
    geometry: {
        coordinates: [88.3599487, 22.5698419]
    }
};

test("Nominatim address fields are correctly normalized", () => {
    const result = normalizeLocation(feature, 88.36, 22.57);

    assert.equal(result.city, "Kolkata");
    assert.equal(result.state, "West Bengal");
    assert.equal(result.postalCode, "700012");
    assert.equal(completeLocation(result), true);
});

test("Geocoding preserves the actual selected pin", () => {
    const result = normalizeLocation(feature, 88.36, 22.57);

    assert.equal(result.longitude, 88.36);
    assert.equal(result.latitude, 22.57);
});

test("Incomplete address prevents request submission", () => {
    const result = normalizeLocation({
        properties: {
            address: {
                city: "Kolkata",
                state: "West Bengal"
            }
        }
    }, 88.36, 22.57);

    assert.equal(completeLocation(result), false);
});
