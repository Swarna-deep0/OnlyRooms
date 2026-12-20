const { test } = require("node:test");
const assert = require("node:assert/strict");

const State = require(
    "../../main/resources/static/js/landlord-state.js"
);

test("Unapproved locations cannot activate", () => {
    for (const status of [
        "PENDING_VERIFICATION",
        "PENDING_REVIEW",
        "INCONSISTENT"
    ]) {
        assert.equal(
            State.locationAllowsActivation({
                locationApprovalStatus: status
            }),
            false
        );
    }
});

test("Approved location permits the next eligibility check", () => {
    assert.equal(
        State.locationAllowsActivation({
            locationApprovalStatus: "VERIFIED"
        }),
        true
    );
});

test("Unknown location status fails closed", () => {
    assert.equal(
        State.locationAllowsActivation({}),
        false
    );
});

test("Pending location verification has its own label", () => {
    assert.equal(
        State.locationApprovalLabel({
            locationApprovalStatus: "PENDING_VERIFICATION"
        }),
        "Location pending verification"
    );
});

test("Location approval does not depend on session state", () => {
    for (const liveSession of [true, false]) {
        assert.equal(
            State.locationAllowsActivation({
                locationApprovalStatus: "VERIFIED",
                liveSession
            }),
            true
        );
    }
});
