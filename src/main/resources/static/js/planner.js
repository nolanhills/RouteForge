import {PlannerMap} from "./planner-map.js";

const $ = id => document.getElementById(id);
const apiBase = document.body.dataset.apiBase;
const DRIVER_COLORS = ["#2258c4", "#087b6e", "#a93d19", "#7240b3"];
const NEUTRAL_PIN = "#445b7b";
const MAX_DRIVERS = 4;
const MAX_STOPS = 20;
const METERS_PER_MILE = 1609.344;
const SUCCESS_TOAST_DURATION = 5000;
const ICONS = {
    map: '<path d="M3 6l6-3 6 3 6-3v15l-6 3-6-3-6 3zM9 3v15m6-12v15"/>',
    clock: '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3 2"/>',
    folder: '<path d="M3 7h7l2 2h9v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V7zM3 7V5h7l2 2h7"/>',
    plus: '<path d="M12 5v14M5 12h14"/>',
    close: '<path d="m6 6 12 12M18 6 6 18"/>',
    info: '<circle cx="12" cy="12" r="9"/><path d="M12 11v5m0-8v.1"/>',
    success: '<circle cx="12" cy="12" r="9"/><path d="m8 12 2.5 2.5L16 9"/>',
    error: '<circle cx="12" cy="12" r="9"/><path d="M12 7v6m0 3v.1"/>',
    sliders: '<path d="M4 7h16M4 12h16M4 17h16"/><path d="M8 5v4m8 1v4m-6 1v4"/>',
    chart: '<path d="M4 4v16h16M8 15v2m4-6v6m4-10v10"/>',
    depot: '<path d="M3 10 12 4l9 6v10H3zM8 20v-7h8v7m-5-4h2"/>',
    pin: '<path d="M19 10c0 5-7 10-7 10s-7-5-7-10a7 7 0 1 1 14 0z"/><circle cx="12" cy="10" r="2"/>',
    truck: '<path d="M3 6h11v11H3zM14 9h4l3 4v4h-7"/><circle cx="7" cy="17" r="2"/><circle cx="17" cy="17" r="2"/>',
    route: '<circle cx="6" cy="18" r="2.3"/><path d="M6 15.7V11a2 2 0 0 1 2-2h5.5A2.5 2.5 0 0 0 16 6.5V4m-3 3 3-3 3 3"/>',
    arrow: '<path d="M5 12h14m-5-5 5 5-5 5"/>',
    save: '<path d="M4 4h13l3 3v13H4zM8 4v6h8V4m-8 16v-6h8v6"/>',
    focus: '<path d="M9 4H4v5m11-5h5v5M4 15v5h5m11-5v5h-5"/><circle cx="12" cy="12" r="2"/>',
    search: '<circle cx="10.5" cy="10.5" r="5.5"/><path d="m15 15 4 4"/>',
    edit: '<path d="m5 15-1 5 5-1 11-11-4-4zM14 6l4 4"/>',
    remove: '<path d="M5 7h14M9 7V4h6v3m2 0-1 13H8L7 7m4 4v5m2-5v5"/>',
    chevron: '<path d="m6 9 6 6 6-6"/>'
};

function node(tag, className, ...children) {
    const element = document.createElement(tag);
    if (className) element.className = className;
    element.append(...children);
    return element;
}

function fillIcon(element, iconName) {
    element.innerHTML = '<svg class="icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.65" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">'
        + (ICONS[iconName] || "") + "</svg>";
}

for (const element of document.querySelectorAll("[data-icon]")) fillIcon(element, element.dataset.icon);

function icon(name) {
    const element = node("span");
    element.dataset.icon = name;
    element.setAttribute("aria-hidden", "true");
    fillIcon(element, name);
    return element;
}

function button(className, title, action, ...children) {
    const element = node("button", className, ...children);
    element.type = "button";
    if (title) {
        element.title = title;
        element.setAttribute("aria-label", title);
    }
    element.addEventListener("click", action);
    return element;
}

function rowAction(iconName, title, action, danger = false) {
    const element = button(danger ? "icon-button danger" : "icon-button", title, action, icon(iconName));
    element.disabled = state.busy;
    return element;
}

class RequestFailure extends Error {
    constructor(detail, status) {
        super(detail);
        this.status = status;
    }
}

async function request(path, {method = "GET", payload} = {}) {
    let response;
    try {
        response = await fetch(apiBase + path, {
            method,
            headers: {
                Accept: "application/json, application/problem+json",
                ...(payload === undefined ? {} : {"Content-Type": "application/json"})
            },
            body: payload === undefined ? undefined : JSON.stringify(payload)
        });
    } catch {
        throw new RequestFailure("RouteForge could not reach the local server. Check that it is running and try again.", 0);
    }
    if (response.status === 204) return undefined;
    const data = await response.json().catch(() => null);
    if (!response.ok || data === null) {
        const detail = data?.errors?.length
            ? data.errors.map(error => error.field + ": " + error.message).join(" · ")
            : data?.detail || "This request could not be completed. Try again in a moment.";
        throw new RequestFailure(detail, response.status);
    }
    return data;
}

const emptyPlan = () => ({id: null, name: "", depot: null, drivers: [], stops: [], optimization: null});
const state = {
    plan: emptyPlan(),
    dirty: false,
    stale: false,
    busy: false,
    operation: "",
    geo: null,
    geometry: [],
    geometryProblem: "",
    selectedDriver: null,
    selectedStop: null,
    view: "setup"
};

let nextDraftKey = 0;
const draftKey = () => "new-" + ++nextDraftKey;
const keyOf = item => item.id || item.draftKey;
const isConfirmed = address => Boolean(address?.provider && address?.providerLocationId
    && (!state.geo?.provider || address.provider.toLowerCase() === state.geo.provider.toLowerCase())
    && Number.isFinite(address.latitude) && Number.isFinite(address.longitude));
const colorOf = index => DRIVER_COLORS[index % DRIVER_COLORS.length];
const planPath = id => "/plans/" + encodeURIComponent(id);
const titleOf = stop => stop.label?.trim() || stop.location.address;

const routeMap = new PlannerMap($("route-map"), {
    onStop: stopId => selectStop(stopId, true),
    onDriver: driverId => selectDriver(driverId, false),
    onUnavailable: message => {
        $("map-unavailable").hidden = !message;
        $("map-unavailable-text").textContent = message;
    }
});

let dismissTransient;

function notify(message = "", kind = "info") {
    const stack = $("toast-stack");
    const isError = kind === "error";
    const announcement = $(isError ? "toast-alert" : "toast-status");
    if (isError) {
        if ([...stack.querySelectorAll('[data-kind="error"] .toast-text')].some(text => text.textContent === message)) return;
    } else {
        dismissTransient?.();
    }
    if (!message) return;

    const mark = icon(kind);
    mark.className = "toast-mark";
    const text = node("p", "toast-text", message);
    let timer;
    const remove = () => {
        clearTimeout(timer);
        toast.remove();
        if (announcement.textContent === message) announcement.textContent = "";
        if (!isError) dismissTransient = null;
    };
    const dismiss = button("icon-button", isError ? "Dismiss error notification" : "Dismiss notification", remove, icon("close"));
    const toast = node("div", "toast", mark, text, dismiss);
    toast.dataset.kind = kind;
    if (isError) {
        stack.prepend(toast);
    } else {
        dismissTransient = remove;
        stack.append(toast);
    }
    announcement.textContent = message;
    if (kind === "success") {
        timer = setTimeout(() => {
            if (document.activeElement === dismiss) {
                dismiss.addEventListener("blur", remove, {once: true});
            } else {
                remove();
            }
        }, SUCCESS_TOAST_DURATION);
    }
}

function showView(view) {
    state.view = view;
    $("edit-panel").hidden = view !== "setup";
    $("results-panel").hidden = view !== "results";
    $("show-plan").setAttribute("aria-pressed", String(view === "setup"));
    $("show-results").setAttribute("aria-pressed", String(view === "results"));
}

function missingInputs() {
    if (!state.plan.name.trim()) return "Name the delivery plan.";
    if (!isConfirmed(state.plan.depot)) return "Confirm the depot location.";
    if (state.plan.stops.length === 0) return "Add a delivery stop.";
    const unconfirmed = state.plan.stops.filter(stop => !isConfirmed(stop.location)).length;
    if (unconfirmed) return "Confirm " + unconfirmed + (unconfirmed === 1 ? " delivery location." : " delivery locations.");
    if (state.plan.drivers.length === 0) return "Add a driver for this plan.";
    return "";
}

function renderActions() {
    const missing = missingInputs();
    const ready = !missing && Boolean(state.geo?.configured);
    const saveState = $("save-state");
    saveState.textContent = state.dirty ? "Unsaved changes" : state.plan.id ? "Saved locally" : "New plan";
    saveState.dataset.state = state.dirty ? "dirty" : state.plan.id ? "saved" : "new";
    $("plan-name").disabled = state.busy;
    $("save-plan").disabled = state.busy || Boolean(missing) || Boolean(state.plan.id && !state.dirty);
    $("optimize-plan").disabled = state.busy || !ready;
    $("optimize-label").textContent = state.operation === "optimizing" ? "Optimizing…" : "Optimize routes";
    $("readiness").textContent = state.busy ? (state.operation === "optimizing"
        ? "Getting road costs and calculating routes…" : "Saving or loading your plan…")
        : missing || (!state.geo?.configured ? "Configure the routing service to calculate routes."
            : state.stale ? "Routes are outdated. Optimize to update them." : "Ready to optimize.");
    $("readiness").dataset.state = !state.busy && ready && !state.stale ? "ready" : "warn";
    $("new-plan").disabled = state.busy;
    $("open-saved").disabled = state.busy;
    $("add-stop").disabled = state.busy || state.plan.stops.length >= MAX_STOPS;
    $("add-driver").disabled = state.busy || state.plan.drivers.length >= MAX_DRIVERS;
    $("load-sample").disabled = state.busy;
    $("fit-map").disabled = !routeMap.ready || !(isConfirmed(state.plan.depot)
        || state.plan.stops.some(stop => isConfirmed(stop.location)));
}

function render() {
    if ($("plan-name").value !== state.plan.name) $("plan-name").value = state.plan.name;
    renderActions();
    renderEditor();
    renderResults();
    renderMap();
    showView(state.view);
}

function markDirty(routingChanged) {
    state.dirty = true;
    if (routingChanged) {
        state.stale ||= Boolean(state.plan.optimization);
        state.plan.optimization = null;
        state.geometry = [];
        state.geometryProblem = "";
        state.selectedDriver = null;
    }
}

function renderEditor() {
    const {depot, stops, drivers} = state.plan;
    $("stop-count").textContent = stops.length + " / " + MAX_STOPS;
    $("driver-count").textContent = drivers.length + " / " + MAX_DRIVERS;
    $("sample-box").hidden = Boolean(state.plan.id || depot || stops.length || drivers.length);
    const depotPanel = $("depot-content");
    if (!depot) {
        const prompt = button("button button-plain depot-prompt", null,
            () => openAddressEditor("depot"), icon("plus"), "Find depot");
        prompt.id = "edit-depot";
        prompt.disabled = state.busy;
        depotPanel.replaceChildren(prompt);
    } else {
        const status = isConfirmed(depot) ? "Confirmed · Start and return" : "Confirm location";
        const copy = node("div", "row-copy", node("strong", null, depot.address),
            node("small", isConfirmed(depot) ? "" : "needs-confirmation", status));
        const edit = rowAction("edit", "Edit depot location", () => openAddressEditor("depot"));
        edit.id = "edit-depot";
        depotPanel.replaceChildren(node("div", "editor-row", icon("depot"), copy, edit));
    }

    const stopList = node("ol", "editor-list");
    stops.forEach((stop, index) => {
        const selected = keyOf(stop) === state.selectedStop;
        const confirmed = isConfirmed(stop.location);
        const details = confirmed ? (stop.label ? stop.location.address : "") : "Confirm location";
        const copy = button("row-copy", confirmed ? "Show stop " + (index + 1) + " on map" : "Confirm stop " + (index + 1),
            () => confirmed ? selectStop(keyOf(stop), false) : openAddressEditor("stop", index),
            node("strong", null, confirmed ? titleOf(stop) : stop.location.address),
            ...(details ? [node("small", confirmed ? "" : "needs-confirmation", details)] : []));
        copy.disabled = state.busy;
        copy.dataset.stopRow = keyOf(stop);
        const edit = rowAction("edit", "Edit stop " + (index + 1), () => openAddressEditor("stop", index));
        const remove = rowAction("remove", "Remove stop " + (index + 1), () => removeStop(index), true);
        stopList.append(node("li", "editor-row" + (selected ? " is-selected" : ""),
            node("span", "row-number", String(index + 1)), copy, node("div", "row-actions", edit, remove)));
    });
    $("stop-list").replaceChildren(stops.length ? stopList
        : node("p", "empty-text empty-rows", "Add the places your drivers will visit."));

    const driverList = node("ul", "editor-list");
    drivers.forEach((driver, index) => {
        const edit = rowAction("edit", "Rename " + driver.name, () => openDriverEditor(index));
        const remove = rowAction("remove", "Remove " + driver.name, () => removeDriver(index), true);
        driverList.append(node("li", "editor-row", driverBadge(driver.name, colorOf(index)),
            node("div", "row-copy", node("strong", null, driver.name)),
            node("div", "row-actions", edit, remove)));
    });
    $("driver-list").replaceChildren(drivers.length ? driverList
        : node("p", "empty-text empty-rows", "Add the drivers available for this run."));
}

function driverBadge(name, color) {
    const initials = name.trim().split(/\s+/).slice(0, 2).map(word => [...word][0].toLocaleUpperCase()).join("");
    return coloredBadge(initials, color);
}

function coloredBadge(label, color) {
    const badge = node("span", "driver-token", String(label));
    badge.style.setProperty("--route-color", color);
    badge.setAttribute("aria-hidden", "true");
    return badge;
}

function routesWithDrivers() {
    const drivers = new Map(state.plan.drivers.map((driver, index) => [driver.id, {driver, color: colorOf(index)}]));
    return (state.plan.optimization?.proposed.routes || []).map(route => ({
        ...route, ...(drivers.get(route.driverId) || {driver: {name: "Driver"}, color: NEUTRAL_PIN})
    }));
}

function renderMap() {
    const {plan, selectedDriver, selectedStop} = state;
    const depot = isConfirmed(plan.depot) ? plan.depot : null;
    const assignments = new Map();
    const routes = routesWithDrivers();
    const routeShapes = new Map(state.geometry.map(route => [route.driverId, route.coordinates]));
    for (const route of routes) {
        route.stopIds.forEach((id, index) => assignments.set(id, {
            driverId: route.driverId, driverName: route.driver.name, number: index + 1, color: route.color
        }));
    }
    const stops = plan.stops.flatMap((stop, index) => isConfirmed(stop.location) ? [{
        id: keyOf(stop), title: titleOf(stop), location: stop.location, number: index + 1, color: NEUTRAL_PIN,
        ...assignments.get(stop.id)
    }] : []);
    routeMap.render({
        depot,
        stops,
        routes: routes.flatMap(route => routeShapes.has(route.driverId)
            ? [{...route, coordinates: routeShapes.get(route.driverId)}] : []),
        selectedDriver,
        selectedStop
    });
    $("map-empty").hidden = Boolean(depot || stops.length || !routeMap.ready);
    $("map-subtitle").textContent = state.geometry.length ? "Select a driver or stop to inspect its route."
        : depot || stops.length ? "Confirmed locations · " + stops.length + (stops.length === 1 ? " stop" : " stops")
        : "Confirmed locations will appear here.";
    const legend = $("map-legend");
    legend.hidden = !routes.length || !routeMap.ready;
    if (!legend.hidden) {
        const all = button("legend-button", null, () => selectDriver(null, true, "legend"), "All drivers");
        all.dataset.legendDriver = "";
        all.setAttribute("aria-pressed", String(selectedDriver === null));
        legend.replaceChildren(all, ...routes.map(route => {
            const dot = node("span", "legend-dot");
            dot.setAttribute("aria-hidden", "true");
            dot.style.setProperty("--route-color", route.color);
            const item = button("legend-button", null, () => selectDriver(route.driverId, true, "legend"), dot, route.driver.name);
            item.dataset.legendDriver = route.driverId;
            item.setAttribute("aria-pressed", String(selectedDriver === route.driverId));
            return item;
        }));
    }
    const proposed = plan.optimization?.proposed;
    $("fleet-distance").textContent = proposed ? formatDistance(proposed.totalDistanceMeters) : "—";
    $("fleet-drive").textContent = proposed ? formatTime(proposed.totalDriveMillis) : "—";
    $("fleet-finish").textContent = proposed ? formatTime(proposed.makespanMillis) : "—";
}

function renderResults() {
    const panel = $("results-panel");
    const estimate = state.plan.optimization;
    if (!estimate) {
        panel.replaceChildren(node("div", "results-empty", node("h3", null, state.stale ? "Route result is outdated" : "No routes calculated"),
            node("p", "empty-text", state.stale
                ? "Routing inputs changed. Optimize this plan again for an updated result."
                : "Confirm your depot and deliveries, add drivers, then optimize to compare routes.")));
        return;
    }
    const heading = node("div", "results-intro", node("h3", null, "Proposed routes"),
        node("p", null, "Estimate saved " + formatDate(estimate.calculatedAt) + " · " + estimate.matrixSource),
        node("p", null, estimate.usesBaseline
            ? "The baseline was kept because it scored better on finish time or driving time."
            : "A planning estimate based on the supplied road costs. Actual travel times may vary."));
    const children = [heading, comparison(estimate)];
    if (state.geometryProblem) {
        const detail = node("div", "geometry-notice notice", node("span", null, state.geometryProblem));
        if (state.geo?.configured && state.plan.id) {
            detail.append(button("text-button", null, () => loadGeometry(), "Retry route lines"));
        }
        children.push(detail);
    }
    const routes = routesWithDrivers();
    const cards = node("div", "route-result-list", ...routes.map(routeCard));
    children.push(cards);
    panel.replaceChildren(...children);
}

function comparison(estimate) {
    const table = node("table", "comparison-table");
    table.setAttribute("aria-label", "Baseline versus proposed fleet estimates");
    const headers = ["Estimate", "Baseline", "Proposed", "Change"].map(label => {
        const cell = node("th", null, label);
        cell.scope = "col";
        return cell;
    });
    const rows = [
        ["Distance", "totalDistanceMeters", formatDistance],
        ["Drive time", "totalDriveMillis", value => formatTime(value, true)],
        ["Latest finish", "makespanMillis", value => formatTime(value, true)]
    ].map(([label, property, format]) => {
        const base = estimate.baseline[property], proposed = estimate.proposed[property];
        const change = proposed - base;
        const sign = change === 0 ? "" : change < 0 ? "−" : "+";
        const kind = change < 0 ? "improvement" : change > 0 ? "regression" : "";
        const relative = base !== 0 ? Math.abs((change / base) * 100) : 0;
        const percentage = base !== 0 ? sign + (relative > 0 && relative < 0.1 ? "<0.1" : number(relative, 1)) + "%"
            : change === 0 ? "0%" : "No baseline %";
        const absolute = property !== "totalDistanceMeters" && change !== 0 && Math.abs(change) < 1000
            ? "<1s" : format(Math.abs(change));
        const name = node("th", null, label);
        name.scope = "row";
        return node("tr", null, name, node("td", null, format(base)), node("td", null, format(proposed)),
            node("td", kind, node("strong", null, sign + absolute), node("small", null, percentage)));
    });
    table.append(node("thead", null, node("tr", null, ...headers)), node("tbody", null, ...rows));
    return table;
}

function routeCard(route) {
    const selected = route.driverId === state.selectedDriver;
    const count = route.stopIds.length;
    const select = button("route-card-header", null, () => selectDriver(selected ? null : route.driverId, true, "card"),
        driverBadge(route.driver.name, route.color),
        node("span", "row-copy", node("strong", null, route.driver.name),
            node("small", null, count + (count === 1 ? " stop" : " stops") + " · " + formatTime(route.finishMillis) + " finish")),
        icon("chevron"));
    select.dataset.routeDriver = route.driverId;
    select.setAttribute("aria-expanded", String(selected));
    select.setAttribute("aria-controls", "route-" + route.driverId);
    const facts = [
        ["Distance", formatDistance(route.distanceMeters)], ["Driving", formatTime(route.driveMillis)],
        ["Service", formatTime(route.serviceMillis)], ["Finish", formatTime(route.finishMillis)]
    ];
    const detail = node("div", "route-details",
        node("dl", "route-facts", ...facts.map(([label, value]) => node("div", null, node("dt", null, label), node("dd", null, value)))));
    detail.id = "route-" + route.driverId;
    detail.hidden = !selected;
    if (!count) {
        detail.append(node("p", "empty-text", "No deliveries assigned."));
    } else {
        detail.append(node("div", "ordered-endpoint", icon("depot"), "Start at depot"));
        const order = node("ol", "ordered-stops");
        route.stopIds.forEach((stopId, index) => {
            const stop = state.plan.stops.find(item => item.id === stopId);
            if (!stop) return;
            const copy = node("span", "row-copy", node("strong", null, titleOf(stop)),
                ...(stop.label ? [node("small", null, stop.location.address)] : []));
            const item = button("ordered-stop" + (state.selectedStop === stopId ? " is-selected" : ""), null,
                () => selectStop(stopId, false), coloredBadge(index + 1, route.color), copy);
            item.dataset.stopRow = stopId;
            order.append(node("li", null, item));
        });
        detail.append(order, node("div", "ordered-endpoint", icon("depot"), "Return to depot"));
    }
    return node("section", "route-card" + (selected ? " is-selected" : ""), select, detail);
}

function selectDriver(id, fit, origin = "") {
    if (id && !routesWithDrivers().some(route => route.driverId === id)) return;
    const previous = state.selectedDriver;
    state.selectedDriver = id;
    state.selectedStop = null;
    showView("results");
    renderResults();
    renderMap();
    if (fit) routeMap.fit(id);
    if (origin === "legend") {
        focusByData("legendDriver", id || "");
    } else if (origin === "card") {
        focusByData("routeDriver", id || previous);
    }
}

function selectStop(stopId, fromMap) {
    state.selectedStop = stopId;
    const route = routesWithDrivers().find(item => item.stopIds.includes(stopId));
    if (route) {
        state.selectedDriver = route.driverId;
        showView("results");
    }
    renderEditor();
    renderResults();
    renderMap();
    routeMap.focusStop(stopId, fromMap);
    const panel = $(state.view === "results" ? "results-panel" : "edit-panel");
    const row = [...panel.querySelectorAll("[data-stop-row]")].find(element => element.dataset.stopRow === stopId);
    row?.scrollIntoView({block: "nearest"});
    if (!fromMap) row?.focus({preventScroll: true});
}

function focusByData(key, value) {
    const name = key.replace(/[A-Z]/g, letter => "-" + letter.toLowerCase());
    [...document.querySelectorAll("[data-" + name + "]")].find(element => element.dataset[key] === value)?.focus();
}

const formatDate = instant => {
    const date = new Date(instant);
    return Number.isNaN(date.getTime()) ? "previously" : new Intl.DateTimeFormat(undefined, {
        dateStyle: "medium", timeStyle: "short"
    }).format(date);
};

const number = (value, digits) => new Intl.NumberFormat(undefined, {maximumFractionDigits: digits}).format(value);

function formatDistance(meters) {
    const miles = meters / METERS_PER_MILE;
    return (miles > 0 && miles < 0.01 ? "<" + number(0.01, 2) : number(miles, 2)) + " mi";
}

function formatTime(milliseconds, compact = false) {
    const seconds = Math.round(milliseconds / 1000);
    const hours = Math.floor(seconds / 3600), minutes = Math.floor((seconds % 3600) / 60);
    if (compact) {
        if (hours) return hours + "h " + minutes + "m";
        if (minutes) return minutes + "m" + (seconds % 60 ? " " + seconds % 60 + "s" : "");
        return seconds + "s";
    }
    if (hours) return hours + " h " + minutes + " min";
    if (minutes) return minutes + " min" + (seconds % 60 ? " " + seconds % 60 + " s" : "");
    return seconds + " s";
}

function removeStop(index) {
    if (state.busy || !window.confirm("Remove this stop from the plan?")) return;
    const [stop] = state.plan.stops.splice(index, 1);
    if (state.selectedStop === keyOf(stop)) state.selectedStop = null;
    markDirty(true);
    render();
    $("add-stop").focus();
}

function removeDriver(index) {
    if (state.busy || !window.confirm("Remove " + state.plan.drivers[index].name + " from the plan?")) return;
    state.plan.drivers.splice(index, 1);
    markDirty(true);
    render();
    $("add-driver").focus();
}

let driverEditIndex = null;

function openDriverEditor(index = null) {
    const driver = state.plan.drivers[index];
    driverEditIndex = index;
    $("driver-dialog-title").textContent = driver ? "Rename driver" : "Add driver";
    $("submit-driver").textContent = driver ? "Save name" : "Add driver";
    $("driver-name").value = driver?.name || "";
    $("driver-name").setCustomValidity("");
    $("driver-dialog").showModal();
    $("driver-name").focus();
}

$("driver-name").addEventListener("input", () => $("driver-name").setCustomValidity(""));
$("driver-form").addEventListener("submit", event => {
    event.preventDefault();
    const name = $("driver-name").value.trim();
    if (!name) {
        $("driver-name").setCustomValidity("Enter a driver name.");
        $("driver-name").reportValidity();
        return;
    }
    const driver = state.plan.drivers[driverEditIndex];
    if (driver) {
        if (driver.name !== name) {
            driver.name = name;
            markDirty(false);
        }
    } else if (state.plan.drivers.length < MAX_DRIVERS) {
        state.plan.drivers.push({draftKey: draftKey(), name});
        markDirty(true);
    }
    $("driver-dialog").close();
    render();
    $("add-driver").focus();
});

let addressEdit = null;
let lookupToken = 0;
let confirmingAddress = false;

function openAddressEditor(type, index = null) {
    const stop = state.plan.stops[index];
    const current = type === "depot" ? state.plan.depot : stop?.location;
    const depot = type === "stop" && isConfirmed(state.plan.depot) ? state.plan.depot : null;
    lookupToken++;
    addressEdit = {type, index, current, depot};
    $("address-dialog-title").textContent = type === "depot" ? "Find depot"
        : stop ? "Edit delivery stop" : "Add delivery stop";
    const query = $("address-query");
    query.value = current?.address || "";
    query.setAttribute("aria-describedby", depot ? "address-search-help" : "address-search-help search-preference");
    $("search-preference").hidden = Boolean(depot);
    $("search-scope").hidden = !depot;
    $("search-radius").disabled = confirmingAddress;
    $("stop-label-field").hidden = type === "depot";
    $("stop-label").value = stop?.label || "";
    $("save-stop-label").hidden = type === "depot" || !isConfirmed(current);
    $("save-stop-label").disabled = confirmingAddress;
    $("search-address").disabled = confirmingAddress;
    clearAddressMatches();
    addressMessage(state.geo?.configured ? "" : "Location search requires a configured routing service.");
    $("address-dialog").showModal();
    query.focus();
}

function addressMessage(message, kind = "") {
    $("address-message").dataset.kind = kind;
    $("address-message").textContent = message;
}

function clearAddressMatches() {
    addressEdit.selection = null;
    $("address-candidates").replaceChildren();
    $("confirm-address").disabled = true;
    $("search-without-radius").hidden = true;
}

function invalidateAddressSearch() {
    if (!addressEdit) return;
    lookupToken++;
    clearAddressMatches();
    $("search-address").disabled = confirmingAddress;
    $("save-stop-label").disabled = $("address-query").value.trim() !== addressEdit.current?.address;
    addressMessage(state.geo?.configured ? "" : "Location search requires a configured routing service.");
}

$("address-query").addEventListener("input", invalidateAddressSearch);
$("search-radius").addEventListener("change", invalidateAddressSearch);
$("address-search").addEventListener("submit", event => {
    event.preventDefault();
    searchForLocations(true);
});
$("search-without-radius").addEventListener("click", () => searchForLocations(false));

async function searchForLocations(useRadius) {
    const query = $("address-query").value.trim();
    if (!addressEdit || confirmingAddress) return;
    if (!query) {
        addressMessage("Enter a place name or street address.", "error");
        return;
    }
    const parameters = new URLSearchParams({q: query});
    const depot = addressEdit.depot;
    const radius = depot && useRadius ? $("search-radius").value : null;
    if (depot) {
        parameters.set("latitude", depot.latitude);
        parameters.set("longitude", depot.longitude);
        if (radius) parameters.set("radiusMiles", radius);
    }
    const token = ++lookupToken;
    clearAddressMatches();
    $("search-address").disabled = true;
    addressMessage("Searching for matches…");
    try {
        const candidates = await request("/geography/addresses?" + parameters);
        if (token !== lookupToken || !$("address-dialog").open) return;
        $("search-without-radius").hidden = !radius;
        if (!candidates.length) {
            addressMessage(radius
                ? `No reliable matches within ${radius} miles of the depot. Try a wider radius or search without radius.`
                : "No reliable matches found. Check the street number or add a campus, city, or postal code.");
            return;
        }
        const review = candidates.length > 1 ? "Compare the addresses or branches before choosing a match." : "";
        const scope = depot && !radius ? "Matches may be outside the selected radius." : "";
        addressMessage([review, scope].filter(Boolean).join(" "));
        const list = node("fieldset", "candidate-list", node("legend", null, "Choose a match"), ...candidates.map(locationCandidate));
        $("address-candidates").replaceChildren(list);
        list.querySelector("input")?.focus();
    } catch (error) {
        if (token === lookupToken) addressMessage(error.message, "error");
    } finally {
        if (token === lookupToken) $("search-address").disabled = false;
    }
}

function locationCandidate(candidate) {
    const title = candidate.name || candidate.location.address;
    const details = candidate.details || candidate.location.address;
    const copy = node("span", "candidate-copy", node("strong", null, title));
    if (details !== title) {
        copy.append(node("span", "candidate-details", details));
    } else if (candidate.name) {
        copy.append(node("span", "candidate-details", "Address details unavailable"));
    }
    if (candidate.kind === "place") {
        copy.append(node("span", "candidate-type", "Place"));
    }
    if (candidate.kind === "address" || candidate.quality) {
        const quality = candidate.quality;
        const description = quality === "exact" ? "Exact address match"
            : quality === "approximate" ? "Approximate address · verify the location"
            : "Unverified address · check the details";
        const kind = node("span", "candidate-type", description);
        kind.dataset.quality = quality || "unverified";
        copy.append(kind);
    }
    if (Number.isFinite(candidate.straightLineDistanceMeters)) {
        copy.append(node("span", "candidate-proximity",
            formatDistance(candidate.straightLineDistanceMeters) + " straight-line from depot"));
    }
    const radio = node("input");
    radio.type = "radio";
    radio.name = "address-candidate";
    radio.value = candidate.candidateId;
    radio.addEventListener("change", () => {
        addressEdit.selection = candidate.candidateId;
        $("confirm-address").disabled = false;
    });
    return node("label", "candidate", radio, copy);
}

$("confirm-address").addEventListener("click", async () => {
    if (confirmingAddress || !addressEdit?.selection) return;
    confirmingAddress = true;
    const edit = addressEdit;
    const matches = $("address-candidates").querySelector("fieldset");
    matches.disabled = true;
    $("confirm-address").disabled = true;
    $("address-query").disabled = true;
    $("search-radius").disabled = true;
    $("search-address").disabled = true;
    $("search-without-radius").disabled = true;
    $("save-stop-label").disabled = true;
    addressMessage("Confirming location…");
    try {
        const result = await request("/geography/confirm", {method: "POST", payload: {candidateId: edit.selection}});
        if (addressEdit === edit && $("address-dialog").open) acceptLocation(edit, result);
    } catch (error) {
        if (addressEdit === edit && $("address-dialog").open) {
            addressMessage(error.status === 410 ? "This match expired. Search again and choose the correct location." : error.message, "error");
            if (error.status === 410) {
                clearAddressMatches();
            }
            $("confirm-address").disabled = !edit.selection;
        }
    } finally {
        confirmingAddress = false;
        matches.disabled = false;
        $("address-query").disabled = false;
        $("search-radius").disabled = false;
        $("search-address").disabled = false;
        $("search-without-radius").disabled = false;
        $("save-stop-label").disabled = $("address-query").value.trim() !== addressEdit?.current?.address;
    }
});

function sameLocation(a, b) {
    return a && b && ["address", "latitude", "longitude", "provider", "providerLocationId"].every(field => a[field] === b[field]);
}

function acceptLocation(edit, location) {
    const locationChanged = !sameLocation(edit.current, location);
    if (edit.type === "depot") {
        if (locationChanged) {
            state.plan.depot = location;
            markDirty(true);
        }
    } else {
        const label = $("stop-label").value.trim() || null;
        if (edit.index === null) {
            if (state.plan.stops.length >= MAX_STOPS) return;
            state.plan.stops.push({draftKey: draftKey(), location, label});
            markDirty(true);
        } else {
            const stop = state.plan.stops[edit.index];
            if (locationChanged || stop.label !== label) {
                stop.location = location;
                stop.label = label;
                markDirty(locationChanged);
            }
        }
    }
    $("address-dialog").close();
    render();
    const target = edit.type === "depot" ? "edit-depot" : "add-stop";
    $(target)?.focus();
    if (locationChanged) {
        if (edit.type === "depot") routeMap.centerOnDepot(location);
        else routeMap.fit();
    }
}

$("save-stop-label").addEventListener("click", () => {
    if (isConfirmed(addressEdit?.current)) acceptLocation(addressEdit, addressEdit.current);
});

$("address-dialog").addEventListener("close", () => {
    if ($("address-dialog").open) return;
    lookupToken++;
    addressEdit = null;
    $("address-query").disabled = false;
});

for (const element of document.querySelectorAll("[data-close]")) {
    element.addEventListener("click", () => $(element.dataset.close).close());
}

function planPayload() {
    return {
        name: state.plan.name.trim(),
        depot: state.plan.depot,
        drivers: state.plan.drivers.map(({id, name}) => ({id, name})),
        stops: state.plan.stops.map(({id, location, label}) => ({id, location, label}))
    };
}

function setPlan(plan, geometry = [], {keepView = false} = {}) {
    const keepDriver = keepView && state.plan.id === plan.id && plan.optimization;
    state.plan = plan;
    state.dirty = false;
    state.stale = false;
    state.geometry = geometry;
    state.geometryProblem = "";
    state.selectedDriver = keepDriver ? state.selectedDriver : null;
    state.selectedStop = null;
    if (!keepView) state.view = plan.optimization ? "results" : "setup";
    render();
}

function sameEstimate(a, b) {
    return a.id === b.id && a.routingRevision === b.routingRevision
        && a.optimization?.calculatedAt === b.optimization?.calculatedAt;
}

async function savePlan() {
    if (missingInputs()) throw new Error(missingInputs());
    const old = state.plan;
    const plan = await request(old.id ? planPath(old.id) : "/plans", {
        method: old.id ? "PUT" : "POST",
        payload: planPayload()
    });
    const wasStale = state.stale;
    setPlan(plan, sameEstimate(old, plan) ? state.geometry : [], {keepView: true});
    state.stale = wasStale && !plan.optimization;
    return plan;
}

async function exclusive(operation, action) {
    if (state.busy) return;
    state.busy = true;
    state.operation = operation;
    renderActions();
    renderEditor();
    try {
        await action();
    } catch (error) {
        notify(error.message, "error");
    } finally {
        state.busy = false;
        state.operation = "";
        render();
    }
}

$("save-plan").addEventListener("click", () => exclusive("saving", async () => {
    await savePlan();
    notify("Plan saved on this computer.", "success");
}));

$("optimize-plan").addEventListener("click", () => exclusive("optimizing", async () => {
    const neededSave = !state.plan.id || state.dirty;
    if (neededSave) await savePlan();
    try {
        const result = await request(planPath(state.plan.id) + "/provider-optimization", {
            method: "POST",
            payload: {routingRevision: state.plan.routingRevision}
        });
        setPlan(result.plan, result.geometry);
        routeMap.fit();
        notify("Routes calculated and saved.", "success");
    } catch (error) {
        if (error.status === 409) {
            state.stale = true;
            state.plan.optimization = null;
            state.geometry = [];
            state.geometryProblem = "";
        }
        if (neededSave) {
            throw new Error("Plan saved. " + error.message);
        }
        throw error;
    }
}));

async function loadGeometry() {
    const plan = state.plan;
    if (!plan.id || !plan.optimization || state.stale) return;
    const viewRevision = routeMap.viewRevision;
    state.geometryProblem = "Loading saved route lines…";
    renderResults();
    try {
        const snapshot = encodeURIComponent(plan.optimization.calculatedAt);
        const geometry = await request(planPath(plan.id) + "/geometry?routingRevision=" + plan.routingRevision + "&calculatedAt=" + snapshot);
        if (state.stale || !sameEstimate(plan, state.plan)) return;
        state.geometry = geometry;
        state.geometryProblem = geometry.length ? "" : "Road geometry is unavailable for this estimate.";
        renderMap();
        if (routeMap.viewRevision === viewRevision) routeMap.fit(state.selectedDriver);
    } catch (error) {
        if (state.stale || !sameEstimate(plan, state.plan)) return;
        state.geometryProblem = error.status === 409 ? "The saved routes changed. Reopen this plan to load the current result." : error.message;
    }
    renderResults();
}

function mayDiscard() {
    return !state.dirty || window.confirm("Discard the unsaved changes to this plan?");
}

$("new-plan").addEventListener("click", () => {
    if (!mayDiscard()) return;
    setPlan(emptyPlan());
    routeMap.reset();
    notify();
    $("plan-name").focus();
});

const SAMPLE = {
    name: "Boston civic deliveries",
    depot: "1 City Hall Square, Boston, MA",
    drivers: ["Alex Rivera", "Jordan Lee"],
    stops: [
        ["Boston Public Library", "700 Boylston Street, Boston, MA"],
        ["Boston Common Visitor Center", "139 Tremont Street, Boston, MA"],
        ["Boston Children's Museum", "308 Congress Street, Boston, MA"],
        ["Isabella Stewart Gardner Museum", "25 Evans Way, Boston, MA"]
    ]
};

$("load-sample").addEventListener("click", () => {
    if (!mayDiscard()) return;
    setPlan({
        ...emptyPlan(),
        name: SAMPLE.name,
        depot: {address: SAMPLE.depot},
        drivers: SAMPLE.drivers.map(name => ({draftKey: draftKey(), name})),
        stops: SAMPLE.stops.map(([label, address]) => ({draftKey: draftKey(), label, location: {address}}))
    });
    state.dirty = true;
    render();
    routeMap.reset();
    notify("Sample loaded. Search and confirm the depot and each delivery address before optimizing.");
    $("edit-depot")?.focus();
});

async function loadSavedList() {
    const list = $("saved-list");
    list.replaceChildren(node("p", "empty-text", "Loading saved plans…"));
    try {
        const plans = await request("/plans");
        if (!plans.length) {
            list.replaceChildren(node("p", "empty-text", "No saved plans yet. Save a plan to reopen it here."));
            return;
        }
        const items = node("ul", "saved-plans");
        for (const plan of plans) {
            const open = button("row-copy", null, () => openSavedPlan(plan.id),
                node("strong", null, plan.name), node("small", null, "Updated " + formatDate(plan.updatedAt)));
            open.dataset.openPlan = plan.id;
            const remove = button("icon-button danger", "Delete " + plan.name, () => deleteSavedPlan(plan), icon("remove"));
            items.append(node("li", "editor-row", icon("folder"), open, remove));
        }
        list.replaceChildren(items);
    } catch (error) {
        list.replaceChildren(node("p", "dialog-message", error.message));
    }
}

async function openSavedPlan(id) {
    if (!mayDiscard()) return;
    $("saved-dialog").close();
    await exclusive("loading", async () => {
        const plan = await request(planPath(id));
        setPlan(plan);
        routeMap.fit();
        notify("Opened " + plan.name + ".", "success");
        if (plan.optimization) await loadGeometry();
    });
}

async function deleteSavedPlan(plan) {
    if (!window.confirm("Permanently delete " + plan.name + " and its saved result?")) return;
    if (state.plan.id === plan.id && state.dirty && !mayDiscard()) return;
    try {
        await request(planPath(plan.id), {method: "DELETE"});
        if (state.plan.id === plan.id) {
            setPlan(emptyPlan());
            routeMap.reset();
        }
        await loadSavedList();
        notify("Saved plan deleted.");
    } catch (error) {
        $("saved-list").replaceChildren(node("p", "dialog-message", error.message),
            button("text-button", null, loadSavedList, "Reload saved plans"));
    }
}

$("open-saved").addEventListener("click", () => {
    $("saved-dialog").showModal();
    loadSavedList();
});
$("show-plan").addEventListener("click", () => showView("setup"));
$("show-results").addEventListener("click", () => showView("results"));
document.querySelector("[data-keep-workspace]").addEventListener("click", event => {
    if (!(event.ctrlKey || event.metaKey || event.shiftKey || event.altKey)) event.preventDefault();
});
$("fit-map").addEventListener("click", () => routeMap.fit(state.selectedDriver));
$("add-stop").addEventListener("click", () => openAddressEditor("stop"));
$("add-driver").addEventListener("click", () => openDriverEditor());
$("plan-name").addEventListener("input", event => {
    state.plan.name = event.target.value;
    markDirty(false);
    renderActions();
});
window.addEventListener("beforeunload", event => {
    if (state.dirty) {
        event.preventDefault();
        event.returnValue = true;
    }
});

render();
request("/geography/status").then(geo => {
    state.geo = geo;
    $("connection").dataset.state = geo.configured ? "ready" : "offline";
    $("connection-text").textContent = geo.configured ? "Routing configured" : "Routing setup needed";
    $("connection").title = geo.configured ? geo.provider : "Configure the routing provider in the local backend.";
    routeMap.attribution(geo.attribution);
    render();
}).catch(error => {
    $("connection").dataset.state = "offline";
    $("connection-text").textContent = "Routing status unavailable";
    $("connection").title = error.message;
    renderActions();
});
