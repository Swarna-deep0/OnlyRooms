const {test} = require("node:test");
const assert = require("node:assert/strict");

const {
    isSameRegisteredLocation
} = require(
    "../../main/resources/static/js/landlord-location.js"
);

const property = {
    latitude: 22.5726,
    longitude: 88.3639
};

test("Exact registered coordinates are unchanged", () => {
    assert.equal(
        isSameRegisteredLocation(
            property, 88.3639, 22.5726
        ),
        true
    );
});

test("Minor map coordinate drift is unchanged", () => {
    assert.equal(
        isSameRegisteredLocation(
            property, 88.3639, 22.57261
        ),
        true
    );
});

test("A location within five metres is unchanged", () => {
    assert.equal(
        isSameRegisteredLocation(
            property, 88.3639, 22.57264
        ),
        true
    );
});

test("A meaningful location change is recognized", () => {
    assert.equal(
        isSameRegisteredLocation(
            property, 88.3639, 22.5727
        ),
        false
    );
});

test("Invalid coordinates do not match a registered point", () => {
    assert.equal(
        isSameRegisteredLocation(
            property, null, null
        ),
        false
    );

    assert.equal(
        isSameRegisteredLocation(
            property, 181, 22.5726
        ),
        false
    );
});
