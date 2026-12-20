"use strict";
const {test} = require("node:test");
const assert = require("node:assert/strict");
const {createHarness,hotel} = require("./support/radius-map-harness.cjs");

const markerIds = h => Array.from(h.run("hotelMarkerRecords.keys()"));
const cardIds = h => h.getNode("hotelResults").querySelectorAll(".hotel-card")
    .map(card => card.dataset.propertyId);

async function seed(h, items) {
    h.acknowledge();
    h.run("void fetchNearbyHotels()");
    await h.respond(h.requests.length-1,items);
}

test("17 to 9 km removes the 12.2 km hotel immediately while the slider is held", async () => {
    const h = createHarness({radius:17});
    await seed(h,[hotel("near",2),hotel("outside",12.2)]);
    const nearCard = h.getNode("hotelResults").children[0];
    const nearMarker = h.run("hotelMarkerRecords.get('near').element");
    h.select(9);
    assert.deepEqual(markerIds(h),["near"]);
    assert.deepEqual(cardIds(h),["near"]);
    assert.equal(h.getNode("resultsSummary").textContent,"1 available hotel");
    assert.equal(h.getNode("hotelResults").children[0],nearCard);
    assert.equal(h.run("hotelMarkerRecords.get('near').element"),nearMarker);
    assert.equal(h.requests.length,1,"the initial request is the only API call");
});

test("excluded selected previews and pending marker additions are cancelled immediately", async () => {
    const h = createHarness({radius:17});
    await seed(h,[hotel("near",2),hotel("outside",12.2)]);
    h.run("hotelMarkerRecords.get('outside').element.click()");
    assert.equal(h.getNode("hotelDetails").hidden,false);
    h.run("pendingMarkerQueue=[{hotel:hotelMarkerRecords.get('outside').hotel,distanceKm:12.2}];" +
        "markerRenderTimer=setTimeout(()=>createHotelMarker(pendingMarkerQueue[0].hotel,12.2),50)");
    h.select(9); h.advanceTimers(100);
    assert.equal(h.getNode("hotelDetails").hidden,true);
    assert.equal(h.run("selectedHotel"),null);
    assert.deepEqual(markerIds(h),["near"]);
    assert.equal(h.run("pendingMarkerQueue.length"),0);
});

test("expanding again cannot reintroduce an old cached listing before fresh confirmation", async () => {
    const h = createHarness({radius:17});
    await seed(h,[hotel("near",2),hotel("outside",12.2)]);
    h.select(9); h.frame(100); h.select(17); h.animateUntil(1000); h.acknowledge();
    assert.deepEqual(markerIds(h),["near"]);
    assert.deepEqual(cardIds(h),["near"]);
    h.release(); h.advanceTimers(1180);
    await h.respond(1,[hotel("near",2)]);
    assert.deepEqual(markerIds(h),["near"],"server-revoked listing must stay removed");
});

test("new radius results await both animation completion and the latest circle source", async () => {
    const h = createHarness({radius:9});
    await seed(h,[hotel("near",2)]);
    h.select(17); h.release(); h.advanceTimers(180);
    await h.respond(1,[hotel("near",2),hotel("new",12.2)]);
    assert.deepEqual(markerIds(h),["near"]);
    h.frame(350); h.acknowledge();
    assert.deepEqual(markerIds(h),["near"],"an intermediate source acknowledgement is not completion");
    h.animateUntil(1000);
    assert.deepEqual(markerIds(h),["near"]);
    h.acknowledge("basemap");
    assert.deepEqual(markerIds(h),["near"]);
    h.map.emit("sourcedata",{sourceId:"search-radius",isSourceLoaded:true});
    assert.deepEqual(markerIds(h),["near"],"event flag alone must not bypass map.isSourceLoaded");
    h.acknowledge();
    assert.deepEqual(markerIds(h),["near","new"]);
    assert.deepEqual(cardIds(h),["near","new"]);
    assert.equal(h.getNode("resultsSummary").textContent,"2 available hotels");
    assert.match(h.getNode("mapStatus").textContent,/within 17 km/);
});

test("late 17 km response cannot win after a 17 to 9 to 17 selection cycle", async () => {
    const h = createHarness({radius:17});
    await seed(h,[hotel("near",2)]);
    h.run("void fetchNearbyHotels({background:true})");
    assert.equal(h.requests.length,2);
    h.select(9); h.select(17); h.release(); h.advanceTimers(180);
    assert.equal(h.requests.length,3);
    await h.respond(2,[hotel("fresh",3)]);
    await h.respond(1,[hotel("obsolete",12.2)]);
    h.animateUntil(1000); h.acknowledge();
    assert.deepEqual(markerIds(h),["fresh"]);
    assert.deepEqual(cardIds(h),["fresh"]);
});

test("a failed request after contraction does not restore excluded records", async () => {
    const h = createHarness({radius:17});
    await seed(h,[hotel("near",2),hotel("outside",12.2)]);
    h.select(9); h.release(); h.advanceTimers(180);
    await h.respond(1,{message:"Unavailable"},503);
    h.animateUntil(1000); h.acknowledge();
    assert.deepEqual(markerIds(h),["near"]);
    assert.deepEqual(cardIds(h),["near"]);
    assert.match(h.getNode("mapStatus").textContent,/Could not update/);
    assert.equal(h.run("visibilityReadInProgress"),null);
});

test("category and hourly changes during a drag produce one final combined query", async () => {
    const h = createHarness({radius:17});
    await seed(h,[hotel("hotel",2)]);
    h.select(9);
    h.getNode("hourlyStayToggle").checked = true;
    h.getNode("hourlyStayToggle").emit("change");
    h.getNode("refreshBtn").click();
    assert.deepEqual(markerIds(h),[]);
    assert.deepEqual(cardIds(h),[]);
    h.advanceTimers(1000);
    assert.equal(h.requests.length,1);
    h.release(); h.advanceTimers(1180);
    assert.equal(h.requests.length,2);
    const params = new URL(h.requests[1].url,"http://localhost:8081").searchParams;
    assert.equal(params.get("radiusKm"),"9");
    assert.equal(params.get("hourlyStay"),"true");
    assert.equal(params.get("apartmentsOnly"),"true");
    await h.respond(1,[hotel("apartment",2,{propertyType:"APARTMENT"})]);
    h.animateUntil(2000); h.acknowledge();
    assert.deepEqual(cardIds(h),["apartment"]);
});

test("unchanged background data keeps card and marker identity without DOM refresh", async () => {
    const h = createHarness();
    const items = [hotel("a",2),hotel("b",3)];
    await seed(h,items);
    const card = h.getNode("hotelResults").children[0];
    const marker = h.run("hotelMarkerRecords.get('a').marker");
    const before = h.getNode("hotelResults").mutations;
    h.run("void fetchNearbyHotels({background:true})");
    await h.respond(1,items.map(item=>({...item})));
    assert.equal(h.getNode("hotelResults").children[0],card);
    assert.equal(h.run("hotelMarkerRecords.get('a').marker"),marker);
    assert.equal(h.getNode("hotelResults").mutations,before);
});

test("updated property records move existing markers and open current preview data", async () => {
    const h = createHarness();
    await seed(h,[hotel("a",2),hotel("b",3)]);
    const unchanged = h.getNode("hotelResults").children[1];
    const marker = h.run("hotelMarkerRecords.get('a').marker");
    h.run("void fetchNearbyHotels({background:true})");
    const changed = hotel("a",2.5,{propertyName:"Updated hotel",address:"Updated address"});
    await h.respond(1,[changed,hotel("b",3)]);
    assert.equal(h.run("hotelMarkerRecords.get('a').marker"),marker);
    assert.equal(marker.coordinates[1],changed.latitude);
    assert.equal(h.getNode("hotelResults").children[1],unchanged);
    marker.element.click();
    assert.equal(h.getNode("previewHotelName").textContent,"Updated hotel");
    assert.match(h.getNode("previewHotelAddress").textContent,/Updated address/);
    assert.equal(h.getNode("previewHotelDistance").textContent,"2.5 km away");
});

test("source acknowledgements during motion do not rebuild retained result cards", async () => {
    const h = createHarness({radius:17});
    await seed(h,[hotel("near",2)]);
    const card = h.getNode("hotelResults").children[0];
    const before = h.getNode("hotelResults").mutations;
    h.select(9);
    for (let at=50;at<=800;at+=50) {h.frame(at);h.acknowledge();}
    assert.equal(h.getNode("hotelResults").children[0],card);
    assert.equal(h.getNode("hotelResults").mutations,before);
    assert.equal(h.requests.length,1);
});

test("changing search origin drops prior-origin records and rejects the old response", async () => {
    const h = createHarness();
    await seed(h,[hotel("old",2)]);
    h.run("void fetchNearbyHotels({background:true})");
    h.run("setCurrentLocation([88.36,22.57])");
    assert.deepEqual(markerIds(h),[]);
    assert.deepEqual(cardIds(h),[]);
    assert.equal(h.requests.length,3);
    await h.respond(1,[hotel("late",2)]);
    const nearby = hotel("new-origin",2,{longitude:88.36});
    nearby.latitude += 22.57;
    await h.respond(2,[nearby]);
    h.acknowledge();
    assert.deepEqual(markerIds(h),["new-origin"]);
    assert.deepEqual(cardIds(h),["new-origin"]);
});

test("malformed, wrong-category, unavailable and out-of-radius API records are never displayed", async () => {
    const h = createHarness({radius:9});
    await seed(h,[hotel("good",2),hotel("outside",12.2),hotel("unavailable",2,{availabilityStatus:"OCCUPIED"}),
        hotel("wrong-category",2,{propertyType:"APARTMENT"}),hotel("missing-coordinate",2,{latitude:null}),
        hotel("invalid-coordinate",2,{longitude:181}),hotel("hourly-only",2,{dailyStayAvailable:false}),
        hotel("good",2)]);
    assert.deepEqual(markerIds(h),["good"]);
    assert.deepEqual(cardIds(h),["good"]);
});

test("discovery invalidation defers while the latest radius selection or read is pending", async () => {
    const h = createHarness({radius:17});
    await seed(h,[hotel("near",2)]);
    h.select(9);
    assert.equal(h.window.discoveryRefresh(),false);
    h.release(); h.advanceTimers(180);
    assert.equal(h.window.discoveryRefresh(),false);
    assert.equal(h.requests.length,2);
    await h.respond(1,[hotel("near",2)]);
    h.animateUntil(1000); h.acknowledge();
    h.window.discoveryRefresh();
    assert.equal(h.requests.length,3);
    await h.respond(2,[]);
    assert.deepEqual(markerIds(h),[]);
});

test("unsupported programmatic slider values are clamped to the backend 1 to 25 km contract", () => {
    const h = createHarness();
    h.select(30);
    assert.equal(h.run("radiusKm"),25);
    assert.equal(h.getNode("radiusSlider").value,"25");
    h.select(0);
    assert.equal(h.run("radiusKm"),1);
    assert.equal(h.getNode("radiusSlider").value,"1");
});

test("a stalled circle acknowledgement shows a bounded error and a later acknowledgement recovers", async () => {
    const h = createHarness({radius:9});
    await seed(h,[hotel("near",2)]);
    h.select(17); h.release(); h.advanceTimers(180);
    await h.respond(1,[hotel("near",2),hotel("new",12.2)]);
    h.animateUntil(1000);
    const lastCircleAt = h.sourceUpdates.at(-1).at;
    h.advanceTimers(lastCircleAt+3999);
    assert.equal(h.run("radiusGeometryFailed"),false);
    h.advanceTimers(lastCircleAt+4000);
    assert.match(h.getNode("mapStatus").textContent,/Map display could not update.*retry/);
    assert.deepEqual(markerIds(h),["near"],"unconfirmed geometry must not release new results");
    h.acknowledge();
    assert.equal(h.run("radiusGeometryFailed"),false);
    assert.equal(h.run("radiusGeometryTimeout"),null);
    assert.deepEqual(markerIds(h),["near","new"]);
    assert.match(h.getNode("mapStatus").textContent,/2 available hotels within 17 km/);
    assert.equal(h.requests.length,2,"recovery uses the already confirmed response");
});

test("blur or a hidden tab releases slider capture without hidden requests or duplicate resume reads", async () => {
    for (const useArc of [false,true]) {
        const h = createHarness({radius:17});
        await seed(h,[hotel("near",2)]);
        if (useArc) {
            h.getNode("radiusArcControl").emit("pointerdown",{button:0,pointerId:1,clientX:34,clientY:100});
            assert.equal(h.run("radiusArcDragging"),true);
        } else {
            h.select(9);
            assert.equal(h.run("radiusNativeDragging"),true);
        }
        h.document.hidden = true;
        if (useArc) h.document.dispatchEvent({type:"visibilitychange"});
        else h.window.dispatchEvent({type:"blur"});
        assert.equal(h.run("radiusNativeDragging"),false);
        assert.equal(h.run("radiusArcDragging"),false);
        h.advanceTimers(1000);
        assert.equal(h.requests.length,1);
        assert.equal(h.run("radiusEditPending"),true);
        h.document.hidden = false;
        h.document.dispatchEvent({type:"visibilitychange"});
        h.document.dispatchEvent({type:"visibilitychange"});
        h.advanceTimers(1180);
        assert.equal(h.requests.length,2);
        assert.equal(h.window.discoveryRefresh(),false,"the resumed request is still in flight");
        await h.respond(1,[hotel("near",2)]);
        h.animateUntil(2000); h.acknowledge();
        assert.deepEqual(cardIds(h),["near"]);
    }
});

test("an open preview adopts updated data and photos without recreating its popup", async () => {
    const h = createHarness();
    await seed(h,[hotel("a",2,{roomPhotos:["https://example.test/old-1.jpg","https://example.test/old-2.jpg"]})]);
    h.run("hotelMarkerRecords.get('a').element.click()");
    h.getNode("previewNextBtn").click();
    assert.equal(h.run("currentPhotoIndex"),1);
    const popup = h.run("hotelPreviewPopup");
    const camerasBefore = h.cameraUpdates.length;
    h.run("void fetchNearbyHotels({background:true})");
    const changed = hotel("a",2.5,{propertyName:"Renamed hotel",address:"New address",roomPhotos:["https://example.test/new.jpg"]});
    await h.respond(1,[changed]);
    assert.equal(h.run("hotelPreviewPopup"),popup);
    assert.equal(h.getNode("hotelDetails").hidden,false);
    assert.equal(h.getNode("previewHotelName").textContent,"Renamed hotel");
    assert.match(h.getNode("previewHotelAddress").textContent,/New address/);
    assert.equal(h.getNode("previewHotelDistance").textContent,"2.5 km away");
    assert.equal(h.run("selectedHotel.propertyName"),"Renamed hotel");
    assert.ok(Math.abs(h.run("selectedHotelDistance")-2.5)<1e-8);
    assert.equal(h.run("currentPhotoIndex"),0);
    assert.equal(h.getNode("previewImage").src,"https://example.test/new.jpg");
    assert.equal(h.getNode("previewNextBtn").hidden,true);
    assert.equal(h.cameraUpdates.length,camerasBefore,"a data refresh must not reposition the user's camera");
});

test("an hourly filter retains eligible nodes immediately and never restores excluded cached records", async () => {
    const h = createHarness({radius:17});
    await seed(h,[hotel("both-stays",2),hotel("daily-only",3,{hourlyStayAvailable:false})]);
    const card = h.getNode("hotelResults").children[0];
    const marker = h.run("hotelMarkerRecords.get('both-stays').marker");
    h.getNode("hourlyStayToggle").checked = true;
    h.getNode("hourlyStayToggle").emit("change");
    assert.equal(h.requests.length,2);
    assert.deepEqual(cardIds(h),["both-stays"]);
    assert.equal(h.getNode("hotelResults").children[0],card);
    assert.equal(h.run("hotelMarkerRecords.get('both-stays').marker"),marker);
    h.advanceTimers(400);
    assert.deepEqual(markerIds(h),["both-stays"]);
    h.getNode("hourlyStayToggle").checked = false;
    h.getNode("hourlyStayToggle").emit("change");
    assert.equal(h.requests.length,3);
    assert.deepEqual(cardIds(h),["both-stays"],"broadening the filter cannot reuse an excluded cache entry");
    await h.respond(2,[hotel("both-stays",2)]);
    await h.respond(1,[hotel("daily-only",3,{hourlyStayAvailable:false})]);
    assert.deepEqual(cardIds(h),["both-stays"]);
    assert.deepEqual(markerIds(h),["both-stays"]);
    assert.equal(h.getNode("hotelResults").children[0],card);
});

test("a missing or replaced circle source cannot acknowledge stale geometry or release new results", async () => {
    const h = createHarness({radius:9});
    await seed(h,[hotel("near",2),hotel("revoked",8)]);
    const originalGetSource = h.map.getSource;
    h.map.getSource = id => id === "search-radius" ? undefined : originalGetSource(id);
    h.select(17); h.frame(80); h.release(); h.advanceTimers(260);
    await h.respond(1,[hotel("near",2),hotel("new",12.2)]);
    assert.equal(h.run("radiusMotionFrame"),null);
    assert.equal(h.run("radiusGeometryFailed"),true);
    assert.equal(h.run("radiusGeometryWriteAccepted"),false);
    assert.match(h.getNode("mapStatus").textContent,/Map display could not update/);
    assert.deepEqual(cardIds(h),["near"]);
    h.map.getSource = originalGetSource;
    h.acknowledge();
    assert.equal(h.run("radiusGeometryFailed"),true,"an old loaded source cannot acknowledge a rejected write");
    assert.deepEqual(markerIds(h),["near"]);
    h.run("updateRadiusCircle()");
    h.map.addSource("search-radius",{data:{type:"FeatureCollection",features:[]}});
    h.acknowledge();
    assert.equal(h.run("radiusGeometryPending"),true,"a replacement empty source is not the written source object");
    assert.deepEqual(markerIds(h),["near"]);
    h.run("updateRadiusCircle()");
    h.acknowledge();
    assert.equal(h.run("radiusGeometryFailed"),false);
    assert.equal(h.run("radiusGeometryPending"),false);
    assert.deepEqual(cardIds(h),["near","new"]);
    assert.deepEqual(markerIds(h),["near","new"]);
    assert.equal(h.requests.length,2);
});
