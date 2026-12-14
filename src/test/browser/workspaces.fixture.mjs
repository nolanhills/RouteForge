import assert from "node:assert/strict";
import {readFile} from "node:fs/promises";
import {createServer} from "node:http";
import {createRequire} from "node:module";
import {extname} from "node:path";
import {test} from "node:test";

const require = createRequire(import.meta.url);
const {chromium} = require(process.env.ROUTEFORGE_PLAYWRIGHT_MODULE || "playwright");
const resources = new URL("../../main/resources/", import.meta.url);
const types = {".html": "text/html", ".css": "text/css", ".js": "text/javascript", ".svg": "image/svg+xml", ".png": "image/png"};

async function serveWorkspace(request, response) {
    const path = new URL(request.url, "http://127.0.0.1").pathname;
    const file = path === "/dispatch" ? "templates/dispatch.html"
        : path === "/" || path === "/planner" ? "templates/planner.html" : "static" + path;
    try {
        const contents = await readFile(new URL(file, resources));
        response.writeHead(200, {"Content-Type": types[extname(file)] || "application/octet-stream"});
        response.end(contents);
    } catch {
        response.writeHead(404).end();
    }
}

const depot = {id: "depot", name: "Market depot", position: {latitude: 40.446, longitude: -79.998}};
const bend = {latitude: 40.448, longitude: -79.996};
const delivery = {id: "library", name: "Library", position: {latitude: 40.446, longitude: -79.994}};
const assignments = [
    {driverId: "alex", name: "Alex", legs: [
        {destination: delivery, driveMillis: 60000, distanceMeters: 350, coordinates: [depot.position, bend, delivery.position]},
        {destination: depot, driveMillis: 60000, distanceMeters: 450, coordinates: [delivery.position, bend, depot.position]}
    ]},
    {driverId: "sam", name: "Sam", legs: []}
];
const plan = {id: "lunch", name: "Pittsburgh lunch"};
const scenario = {planId: plan.id, planName: plan.name, depot, assignments};

function dispatchFixture() {
    let status = "READY";
    let speed = 1;
    let elapsedMillis = 0;
    let preset = "REALISTIC";
    let seed = "1234";
    let closureStatus = null;
    let breakdown = false;
    let acknowledgedAtMillis = null;
    let owner = "alex";
    let revision = 0;
    let preview;
    let nextPreview = 0;
    let routeFailure = false;
    let loads = 0;
    let reads = 0;
    let closed = 0;
    const commands = [];
    const interventions = [];
    const operationalEvents = [];
    const snapshot = () => {
        const finished = status === "COMPLETED";
        const completedStops = Number(finished && (!breakdown || owner === "sam" && elapsedMillis === 900000));
        const started = status !== "READY";
        const incidents = [];
        if (closureStatus) {
            incidents.push({id: 1, type: "ROAD_CLOSURE", driverId: "alex", occurredAtMillis: 30000,
                status: closureStatus, recoveryAtMillis: 630000});
        }
        if (breakdown) {
            incidents.push({id: 2, type: "VEHICLE_BREAKDOWN", driverId: "alex", occurredAtMillis: elapsedMillis,
                status: "REQUIRES_INTERVENTION", recoveryAtMillis: null, acknowledgedAtMillis});
        }
        const state = breakdown ? "UNAVAILABLE" : finished ? "FINISHED" : closureStatus === "ACTIVE" ? "IMMOBILIZED"
            : started ? "EN_ROUTE" : "READY";
        return {
            status, speed, elapsedMillis, completedStops, totalStops: 1, preset, seed, incidents,
            revision, recoveryPossible: Boolean(breakdown),
            deliveries: [{stop: delivery, driverId: owner, state: completedStops ? "COMPLETED"
                : !owner ? "UNASSIGNED" : started ? "EN_ROUTE" : "ASSIGNED"}],
            activeIncidents: Number(closureStatus === "ACTIVE"), resolvedIncidents: Number(closureStatus === "RESOLVED"),
            developmentIncidentsEnabled: false, forcedIncident: null,
            drivers: [
                {driverId: "alex", name: "Alex", state, destination: completedStops ? null : delivery,
                    position: (elapsedMillis === 30000 || closureStatus) ? bend : depot.position,
                    remainingStopIds: completedStops || owner !== "alex" ? [] : [delivery.id],
                    completedStopIds: completedStops && owner === "alex" ? [delivery.id] : [],
                    estimatedCompletionMillis: breakdown ? null : closureStatus ? 900000 : 300000,
                    activeIncidentType: breakdown ? "VEHICLE_BREAKDOWN" : closureStatus === "ACTIVE" ? "ROAD_CLOSURE" : null,
                    finishedAtMillis: completedStops && owner === "alex" ? 300000 : null,
                    returnedToDepot: Boolean(completedStops && owner === "alex"),
                    completedTravel: breakdown ? [[depot.position, bend]] : [],
                    remainingRoute: breakdown ? [] : assignments[0].legs.map(leg => leg.coordinates)},
                {driverId: "sam", name: "Sam", state: started ? (owner === "sam" && !finished ? "EN_ROUTE" : "FINISHED") : "READY",
                    destination: owner === "sam" && !finished ? delivery : null, position: depot.position,
                    remainingStopIds: owner === "sam" && !finished ? [delivery.id] : [],
                    completedStopIds: completedStops && owner === "sam" ? [delivery.id] : [],
                    estimatedCompletionMillis: owner === "sam" ? 900000 : 0,
                    finishedAtMillis: owner === "sam" ? finished ? 900000 : null : started ? 0 : null,
                    returnedToDepot: Boolean(completedStops && owner === "sam"),
                    completedTravel: [],
                    remainingRoute: owner === "sam" ? [[depot.position, delivery.position], [delivery.position, depot.position]] : []}
            ],
            events: [
                ...(started ? [{elapsedMillis: 0, message: "Shift started."}] : []),
                ...(closureStatus ? [{elapsedMillis: 30000, type: "INCIDENT_OCCURRED", message: "Alex stopped for a road closure."}] : []),
                ...(closureStatus === "RESOLVED" ? [{elapsedMillis: 630000, type: "INCIDENT_RESOLVED",
                    message: "Alex resumed after the road closure."}] : []),
                ...(breakdown ? [{elapsedMillis, type: "INCIDENT_OCCURRED",
                    message: "Alex became unavailable after a vehicle breakdown."}] : []),
                ...operationalEvents,
                ...(completedStops ? [{elapsedMillis: elapsedMillis - 60000, message: (owner === "sam" ? "Sam" : "Alex") + " completed Library."},
                    {elapsedMillis, message: (owner === "sam" ? "Sam" : "Alex") + " returned to the depot."}] : [])
            ].map((event, index) => ({...event, id: index + 1})),
            summary: finished ? {elapsedMillis, completedStops, totalStops: 1, totalDriveMillis: 120000,
                totalServiceMillis: 180000, totalDistanceMeters: 800, driversReturned: completedStops, driverCount: 2,
                outcome: completedStops && !breakdown ? "COMPLETE" : "INCOMPLETE", plannedCompletionMillis: 300000,
                undeliveredStops: 1 - completedStops, unavailableDrivers: Number(breakdown), incidentCount: incidents.length,
                incidentsByType: Object.fromEntries(incidents.map(incident => [incident.type, 1])),
                incidentDelayMillis: closureStatus ? 600000 : 0, completionDifferenceMillis: breakdown ? null : 0,
                actualDistanceMeters: owner === "sam" ? 1100 : breakdown ? 180 : 800,
                removedDrivers: 0, unassignedStops: Number(owner === null),
                deliveryOutcome: completedStops ? "COMPLETE" : "INCOMPLETE", fleetOutcome: breakdown ? "INCOMPLETE" : "COMPLETE",
                interventionCount: operationalEvents.length, uniqueReassignedDeliveries: Number(owner === "sam"),
                reassignmentOperations: Number(owner === "sam"),
                preset, seed, forcedIncident: null} : null
        };
    };
    return {
        async route(request, response) {
            const path = new URL(request.url, "http://127.0.0.1").pathname;
            const json = (data, statusCode = 200) => response.writeHead(statusCode, {"Content-Type": "application/json"}).end(JSON.stringify(data));
            const payload = async () => {
                const chunks = [];
                for await (const chunk of request) chunks.push(chunk);
                return JSON.parse(Buffer.concat(chunks).toString());
            };
            if (path === "/api/geography/status") return json({configured: true, provider: "Fixture"});
            if (path === "/api/dispatch/plans") return json([plan]);
            if (path === "/api/dispatch/simulations") {
                assert.equal((await payload()).planId, plan.id);
                loads++;
                return json({id: "shift", scenario, snapshot: snapshot(), attribution: "Fixture roads"}, 201);
            }
            if (request.method === "DELETE") {
                closed++;
                return response.writeHead(204).end();
            }
            if (path.includes("/interventions/")) {
                const change = await payload();
                const action = path.split("/").at(-1);
                interventions.push(action);
                if (change.revision !== revision) return json({detail: "This intervention preview is stale."}, 409);
                if (action === "preview") {
                    if (routeFailure) {
                        routeFailure = false;
                        return json({detail: "Road routing is temporarily unavailable."}, 502);
                    }
                    assert.deepEqual(change.deliveryIds, [delivery.id]);
                    assert.equal(change.sourceDriverId, owner);
                    const drivers = change.receivingDriverId
                        ? [{driverId: "sam", name: "Sam", currentRemainingCount: 0, proposedRemainingCount: 1,
                            currentEstimatedCompletionMillis: 0, revisedEstimatedCompletionMillis: 900000,
                            distanceDeltaMeters: 900, travelDeltaMillis: 120000}]
                        : [{driverId: "alex", name: "Alex", currentRemainingCount: 1, proposedRemainingCount: 0,
                            currentEstimatedCompletionMillis: null, revisedEstimatedCompletionMillis: null,
                            distanceDeltaMeters: 0, travelDeltaMillis: 0}];
                    preview = {...change, id: "preview-" + ++nextPreview, deliveries: [delivery], drivers,
                        revisedFleetCompletionMillis: change.receivingDriverId ? 900000 : null, warnings: []};
                    return json(preview);
                }
                assert.equal(change.previewId, preview.id);
                if (action === "confirm") {
                    owner = preview.receivingDriverId;
                    operationalEvents.push({elapsedMillis, type: "ROUTE_MODIFIED",
                        message: owner ? "Sam's route was updated." : "Library moved to the unassigned queue."});
                    if (owner) status = "PAUSED";
                    revision++;
                }
                preview = undefined;
                return json(snapshot());
            }
            if (path.endsWith("/commands")) {
                const {command, speed: selected, preset: requestedPreset, seed: requestedSeed, incidentId} = await payload();
                commands.push(command);
                revision++;
                switch (command) {
                    case "START":
                    case "RESUME": status = "RUNNING"; break;
                    case "PAUSE": status = "PAUSED"; break;
                    case "RESET":
                        status = "READY";
                        elapsedMillis = 0;
                        speed = 1;
                        closureStatus = null;
                        breakdown = false;
                        acknowledgedAtMillis = null;
                        owner = "alex";
                        operationalEvents.splice(0);
                        break;
                    case "SET_SPEED": speed = selected; break;
                    case "CONFIGURE_INCIDENTS":
                        assert.equal(status, "READY");
                        preset = requestedPreset;
                        seed = requestedSeed ?? seed;
                        break;
                    case "NEW_SEED":
                        assert.equal(status, "READY");
                        seed = "9876";
                        break;
                    case "ACKNOWLEDGE_INCIDENT":
                        assert.equal(incidentId, 2);
                        acknowledgedAtMillis = elapsedMillis;
                        operationalEvents.push({elapsedMillis, type: "INCIDENT_ACKNOWLEDGED", message: "Breakdown acknowledged."});
                        break;
                    case "END_SHIFT": status = "COMPLETED"; break;
                    default: assert.fail("Unexpected command " + command);
                }
            } else {
                reads++;
            }
            return json(snapshot());
        },
        move() { elapsedMillis = 30000; },
        finish() { elapsedMillis = 300000; status = "COMPLETED"; },
        obstruct() { elapsedMillis = 30000; closureStatus = "ACTIVE"; },
        waitAtObstruction() { elapsedMillis = 60000; },
        recover() { elapsedMillis = 630000; closureStatus = "RESOLVED"; },
        breakDown() { elapsedMillis = 650000; breakdown = true; status = "INTERVENTION_REQUIRED"; revision++; },
        failRoute() { routeFailure = true; },
        finishRecovery() { elapsedMillis = 900000; status = "COMPLETED"; },
        get loads() { return loads; },
        get reads() { return reads; },
        get closed() { return closed; },
        commands, interventions
    };
}

async function expectText(page, selector, expected) {
    await page.waitForFunction(([id, text]) => document.querySelector(id)?.textContent === text, [selector, expected]);
}

async function openDispatch(context, fixture) {
    const server = createServer((request, response) => {
        const handler = request.url.startsWith("/api/") ? fixture.route : serveWorkspace;
        handler(request, response).catch(error => response.writeHead(500).end(error.message));
    });
    await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
    let browser;
    context.after(async () => {
        await browser?.close();
        await new Promise(resolve => server.close(resolve));
    });
    browser = await chromium.launch({channel: process.env.ROUTEFORGE_BROWSER_CHANNEL || "chrome"});
    const page = await browser.newPage({viewport: {width: 1220, height: 780}});
    page.setDefaultTimeout(4500);
    const errors = [];
    page.on("pageerror", error => errors.push(error.message));
    await page.route(/^https:\/\//, route => route.abort());
    await page.goto("http://127.0.0.1:" + server.address().port);
    await expectText(page, "#connection-text", "Routing configured");
    await page.getByRole("link", {name: "Dispatch", exact: true}).click();
    await page.getByRole("button", {name: "Load optimized plan"}).click();
    await page.getByRole("button", {name: plan.name}).click();
    await expectText(page, "#shift-status", "Ready");
    return {page, errors};
}

test("Planner and Dispatch workspaces render and a simulated shift preserves the map viewport", {timeout: 20000}, async context => {
    const fixture = dispatchFixture();
    const {page, errors} = await openDispatch(context, fixture);
    await page.locator("#incident-preset").selectOption("INCIDENT_FREE");
    await expectText(page, "#incident-preset-help", "No disruptions (0×).");
    assert.equal(await page.locator(".driver-route").count(), 2);
    assert.equal(await page.locator(".dispatch-shift-marker").count(), 2);
    assert.match(await page.locator("#dispatch-driver-list").innerText(), /No deliveries assigned/);

    const marker = page.locator(".dispatch-shift-marker[title=Alex]");
    const routeLine = page.locator(".driver-route").first();
    const unzoomed = await routeLine.getAttribute("d");
    await page.getByRole("button", {name: "Zoom in"}).click();
    await page.waitForFunction(path => document.querySelector(".driver-route").getAttribute("d") !== path, unzoomed);
    const routeBefore = await routeLine.getAttribute("d");
    const markerBefore = await marker.evaluate(element => element.style.transform);
    await page.getByRole("button", {name: "Start", exact: true}).click();
    fixture.move();
    await expectText(page, "#shift-clock", "00:00:30");
    assert.notEqual(await marker.evaluate(element => element.style.transform), markerBefore);
    assert.equal(await routeLine.getAttribute("d"), routeBefore);

    await page.getByRole("button", {name: "Pause", exact: true}).click();
    await expectText(page, "#shift-status", "Paused");
    await page.getByRole("button", {name: "60×", exact: true}).click();
    await page.locator('button[data-speed="60"][aria-pressed="true"]').waitFor();
    const pausedReads = fixture.reads;
    await new Promise(resolve => setTimeout(resolve, 350));
    assert.equal(fixture.reads, pausedReads);
    await page.getByRole("button", {name: "Resume", exact: true}).click();
    fixture.finish();
    await expectText(page, "#shift-status", "Completed");
    assert.equal(await page.locator("#summary-deliveries").textContent(), "1 / 1");
    assert.equal(await page.locator("#summary-service").textContent(), "00:03:00");
    assert.deepEqual(await page.locator("#dispatch-events time").allTextContents(), ["00:00:00", "00:04:00", "00:05:00"]);

    page.once("dialog", dialog => dialog.accept());
    await page.getByRole("button", {name: "Reset", exact: true}).click();
    await expectText(page, "#shift-clock", "00:00:00");
    assert.equal(await page.locator("#shift-summary").isVisible(), false);
    assert.equal(await page.getByRole("button", {name: "1×", exact: true}).getAttribute("aria-pressed"), "true");
    assert.equal(fixture.loads, 1);
    assert.deepEqual(fixture.commands, ["CONFIGURE_INCIDENTS", "START", "PAUSE", "SET_SPEED", "RESUME", "RESET"]);
    await page.getByRole("link", {name: "Planner", exact: true}).click();
    await expectText(page, "#connection-text", "Routing configured");
    assert.equal(fixture.closed, 1);
    assert.deepEqual(errors, []);
});

test("Dispatch reports disruptions without repeating notifications and explains incomplete shifts", {timeout: 20000}, async context => {
    const fixture = dispatchFixture();
    const {page, errors} = await openDispatch(context, fixture);
    assert.equal(await page.locator("#incident-preset").inputValue(), "REALISTIC");
    assert.equal(await page.locator("#dispatch-development-settings").isVisible(), false);
    await expectText(page, "#active-seed", "1234");
    await page.locator("#new-seed").click();
    await expectText(page, "#active-seed", "9876");
    await page.locator("#incident-preset").selectOption("STRESS_TEST");
    await expectText(page, "#incident-preset-help", "Four times the base probabilities (4×).");
    const seed = "-9223372036854775808";
    await page.locator("#shift-seed").fill(seed);
    await page.locator("#apply-seed").click();
    await expectText(page, "#active-seed", seed);
    await page.getByRole("button", {name: "Start", exact: true}).click();
    await expectText(page, "#shift-status", "Running");
    assert.equal(await page.locator("#incident-preset").isDisabled(), true);
    assert.equal(await page.locator("#new-seed").isDisabled(), true);

    fixture.obstruct();
    await expectText(page, "#incident-counts", "1 active · 0 resolved");
    const center = page.locator("#dispatch-incidents");
    const closure = center.locator("li").filter({hasText: "Road closure"});
    assert.match(await closure.innerText(), /Alex/);
    assert.match(await closure.innerText(), /00:00:30/);
    assert.match(await closure.innerText(), /00:10:30/);
    assert.match(await closure.innerText(), /Active/);
    const driver = page.locator(".dispatch-driver-card").filter({hasText: "Alex"});
    assert.equal(await driver.getAttribute("data-state"), "immobilized");
    assert.match(await driver.innerText(), /ETA 00:15:00/);
    const marker = page.locator(".dispatch-shift-marker[title=Alex] .map-pin");
    assert.equal(await marker.getAttribute("data-state"), "immobilized");
    const alert = page.locator('.toast[data-kind="warning"]').filter({hasText: /road closure/i});
    await alert.waitFor();
    await alert.getByRole("button", {name: "Dismiss notification"}).click();
    fixture.waitAtObstruction();
    await expectText(page, "#shift-clock", "00:01:00");
    assert.equal(await alert.count(), 0);
    assert.equal(await closure.count(), 1);

    fixture.recover();
    await expectText(page, "#incident-counts", "0 active · 1 resolved");
    assert.match(await closure.innerText(), /Resolved/);
    assert.match(await page.locator("#dispatch-events").innerText(), /resumed after the road closure/);
    fixture.breakDown();
    await expectText(page, "#shift-status", "Intervention required");
    assert.match(await page.locator("#shift-intervention-status").innerText(), /standstill/);
    page.once("dialog", dialog => dialog.accept());
    await page.getByRole("button", {name: "End shift"}).click();
    await expectText(page, "#shift-status", "Incomplete");
    assert.match(await center.innerText(), /Vehicle breakdown/);
    assert.match(await center.innerText(), /Requires intervention/);
    assert.equal(await driver.getAttribute("data-state"), "unavailable");
    assert.equal(await marker.getAttribute("data-state"), "unavailable");
    assert.match(await driver.innerText(), /1 left/);
    assert.match(await driver.innerText(), /Undelivered · Library/);
    assert.match(await driver.innerText(), /No completion ETA/);
    await expectText(page, "#summary-outcome", "Incomplete");
    await expectText(page, "#summary-undelivered", "1");
    await expectText(page, "#summary-deliveries", "0 / 1");
    await expectText(page, "#summary-planned", "00:05:00");
    await expectText(page, "#summary-elapsed", "00:10:50");
    await expectText(page, "#summary-difference", "—");
    await expectText(page, "#summary-incidents", "2");
    await expectText(page, "#summary-delay", "10");
    assert.match(await page.locator("#summary-returns").innerText(), /0 drivers returned · 1 unavailable \(Alex\)/);
    assert.match(await page.locator("#summary-settings").textContent(), new RegExp("Stress test.*" + seed));

    page.once("dialog", dialog => dialog.accept());
    await page.getByRole("button", {name: "Reset", exact: true}).click();
    await expectText(page, "#shift-status", "Ready");
    await expectText(page, "#active-seed", seed);
    await expectText(page, "#incident-counts", "0 active · 0 resolved");
    assert.equal(await page.locator("#incident-preset").inputValue(), "STRESS_TEST");
    assert.equal(await center.locator("li").count(), 0);
    assert.deepEqual(errors, []);
});

test("Dispatch previews, cancels, and confirms assignments while preserving the clock and map viewport", {timeout: 25000}, async context => {
    const fixture = dispatchFixture();
    const {page, errors} = await openDispatch(context, fixture);
    await page.getByRole("button", {name: "Start", exact: true}).click();
    await expectText(page, "#shift-status", "Running");
    fixture.move();
    await expectText(page, "#shift-clock", "00:00:30");
    const alex = page.locator(".dispatch-driver-card").filter({hasText: "Alex"});
    await alex.getByRole("button", {name: "Manage assignments for Alex"}).click();
    const modal = page.getByRole("dialog", {name: "Manage assignments"});
    await modal.waitFor();
    await expectText(page, "#shift-status", "Paused");
    await modal.getByRole("button", {name: "Cancel"}).click();
    await expectText(page, "#shift-clock", "00:00:30");
    await page.getByRole("button", {name: "Resume", exact: true}).click();
    fixture.breakDown();
    await expectText(page, "#shift-status", "Intervention required");
    await page.getByRole("button", {name: "Zoom in"}).click();
    const marker = page.locator(".dispatch-shift-marker[title=Alex]");
    await page.waitForFunction(() => !document.querySelector(".leaflet-zoom-anim"));
    const markerPosition = await marker.evaluate(element => element.style.transform);
    const incident = page.locator("#dispatch-incidents li").filter({hasText: "Vehicle breakdown"});
    const alert = page.locator('.toast[data-kind="warning"]').filter({hasText: /breakdown/i});
    await alert.getByRole("button", {name: "Dismiss notification"}).click();
    await incident.getByRole("button", {name: "Acknowledge"}).click();
    await incident.getByText(/Acknowledged/).waitFor();
    assert.equal(await alex.getAttribute("data-state"), "unavailable");
    assert.equal(await alert.count(), 0);
    await incident.getByRole("button", {name: "Manage assignments"}).click();
    await modal.getByLabel("Select all").check();
    await modal.getByLabel("Receiving driver or queue").selectOption("queue");
    fixture.failRoute();
    await modal.getByRole("button", {name: "Preview change"}).click();
    await expectText(page, "#assignment-message", "Road routing is temporarily unavailable.");
    assert.equal(await page.locator("#dispatch-unassigned").isVisible(), false);
    assert.match(await alex.innerText(), /Undelivered · Library/);
    await modal.getByRole("button", {name: "Preview change"}).click();
    await modal.getByRole("table").waitFor();
    assert.match(await modal.getByRole("table").innerText(), /1 → 0/);
    const pausedReads = fixture.reads;
    await modal.getByRole("button", {name: "Cancel"}).click();
    await modal.waitFor({state: "hidden"});
    assert.equal(await page.locator("#dispatch-unassigned").isVisible(), false);
    await expectText(page, "#shift-clock", "00:10:50");
    assert.equal(fixture.reads, pausedReads);

    await incident.getByRole("button", {name: "Manage assignments"}).click();
    await modal.getByLabel("Select all").check();
    await modal.getByLabel("Receiving driver or queue").selectOption("queue");
    await modal.getByRole("button", {name: "Preview change"}).click();
    await modal.getByRole("button", {name: "Confirm change"}).click();
    const queue = page.locator("#dispatch-unassigned");
    await queue.waitFor();
    await page.locator('.map-stop-marker[title="Unassigned · Library"]').waitFor();
    await queue.getByRole("button", {name: "Assign deliveries"}).click();
    await modal.getByLabel("Select all").check();
    await modal.getByLabel("Receiving driver or queue").selectOption("sam");
    await modal.getByRole("button", {name: "Preview change"}).click();
    await modal.getByText("Revised fleet estimate").waitFor();
    assert.match(await modal.getByRole("table").innerText(), /Sam.*0 → 1.*00:15:00.*\+00:02:00/s);
    await modal.getByRole("button", {name: "Confirm change"}).click();
    await expectText(page, "#shift-status", "Paused");
    await page.locator('.map-stop-marker[title="Sam · Stop 1 · Library"]').waitFor();
    assert.equal(await marker.evaluate(element => element.style.transform), markerPosition);
    assert.equal(await page.locator(".dispatch-completed-route").count(), 1);
    assert.equal(await page.locator(".driver-route").count(), 3);
    assert.equal(await queue.isVisible(), false);
    assert.equal(await fixture.reads, pausedReads);
    await page.getByRole("button", {name: "Resume", exact: true}).click();
    fixture.finishRecovery();
    await expectText(page, "#shift-status", "Completed");
    await expectText(page, "#summary-deliveries", "1 / 1");
    await expectText(page, "#summary-outcome", "Deliveries complete");
    assert.match(await page.locator("#summary-returns").innerText(), /1 driver returned \(Sam\).*Fleet recovery incomplete/);
    assert.match(await page.locator("#dispatch-events").innerText(), /Shift started.*Breakdown acknowledged.*Sam's route was updated.*Sam completed Library/s);
    assert.deepEqual(fixture.interventions, ["preview", "preview", "cancel", "preview", "confirm", "preview", "confirm"]);
    assert.deepEqual(errors, []);
});
