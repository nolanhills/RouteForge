import {incidentNames, incidentPresets, incidentStatuses, newIncidents} from "./dispatch-incidents.js";
import {canIntervene, DispatchInterventions} from "./dispatch-interventions.js";
import {DispatchMap} from "./dispatch-map.js";
import {DispatchReoptimization} from "./dispatch-reoptimization.js";
import {DispatchSession} from "./dispatch-session.js";
import {initDispatchWorkspace} from "./dispatch-workspace.js";
import {button, colorOf, fillIcons, icon, node, notify} from "./workspace-ui.js";

fillIcons();
const $ = id => document.getElementById(id);
const apiBase = document.body.dataset.apiBase + "/dispatch";
const shiftStatus = {
    READY: ["Ready", "Start", "START", "play"],
    RUNNING: ["Running", "Pause", "PAUSE", "pause"],
    PAUSED: ["Paused", "Resume", "RESUME", "play"],
    INTERVENTION_REQUIRED: ["Intervention required", "Resume", null, "play"],
    COMPLETED: ["Completed", "Start", null, "play"]
};
const driverStatus = {
    READY: "Ready", EN_ROUTE: "En Route", DELAYED: "Delayed", IMMOBILIZED: "Immobilized",
    SERVICING: "Servicing", UNAVAILABLE: "Unavailable", REMOVED: "Removed from service", FINISHED: "Finished"
};
const distanceFormat = new Intl.NumberFormat(undefined, {maximumFractionDigits: 1});
const delayFormat = new Intl.NumberFormat(undefined, {maximumFractionDigits: 2});
const presetSelect = $("incident-preset");
const seedInput = $("shift-seed");
const forcedSelect = $("forced-incident");
const forcedDriverSelect = $("forced-incident-driver");

const workspace = initDispatchWorkspace();
const map = new DispatchMap($("route-map"), message => {
    $("dispatch-map-unavailable").hidden = !message;
    $("dispatch-map-unavailable-text").textContent = message;
});
const driverCards = new Map();
const incidentRows = new Map();
const incidentPriority = {REQUIRES_INTERVENTION: 0, ACTIVE: 1};
const speeds = [...$("shift-speeds").querySelectorAll("button")];
const plansDialog = $("dispatch-plans-dialog");
let scenario;
let planListRevision = 0;
const session = new DispatchSession({
    request, onLoad: renderScenario, onSnapshot: renderSnapshot, onBusy: renderControls,
    onError: error => notify(error.message, "error")
});
const interventions = new DispatchInterventions(session, timecode, miles, notify);
const reoptimization = new DispatchReoptimization(session, map, timecode, miles, notify);

async function request(path, {method = "GET", payload, signal, keepalive} = {}) {
    let response;
    try {
        response = await fetch(apiBase + path, {
            method, signal, keepalive, cache: "no-store",
            headers: {
                Accept: "application/json, application/problem+json",
                ...(payload === undefined ? {} : {"Content-Type": "application/json"})
            },
            body: payload === undefined ? undefined : JSON.stringify(payload)
        });
    } catch (error) {
        if (signal?.aborted) throw error;
        throw new Error("RouteForge could not reach the local server. Check that it is running and try again.");
    }
    if (response.status === 204) return undefined;
    const data = await response.json().catch(() => null);
    if (!response.ok || data === null) {
        const error = new Error(data?.detail || "This dispatch request could not be completed. Try again in a moment.");
        error.status = response.status;
        throw error;
    }
    return data;
}

function renderScenario(loaded, attribution) {
    workspace.setCompleted(false);
    scenario = loaded;
    map.load(scenario, attribution);
    $("dispatch-map-empty").hidden = Boolean(scenario);
    $("dispatch-map-subtitle").textContent = scenario
        ? scenario.planName + " · Simulated driver positions"
        : "Simulated driver positions";

    driverCards.clear();
    incidentRows.clear();
    clearSeedInput();
    forcedDriverSelect.replaceChildren(new Option("All eligible drivers", ""));
    const driverList = $("dispatch-driver-list");
    driverList.replaceChildren();
    $("dispatch-driver-count").textContent = scenario ? String(scenario.assignments.length) : "";
    $("dispatch-drivers-empty").hidden = Boolean(scenario);
    for (const [index, assignment] of (scenario?.assignments || []).entries()) {
        const {driverId, name, legs} = assignment;
        forcedDriverSelect.add(new Option(name, driverId));
        const swatch = node("span", "dispatch-driver-swatch");
        swatch.style.setProperty("--route-color", colorOf(index));
        swatch.setAttribute("aria-hidden", "true");
        const status = node("span", "status-badge");
        const locate = button("icon-button", "Locate " + name + " on map", () => map.locate(driverId), icon("focus"));
        locate.hidden = !map.ready;
        const destination = node("strong");
        const target = node("p", "dispatch-destination", destination);
        const progress = node("p", "dispatch-driver-progress");
        const eta = node("p", "dispatch-driver-eta");
        const incident = node("p", "dispatch-driver-incident");
        const outstanding = node("p", "dispatch-driver-outstanding");
        const manage = button("text-button dispatch-manage", null, () => interventions.open(driverId), "Manage assignments");
        manage.setAttribute("aria-label", "Manage assignments for " + name);
        manage.dataset.dispatchIntervention = "";
        const recover = button("text-button", null, null, "Recover work");
        recover.hidden = true;
        recover.setAttribute("aria-label", "Recover work for " + name);
        const actions = node("div", "dispatch-incident-actions", manage, recover);
        incident.hidden = outstanding.hidden = true;
        const details = node("div", "dispatch-driver-details", target, eta, incident, outstanding);
        details.id = "dispatch-driver-details-" + index;
        details.hidden = true;
        const toggle = button("icon-button dispatch-driver-toggle", "Show details for " + name, () => {
            details.hidden = !details.hidden;
            toggle.setAttribute("aria-expanded", String(!details.hidden));
            toggle.title = (details.hidden ? "Show" : "Hide") + " details for " + name;
            toggle.setAttribute("aria-label", toggle.title);
        }, icon("chevron"));
        toggle.setAttribute("aria-controls", details.id);
        toggle.setAttribute("aria-expanded", "false");
        const heading = node("div", "dispatch-driver-heading", swatch, node("h3", null, name), status, locate, toggle);
        const overview = node("div", "dispatch-driver-overview", progress, actions);
        const element = node("li", "dispatch-driver-card", heading, overview, details);
        driverCards.set(driverId, {
            status, destination, progress, eta, incident, outstanding, element, manage, recover,
            name, stopNames: new Map(legs.map(({destination}) => [destination.id, destination.name])),
            assigned: Boolean(legs.length)
        });
        driverList.append(element);
    }
    $("dispatch-events").replaceChildren();
    $("dispatch-incidents").replaceChildren();
}

function renderControls() {
    const snapshot = session.snapshot;
    const [label, action, command, actionIcon] = shiftStatus[snapshot?.status] || ["No plan", "Start", null, "play"];
    const status = $("shift-status");
    const incomplete = (snapshot?.summary?.deliveryOutcome ?? snapshot?.summary?.outcome) === "INCOMPLETE";
    status.textContent = incomplete ? "Incomplete" : label;
    status.dataset.state = incomplete ? "incomplete" : snapshot?.status.toLowerCase() || "empty";
    const shiftAction = $("shift-action");
    if ($("shift-action-label").textContent !== action) {
        shiftAction.firstElementChild.replaceWith(icon(actionIcon));
        $("shift-action-label").textContent = action;
    }
    shiftAction.disabled = session.busy || !command;
    const shiftEnd = $("shift-end");
    shiftEnd.hidden = !["PAUSED", "INTERVENTION_REQUIRED"].includes(snapshot?.status);
    shiftEnd.disabled = session.busy;
    $("shift-intervention-notice").hidden = snapshot?.status !== "INTERVENTION_REQUIRED";
    setText($("shift-intervention-status"), snapshot?.recoveryPossible
        ? "Operations are at a standstill. Assign outstanding deliveries to available drivers, then resume."
        : "No eligible drivers remain. Recovery is impossible with this fleet. End the shift to record the outcome.");
    $("shift-reset").disabled = session.busy || !snapshot || (snapshot.status === "READY" && snapshot.speed === 1);
    $("dispatch-fit-map").disabled = !scenario || !map.ready;
    $("open-dispatch-plans").disabled = session.busy;
    for (const speed of speeds) {
        speed.disabled = session.busy || !snapshot || ["COMPLETED", "INTERVENTION_REQUIRED"].includes(snapshot.status);
        speed.setAttribute("aria-pressed", String(Number(speed.dataset.speed) === (snapshot?.speed || 1)));
    }
    const settingsLocked = session.busy || snapshot?.status !== "READY";
    presetSelect.disabled = seedInput.disabled = $("new-seed").disabled = settingsLocked;
    forcedSelect.disabled = settingsLocked || !snapshot?.developmentIncidentsEnabled;
    forcedDriverSelect.disabled = forcedSelect.disabled || !forcedSelect.value;
    $("apply-seed").disabled = settingsLocked || !seedInput.value.trim();
    for (const control of document.querySelectorAll("[data-dispatch-intervention]")) {
        control.hidden = !canIntervene(snapshot);
        control.disabled = session.busy;
    }
    interventions.renderControls();
    reoptimization.renderControls();
}

function renderSettings(snapshot) {
    const preset = snapshot?.preset || "REALISTIC";
    presetSelect.value = preset;
    setText($("incident-preset-help"), incidentPresets[preset].help);
    setText($("active-seed"), snapshot?.seed ?? "—");
    $("dispatch-development-settings").hidden = !snapshot?.developmentIncidentsEnabled;
    forcedSelect.value = snapshot?.forcedIncident || "";
    forcedDriverSelect.value = snapshot?.forcedIncidentDriverId || "";
}

async function configureIncidents(seed) {
    const applied = await session.command("CONFIGURE_INCIDENTS", {
        preset: presetSelect.value, seed, forcedIncident: forcedSelect.value || undefined,
        forcedIncidentDriverId: forcedSelect.value && forcedDriverSelect.value || undefined
    });
    renderSettings(session.snapshot);
    return applied;
}

async function applySeed() {
    const value = seedInput.value.trim();
    if (!value) return true;
    const parsed = /^[+-]?\d+$/.test(value) ? BigInt(value) : null;
    if (parsed === null || parsed < -(2n ** 63n) || parsed >= 2n ** 63n) {
        seedInput.setCustomValidity("Enter a whole number from −9223372036854775808 to 9223372036854775807.");
        seedInput.reportValidity();
        return false;
    }
    if (!await configureIncidents(parsed.toString())) return false;
    clearSeedInput();
    renderControls();
    return true;
}

function clearSeedInput() {
    seedInput.value = "";
    seedInput.setCustomValidity("");
}

function timecode(milliseconds) {
    const seconds = Math.floor(milliseconds / 1000);
    return [Math.floor(seconds / 3600), Math.floor(seconds / 60) % 60, seconds % 60]
        .map(value => String(value).padStart(2, "0")).join(":");
}

function setClock(time, milliseconds) {
    const text = timecode(milliseconds);
    if (time.textContent !== text) {
        time.textContent = text;
        time.dateTime = "PT" + Math.floor(milliseconds / 1000) + "S";
    }
}

function miles(meters) {
    return distanceFormat.format(meters / 1609.344) + " mi";
}

function updateDrivers(snapshot) {
    map.update(snapshot.drivers, driverStatus, snapshot.deliveries,
        snapshot.status + "/" + snapshot.revision + "/" + snapshot.events.at(-1)?.id);
    const stopNames = new Map((snapshot.deliveries || []).map(({stop}) => [stop.id, stop.name]));
    for (const driver of snapshot.drivers) {
        const card = driverCards.get(driver.driverId);
        const completed = driver.completedStopIds.length;
        const remaining = driver.remainingStopIds.length;
        setText(card.status, driverStatus[driver.state]);
        card.status.dataset.state = card.element.dataset.state = driver.state.toLowerCase();
        const destination = destinationLabel(driver);
        setText(card.destination, destination || (remaining || completed ? "At depot" : "No deliveries assigned"));
        setText(card.progress, completed + " done · " + remaining + " left");
        const estimate = driver.estimatedCompletionMillis;
        const returned = driver.returnedToDepot ?? (driver.finishedAtMillis != null && card.assigned);
        setText(card.eta, returned
            ? "Returned " + timecode(driver.finishedAtMillis)
            : !remaining && !completed && driver.state === "FINISHED" ? ""
                : estimate == null ? "No completion ETA" : "ETA " + timecode(estimate));
        card.incident.hidden = !driver.activeIncidentType;
        setText(card.incident, incidentNames[driver.activeIncidentType] || "");
        card.manage.dataset.dispatchIntervention = "";
        if (driver.state === "REMOVED") {
            delete card.manage.dataset.dispatchIntervention;
            card.manage.hidden = true;
        }
        if (driver.state === "UNAVAILABLE" && remaining) {
            card.recover.dataset.reoptimization = "RECOVER_OUTSTANDING";
        } else {
            delete card.recover.dataset.reoptimization;
            card.recover.hidden = true;
        }
        card.outstanding.hidden = !remaining;
        if (!card.outstanding.hidden) {
            const names = driver.remainingStopIds.map(id => stopNames.get(id) || card.stopNames.get(id));
            setText(card.outstanding, (driver.state === "UNAVAILABLE" ? "Undelivered · " : "Assigned · ") + names.join(", "));
        }
    }
}

function destinationLabel(driver) {
    if (driver.state === "REMOVED") return "Removed from active service";
    if (driver.state === "UNAVAILABLE") {
        return driver.activeIncidentType === "SICK_DRIVER" ? "Unavailable before departure" : "Stopped on route";
    }
    if (!driver.destination) return null;
    if (driver.destination.id === scenario.depot.id) return "Returning to depot";
    return (driver.state === "SERVICING" ? "At " : "Next · ") + driver.destination.name;
}

function setText(element, text) {
    if (element.textContent !== text) element.textContent = text;
}

function updateEvents(events) {
    const panel = $("dispatch-events");
    if (panel.childElementCount > events.length
        || (panel.lastElementChild?.dataset.eventId
            && panel.lastElementChild.dataset.eventId !== String(events[panel.childElementCount - 1]?.id))) {
        panel.replaceChildren();
    }
    $("dispatch-events-empty").hidden = Boolean(events.length);
    panel.hidden = !events.length;
    const appended = events.slice(panel.childElementCount);
    if (!appended.length) return;
    const atBottom = panel.scrollHeight - (panel.scrollTop + panel.clientHeight) <= 2;
    for (const event of appended) {
        const time = node("time");
        setClock(time, event.elapsedMillis);
        const row = node("li", null, time, reoptimization.renderEvent(event));
        if (event.id != null) row.dataset.eventId = event.id;
        if (event.type?.startsWith("INCIDENT_")) row.dataset.incident = "";
        panel.append(row);
    }
    if (atBottom) panel.scrollTop = panel.scrollHeight;
}

function createIncidentRow(incident) {
    const status = node("span", "status-badge");
    const heading = node("div", "dispatch-section-line", node("strong", null, incidentNames[incident.type]), status);
    const occurred = node("time");
    setClock(occurred, incident.occurredAtMillis);
    const recovery = node("time");
    const estimate = node("span", null, " · Est. recovery ", recovery);
    const unavailable = node("span", null, " · Permanently unavailable");
    const detail = node("p", null, driverCards.get(incident.driverId)?.name || "Driver", " · ", occurred, estimate, unavailable);
    const counts = node("p");
    const acknowledgedAt = node("time");
    const acknowledged = node("span", null, "Acknowledged ", acknowledgedAt);
    const acknowledge = button("text-button", null, () => acknowledgeIncident(incident.id), "Acknowledge");
    const manage = button("text-button", null, () => interventions.open(incident.driverId), "Manage assignments");
    const optimize = button("text-button", null, null);
    const actions = node("div", "dispatch-incident-actions", acknowledged, acknowledge, manage, optimize);
    const element = node("li", null, heading, detail, counts, actions);
    element.dataset.incidentId = incident.id;
    return {element, status, recovery, estimate, unavailable, counts, acknowledged, acknowledgedAt, acknowledge, manage, optimize};
}

function updateIncidents(snapshot, previous) {
    const incidents = snapshot?.incidents || [];
    const before = previous?.incidents || [];
    const intervention = incidents.filter(incident => incident.status === "REQUIRES_INTERVENTION").length;
    const counts = (snapshot?.activeIncidents ?? 0) + " active · " + (snapshot?.resolvedIncidents ?? 0) + " resolved";
    setText($("incident-counts"), counts + (intervention ? " · " + intervention + " require intervention" : ""));
    $("dispatch-incidents-empty").hidden = Boolean(incidents.length);
    const list = $("dispatch-incidents");
    list.hidden = !incidents.length;
    if (!incidents.length) {
        if (incidentRows.size) list.replaceChildren();
        incidentRows.clear();
        return;
    }
    const remainingCount = (state, driverId) => state?.drivers.find(driver => driver.driverId === driverId)?.remainingStopIds.length ?? 0;
    if (incidents.length === before.length && list.childElementCount === incidents.length
        && canIntervene(snapshot) === canIntervene(previous)
        && incidents.every(({id, status, recoveryAtMillis, acknowledgedAtMillis, driverId}, index) =>
            id === before[index].id && status === before[index].status && recoveryAtMillis === before[index].recoveryAtMillis
            && acknowledgedAtMillis === before[index].acknowledgedAtMillis
            && remainingCount(snapshot, driverId) === remainingCount(previous, driverId))) {
        return;
    }
    const scrollTop = list.scrollTop;
    const listTop = scrollTop ? list.getBoundingClientRect().top : 0;
    const anchor = scrollTop && [...list.children].find(row => row.getBoundingClientRect().bottom > listTop);
    const anchorTop = anchor && anchor.getBoundingClientRect().top;
    const focused = list.contains(document.activeElement) && document.activeElement;
    const currentIds = new Set(incidents.map(({id}) => id));
    for (const [id, row] of incidentRows) {
        if (currentIds.has(id)) continue;
        row.element.remove();
        incidentRows.delete(id);
    }
    const ordered = [...incidents].reverse().sort((left, right) =>
        (incidentPriority[left.status] ?? 2) - (incidentPriority[right.status] ?? 2));
    let next = list.firstElementChild;
    const actionable = canIntervene(snapshot);
    for (const incident of ordered) {
        const row = incidentRows.get(incident.id) || createIncidentRow(incident);
        incidentRows.set(incident.id, row);
        const remaining = remainingCount(snapshot, incident.driverId);
        const temporary = incident.status === "ACTIVE";
        const permanent = incident.status === "REQUIRES_INTERVENTION";
        const acknowledgedAt = incident.acknowledgedAtMillis;
        setText(row.status, incidentStatuses[incident.status]);
        row.status.dataset.state = incident.status.toLowerCase();
        setText(row.counts, remaining + " outstanding deliveries");
        row.estimate.hidden = !temporary || incident.recoveryAtMillis == null;
        if (!row.estimate.hidden) setClock(row.recovery, incident.recoveryAtMillis);
        row.unavailable.hidden = !permanent;
        row.acknowledged.hidden = acknowledgedAt == null;
        if (!row.acknowledged.hidden) setClock(row.acknowledgedAt, acknowledgedAt);
        for (const [control, available] of [[row.acknowledge, acknowledgedAt == null], [row.manage, remaining > 0]]) {
            control.toggleAttribute("data-dispatch-intervention", available);
            control.hidden = !available || !actionable;
        }
        if (temporary || permanent && remaining) {
            row.optimize.dataset.reoptimization = temporary ? "REOPTIMIZE_FLEET" : "RECOVER_OUTSTANDING";
            setText(row.optimize, temporary ? "Reoptimize routes" : "Recover work");
        } else {
            delete row.optimize.dataset.reoptimization;
        }
        row.optimize.hidden = !actionable || !row.optimize.hasAttribute("data-reoptimization");
        if (row.element !== next) list.insertBefore(row.element, next);
        next = row.element.nextElementSibling;
    }
    if (focused && focused !== document.activeElement && list.contains(focused) && !focused.hidden) {
        focused.focus({preventScroll: true});
    }
    if (anchor && list.contains(anchor)) {
        list.scrollTop += anchor.getBoundingClientRect().top - anchorTop;
    } else if (scrollTop) {
        list.scrollTop = scrollTop;
    }
}

async function acknowledgeIncident(incidentId) {
    if (session.busy) return;
    if (session.snapshot.status === "RUNNING" && !await session.command("PAUSE")) return;
    const revision = session.snapshot?.revision;
    if (canIntervene(session.snapshot)) await session.command("ACKNOWLEDGE_INCIDENT", {incidentId, revision});
}

function updateSummary(summary, snapshot) {
    $("shift-summary").hidden = !summary;
    if (!summary) return;
    const incomplete = (summary.deliveryOutcome ?? summary.outcome) === "INCOMPLETE";
    const outcome = $("summary-outcome");
    outcome.dataset.state = incomplete ? "incomplete" : "complete";
    outcome.textContent = incomplete ? "Incomplete" : summary.fleetOutcome === "INCOMPLETE" ? "Deliveries complete" : "Complete";
    const unavailable = summary.unavailableDrivers ?? 0;
    const removed = summary.removedDrivers ?? 0;
    const idle = snapshot.drivers.filter(driver => driver.state === "FINISHED"
        && !(driver.returnedToDepot ?? driverCards.get(driver.driverId)?.assigned)).length;
    const returned = summary.driversReturned === 1 ? " driver returned" : " drivers returned";
    const returnedNames = snapshot.drivers.filter(driver => driver.returnedToDepot
        ?? (driver.state === "FINISHED" && driverCards.get(driver.driverId)?.assigned))
        .map(driver => driver.name);
    const unavailableNames = snapshot.drivers.filter(driver => driver.state === "UNAVAILABLE").map(driver => driver.name);
    const removedNames = snapshot.drivers.filter(driver => driver.state === "REMOVED").map(driver => driver.name);
    const awayNames = snapshot.drivers.filter(driver => !["FINISHED", "REMOVED", "UNAVAILABLE"].includes(driver.state))
        .map(driver => driver.name);
    const names = drivers => drivers.length ? " (" + drivers.join(", ") + ")" : "";
    $("summary-returns").textContent = summary.driversReturned + returned + names(returnedNames)
        + " · " + unavailable + " unavailable" + names(unavailableNames) + " · " + removed + " removed" + names(removedNames)
        + (awayNames.length ? " · " + awayNames.length + " away from the depot" + names(awayNames) : "")
        + (idle ? " · " + idle + " stayed at the depot" : "")
        + (summary.fleetOutcome ? " · Fleet recovery " + summary.fleetOutcome.toLowerCase() : "");
    $("summary-deliveries").textContent = summary.completedStops + " / " + summary.totalStops;
    $("summary-undelivered").textContent = summary.undeliveredStops ?? summary.totalStops - summary.completedStops;
    $("summary-planned").textContent = summary.plannedCompletionMillis == null ? "—" : timecode(summary.plannedCompletionMillis);
    const difference = summary.completionDifferenceMillis;
    $("summary-difference").textContent = difference == null ? "—"
        : difference === 0 ? "On plan" : timecode(Math.abs(difference)) + (difference > 0 ? " later" : " earlier");
    $("summary-distance").textContent = miles(summary.totalDistanceMeters);
    $("summary-actual-distance").textContent = summary.actualDistanceMeters == null ? "—" : miles(summary.actualDistanceMeters);
    $("summary-actual-driving").textContent = summary.actualDriveMillis == null ? "—" : timecode(summary.actualDriveMillis);
    $("summary-actual-service").textContent = summary.actualServiceMillis == null ? "—" : timecode(summary.actualServiceMillis);
    $("summary-unassigned").textContent = summary.unassignedStops ?? 0;
    $("summary-interventions").textContent = summary.interventionCount ?? 0;
    $("summary-optimizations").textContent = summary.optimizationCount ?? 0;
    $("summary-unique-recovered").textContent = summary.uniqueRecoveredDeliveries ?? 0;
    $("summary-unique-reassigned").textContent = summary.uniqueReassignedDeliveries ?? 0;
    $("summary-reassignments").textContent = summary.reassignmentOperations ?? 0;
    $("summary-driving").textContent = timecode(summary.totalDriveMillis);
    $("summary-service").textContent = timecode(summary.totalServiceMillis);
    $("summary-elapsed").textContent = timecode(summary.elapsedMillis);
    $("summary-incidents").textContent = summary.incidentCount ?? 0;
    $("summary-delay").textContent = delayFormat.format((summary.incidentDelayMillis ?? 0) / 60000);
    const breakdown = Object.entries(incidentNames).flatMap(([type, name]) => {
        const count = summary.incidentsByType?.[type];
        return count ? [name + " × " + count] : [];
    });
    $("summary-incident-breakdown").hidden = !breakdown.length;
    $("summary-incident-breakdown").textContent = breakdown.join(" · ");
    const forced = incidentNames[summary.forcedIncident];
    const forcedDriver = driverCards.get(snapshot.forcedIncidentDriverId)?.name;
    $("summary-settings").textContent = incidentPresets[summary.preset || snapshot.preset || "REALISTIC"].name
        + " · Seed " + (summary.seed ?? snapshot.seed ?? "—")
        + (forced ? " · Forced incident " + forced + (forcedDriver ? " · " + forcedDriver : "") : "");
}

function renderSnapshot(snapshot, previous) {
    workspace.setCompleted(snapshot?.status === "COMPLETED");
    const clock = $("shift-clock");
    setClock(clock, snapshot?.elapsedMillis || 0);
    const progress = $("fleet-progress");
    progress.max = snapshot?.totalStops || 1;
    progress.value = snapshot?.completedStops || 0;
    setText($("fleet-progress-label"), snapshot ? snapshot.completedStops + " / " + snapshot.totalStops : "—");
    if (snapshot) updateDrivers(snapshot);
    interventions.update(snapshot, previous);
    reoptimization.update(snapshot);
    updateEvents(snapshot?.events || []);
    updateIncidents(snapshot, previous);
    updateSummary(snapshot?.summary, snapshot);
    reoptimization.renderSummary(snapshot?.summary);
    updateNotifications(snapshot, previous);
    renderSettings(snapshot);
    renderControls();
}

function updateNotifications(snapshot, previous) {
    if (snapshot?.status === "READY" && previous?.status && previous.status !== "READY") notify();
    const occurrences = newIncidents(snapshot?.incidents || [], previous?.incidents || []);
    const messages = occurrences.slice(0, 2).map(incident =>
        incidentNames[incident.type] + " · " + (driverCards.get(incident.driverId)?.name || "Driver") + ".");
    if (occurrences.length > 2) messages.push((occurrences.length - 2) + " more in the incident center.");
    const incomplete = (snapshot?.summary?.deliveryOutcome ?? snapshot?.summary?.outcome) === "INCOMPLETE";
    const fleetIncomplete = snapshot?.summary?.fleetOutcome === "INCOMPLETE";
    if (snapshot?.status === "INTERVENTION_REQUIRED" && previous?.status !== "INTERVENTION_REQUIRED") {
        messages.push("Operations paused for dispatcher intervention.");
    }
    if (snapshot?.status === "COMPLETED" && previous?.status !== "COMPLETED") {
        messages.push(incomplete ? "Shift ended incomplete. Review the final summary."
            : fleetIncomplete ? "All deliveries completed. Fleet recovery is incomplete."
            : "Shift completed. Review the final summary.");
    }
    if (messages.length) notify(messages.join(" "), occurrences.length || incomplete || fleetIncomplete
        || snapshot?.status === "INTERVENTION_REQUIRED" ? "warning" : "success");
}

async function showPlans() {
    if (!plansDialog.open) plansDialog.showModal();
    const revision = ++planListRevision;
    const panel = $("dispatch-plans");
    panel.replaceChildren(node("p", "empty-text", "Loading optimized plans…"));
    try {
        const plans = await request("/plans");
        if (revision !== planListRevision || !plansDialog.open) return;
        if (!plans.length) {
            panel.replaceChildren(node("p", "empty-text", "No optimized plans yet. Optimize a delivery plan in Planner first."));
            return;
        }
        const list = node("ul", "saved-plans");
        for (const plan of plans) {
            const choose = button("button button-plain dispatch-plan-choice", null, () => loadPlan(plan),
                node("span", null, plan.name), icon("arrow"));
            list.append(node("li", null, choose));
        }
        panel.replaceChildren(list);
    } catch (error) {
        if (revision !== planListRevision || !plansDialog.open) return;
        panel.replaceChildren(node("p", "dialog-message", error.message),
            button("text-button", null, showPlans, "Reload optimized plans"));
    }
}

async function loadPlan(plan) {
    if (hasProgress() && !window.confirm("Replace the current simulation and discard its progress?")) return;
    plansDialog.close();
    notify("Loading road routes for " + plan.name + "…");
    if (await session.load(plan.id)) {
        notify(plan.name + " is ready to simulate.", "success");
    } else {
        notify();
    }
}

function hasProgress() {
    return Boolean(session.snapshot && session.snapshot.status !== "READY");
}

$("open-dispatch-plans").addEventListener("click", showPlans);
$("close-dispatch-plans").addEventListener("click", () => plansDialog.close());
$("dispatch-fit-map").addEventListener("click", () => map.fit());
$("shift-action").addEventListener("click", async () => {
    const command = shiftStatus[session.snapshot?.status]?.[2];
    if (command && (command !== "START" || await applySeed())) session.command(command);
});
$("shift-reset").addEventListener("click", () => {
    if (!hasProgress() || window.confirm("Reset the clock and discard this simulation's progress?")) {
        session.command("RESET");
    }
});
$("shift-end").addEventListener("click", () => {
    if (window.confirm("End this shift and keep its final delivery and fleet outcomes?")) {
        session.command("END_SHIFT", {revision: session.snapshot?.revision});
    }
});
for (const speed of speeds) {
    speed.addEventListener("click", () => {
        const value = Number(speed.dataset.speed);
        if (value !== session.snapshot?.speed) session.command("SET_SPEED", {speed: value});
    });
}
presetSelect.addEventListener("change", () => configureIncidents());
forcedSelect.addEventListener("change", () => configureIncidents());
forcedDriverSelect.addEventListener("change", () => configureIncidents());
seedInput.addEventListener("input", () => {
    seedInput.setCustomValidity("");
    renderControls();
});
$("shift-seed-form").addEventListener("submit", event => {
    event.preventDefault();
    applySeed();
});
$("new-seed").addEventListener("click", async () => {
    if (await session.command("NEW_SEED")) {
        clearSeedInput();
        renderControls();
    }
});
document.querySelector("[data-keep-workspace]").addEventListener("click", event => {
    if (!(event.ctrlKey || event.metaKey || event.shiftKey || event.altKey)) event.preventDefault();
});
window.addEventListener("beforeunload", event => {
    if (canIntervene(session.snapshot)) {
        event.preventDefault();
        event.returnValue = true;
    }
});
window.addEventListener("pagehide", () => session.clear(false));
window.addEventListener("pageshow", event => {
    if (event.persisted) {
        session.clear();
        notify();
    }
});
