import assert from "node:assert/strict";
import {test} from "node:test";
import {PlannerMap} from "../../main/resources/static/js/planner-map.js";

const depot = {latitude: 42.36, longitude: -71.06};
const library = {latitude: 42.349, longitude: -71.078};
const museum = {latitude: 42.352, longitude: -71.05};
const snappedLibrary = {latitude: 42.35, longitude: -71.077};
const stops = [
    {id: "library", driverId: "alex", location: library},
    {id: "museum", driverId: "jordan", location: museum}
];
const routes = [{driverId: "alex", color: "blue", coordinates: [depot, snappedLibrary, depot]}];

function mapFixture() {
    const calls = [];
    const drawnRoutes = [];
    const map = Object.assign(Object.create(PlannerMap.prototype), {
        map: {
            invalidateSize() { calls.push("resize"); },
            fitBounds(positions) { calls.push(positions); }
        },
        layers: {clearLayers() {}},
        markers: new Map(),
        marker() { return {on() {}}; },
        leaflet: {
            polyline(positions, options) {
                if (options.className === "driver-route") drawnRoutes.push({positions, color: options.color});
                return {addTo() { return this; }, on() {}};
            }
        }
    });
    return {map, calls, drawnRoutes};
}

function renderAndFit(driverId) {
    const {map, calls, drawnRoutes} = mapFixture();
    map.render({depot, stops, routes, selectedDriver: driverId});
    map.fit(driverId);
    return {calls, drawnRoutes};
}

test("opens and resets to the Johnstown area", context => {
    const views = [];
    const handlers = new Map();
    const map = {
        on(event, callback) { handlers.set(event, callback); },
        setView(...view) { views.push(view); },
        attributionControl: {setPrefix() {}}
    };
    globalThis.window = {L: {
        map: () => map,
        control: {zoom: () => ({addTo() {}})},
        tileLayer: () => ({on() {}, addTo() {}}),
        layerGroup: () => ({addTo() {}})
    }};
    globalThis.ResizeObserver = class { observe() {} };
    context.after(() => {
        delete globalThis.window;
        delete globalThis.ResizeObserver;
    });

    const plannerMap = new PlannerMap({}, {});
    handlers.get("movestart")();
    assert.equal(plannerMap.viewRevision, 1);
    plannerMap.reset();
    const johnstown = [[40.3267, -78.9220], 12, {animate: false}];
    assert.deepEqual(views, [johnstown, johnstown]);
});

test("centers a newly confirmed Boston depot independently of other locations", () => {
    const {map, calls} = mapFixture();
    map.render({depot, stops, routes});
    assert.deepEqual(calls, []);
    map.centerOnDepot(depot);
    assert.deepEqual(calls, ["resize", [[42.36, -71.06]]]);
});

test("fits the full plan using the current map dimensions", () => {
    const {calls, drawnRoutes} = renderAndFit();
    const road = [[42.36, -71.06], [42.35, -71.077], [42.36, -71.06]];
    assert.deepEqual(calls, ["resize", [[42.36, -71.06], ...road, [42.349, -71.078], [42.352, -71.05]]]);
    assert.deepEqual(drawnRoutes, [{positions: road, color: "blue"}]);
});

test("fits the selected driver's actual stop as well as its snapped road route", () => {
    const {calls} = renderAndFit("alex");
    assert.deepEqual(calls, ["resize", [
        [42.36, -71.06], [42.36, -71.06], [42.35, -71.077], [42.36, -71.06], [42.349, -71.078]
    ]]);
});

test("fits a driver's depot and confirmed stops while road lines are unavailable", () => {
    const {calls} = renderAndFit("jordan");
    assert.deepEqual(calls, ["resize", [[42.36, -71.06], [42.352, -71.05]]]);
});
