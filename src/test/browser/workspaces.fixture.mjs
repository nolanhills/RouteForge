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
    let loads = 0;
    let reads = 0;
    let closed = 0;
    const commands = [];
    const snapshot = () => {
        const finished = status === "COMPLETED";
        const completedStops = Number(finished && !breakdown);
        const started = status !== "READY";
        const incidents = [];
        if (closureStatus) {
            incidents.push({id: 1, type: "ROAD_CLOSURE", driverId: "alex", occurredAtMillis: 30000,
                status: closureStatus, recoveryAtMillis: 630000});
        }
        if (breakdown) {
            incidents.push({id: 2, type: "VEHICLE_BREAKDOWN", driverId: "alex", occurredAtMillis: elapsedMillis,
                status: "REQUIRES_INTERVENTION", recoveryAtMillis: null});
        }
        const state = breakdown ? "UNAVAILABLE" : finished ? "FINISHED" : closureStatus === "ACTIVE" ? "IMMOBILIZED"
            : started ? "EN_ROUTE" : "READY";
        return {
            status, speed, elapsedMillis, completedStops, totalStops: 1, preset, seed, incidents,
            activeIncidents: Number(closureStatus === "ACTIVE"), resolvedIncidents: Number(closureStatus === "RESOLVED"),
            developmentIncidentsEnabled: false, forcedIncident: null,
            drivers: [
                {driverId: "alex", name: "Alex", state, destination: completedStops ? null : delivery,
                    position: (elapsedMillis === 30000 || closureStatus) ? bend : depot.position,
                    remainingStopIds: completedStops ? [] : [delivery.id],
                    completedStopIds: completedStops ? [delivery.id] : [],
                    estimatedCompletionMillis: breakdown ? null : closureStatus ? 900000 : 300000,
                    activeIncidentType: breakdown ? "VEHICLE_BREAKDOWN" : closureStatus === "ACTIVE" ? "ROAD_CLOSURE" : null,
                    finishedAtMillis: completedStops ? 300000 : null},
                {driverId: "sam", name: "Sam", state: started ? "FINISHED" : "READY", destination: null, position: depot.position,
                    remainingStopIds: [], completedStopIds: [], estimatedCompletionMillis: 0, finishedAtMillis: started ? 0 : null}
            ],
            events: [
                ...(started ? [{elapsedMillis: 0, message: "Shift started."}] : []),
                ...(closureStatus ? [{elapsedMillis: 30000, type: "INCIDENT_OCCURRED", message: "Alex stopped for a road closure."}] : []),
                ...(closureStatus === "RESOLVED" ? [{elapsedMillis: 630000, type: "INCIDENT_RESOLVED",
                    message: "Alex resumed after the road closure."}] : []),
                ...(breakdown ? [{elapsedMillis, type: "INCIDENT_OCCURRED",
                    message: "Alex became unavailable after a vehicle breakdown."}] : []),
                ...(completedStops ? [{elapsedMillis: 240000, message: "Alex completed Library."},
                    {elapsedMillis: 300000, message: "Alex returned to the depot."}] : [])
            ],
            summary: finished ? {elapsedMillis, completedStops, totalStops: 1, totalDriveMillis: 120000,
                totalServiceMillis: 180000, totalDistanceMeters: 800, driversReturned: completedStops, driverCount: 2,
                outcome: breakdown ? "INCOMPLETE" : "COMPLETE", plannedCompletionMillis: 300000,
                undeliveredStops: 1 - completedStops, unavailableDrivers: Number(breakdown), incidentCount: incidents.length,
                incidentsByType: Object.fromEntries(incidents.map(incident => [incident.type, 1])),
                incidentDelayMillis: closureStatus ? 600000 : 0, completionDifferenceMillis: breakdown ? null : 0,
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
            if (path.endsWith("/commands")) {
                const {command, speed: selected, preset: requestedPreset, seed: requestedSeed} = await payload();
                commands.push(command);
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
        breakDown() { elapsedMillis = 650000; breakdown = true; status = "COMPLETED"; },
        get loads() { return loads; },
        get reads() { return reads; },
        get closed() { return closed; },
        commands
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
