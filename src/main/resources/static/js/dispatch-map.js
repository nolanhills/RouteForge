import {incidentNames} from "./dispatch-incidents.js";
import {PlannerMap} from "./planner-map.js";
import {colorOf, icon, node} from "./workspace-ui.js";

export class DispatchMap {
    constructor(element, onUnavailable) {
        this.base = new PlannerMap(element, {
            onDriver: driverId => this.locate(driverId),
            onStop: () => {},
            onUnavailable,
            trackResize: false
        });
        this.markers = new Map();
        if (this.base.ready) {
            this.layers = this.base.leaflet.layerGroup().addTo(this.base.map);
            this.previewLayers = this.base.leaflet.layerGroup().addTo(this.base.map);
            this.base.map.createPane("dispatch-preview").classList.add("dispatch-preview-pane");
            observeMapSize(element, this.base.map);
        }
    }

    get ready() {
        return this.base.ready;
    }

    load(scenario, attribution) {
        if (!this.ready) return;
        this.clearPreview();
        this.layers.clearLayers();
        this.markers.clear();
        this.base.attribution(attribution);
        this.scenario = scenario;
        this.routeKey = null;
        this.routeRevision = null;
        this.colors = new Map();

        if (!scenario) {
            this.base.render({depot: null, stops: [], routes: []});
            this.base.reset();
            return;
        }
        const depot = {...scenario.depot.position, address: scenario.depot.name};
        const routes = [];
        const stops = [];
        for (const [index, assignment] of scenario.assignments.entries()) {
            const color = colorOf(index);
            this.colors.set(assignment.driverId, color);
            for (const [legIndex, leg] of assignment.legs.entries()) {
                routes.push({driverId: assignment.driverId, color, coordinates: leg.coordinates});
                if (leg.destination.id === scenario.depot.id) continue;
                stops.push({
                    id: leg.destination.id, driverId: assignment.driverId, driverName: assignment.name,
                    location: {...leg.destination.position, address: ""}, number: legIndex + 1,
                    color, title: leg.destination.name
                });
            }
            this.addDriver(assignment, depot, color);
        }
        this.base.render({depot, stops, routes});
        this.fit();
    }

    addDriver(assignment, depot, color) {
        const {driverId, name} = assignment;
        const badge = node("span", "map-pin", icon("truck"));
        badge.style.setProperty("--route-color", color);
        const iconOptions = {className: "dispatch-shift-marker", html: badge, iconSize: [32, 32], iconAnchor: [16, 16], popupAnchor: [0, -13]};
        const detail = node("small", null, "Ready");
        const popup = node("div", "map-popup", node("strong", null, name), detail);
        const marker = this.base.leaflet.marker(point(depot), {
            icon: this.base.leaflet.divIcon(iconOptions), title: name, zIndexOffset: 500
        }).bindPopup(popup, {autoPan: false}).addTo(this.layers);
        marker.getElement()?.setAttribute("aria-label", name + " · Simulated driver");
        this.markers.set(driverId, {marker, detail, badge});
    }

    update(drivers, stateLabels, deliveries, routeRevision) {
        if (!this.ready) return;
        if (deliveries && routeRevision !== this.routeRevision) {
            this.routeRevision = routeRevision;
            this.updateRoutes(drivers, deliveries);
        }
        for (const driver of drivers) {
            const entry = this.markers.get(driver.driverId);
            if (!entry) continue;
            entry.marker.setLatLng(point(driver.position));
            entry.marker.setZIndexOffset(driver.state === "FINISHED" ? 350 : 500);
            const status = stateLabels[driver.state];
            entry.badge.dataset.state = driver.state.toLowerCase();
            const detail = incidentNames[driver.activeIncidentType] || driver.destination?.name;
            const label = detail ? status + " · " + detail : status;
            if (entry.detail.textContent !== label) {
                entry.detail.textContent = label;
                entry.marker.getElement()?.setAttribute("aria-label", driver.name + " · " + label);
            }
        }
    }

    updateRoutes(drivers, deliveries) {
        const routes = [];
        const sequence = new Map();
        for (const driver of drivers) {
            const {driverId, completedTravel = [], remainingRoute = [], completedStopIds, remainingStopIds} = driver;
            const color = this.colors.get(driverId);
            for (const coordinates of completedTravel) routes.push({driverId, color, coordinates, completed: true});
            for (const coordinates of remainingRoute) routes.push({driverId, color, coordinates});
            const stops = [...completedStopIds, ...remainingStopIds];
            stops.forEach((id, index) => sequence.set(id, {name: driver.name, number: index + 1}));
        }
        const stops = deliveries.map(({stop, driverId}) => {
            const assigned = sequence.get(stop.id);
            return {
                id: stop.id, driverId, title: stop.name, driverName: assigned?.name, number: assigned?.number,
                location: {...stop.position, address: ""}, color: this.colors.get(driverId) || "#596679",
                label: assigned ? undefined : "?", markerTitle: assigned ? undefined : "Unassigned · " + stop.name
            };
        });
        const key = JSON.stringify({routes, stops});
        if (key === this.routeKey) return;
        this.routeKey = key;
        this.base.render({depot: {...this.scenario.depot.position, address: this.scenario.depot.name}, stops, routes});
    }

    fit() {
        this.base.fit();
    }

    showPreview(drivers) {
        this.clearPreview();
        if (!this.ready) return;
        for (const {driverId, affected, proposedRoute} of drivers) {
            if (!affected) continue;
            for (const coordinates of proposedRoute) {
                if (coordinates.length < 2) continue;
                const positions = coordinates.map(point);
                const style = {pane: "dispatch-preview", dashArray: "10 9", interactive: false};
                this.base.leaflet.polyline(positions, {
                    ...style, color: "#fff", weight: 9
                }).addTo(this.previewLayers);
                this.base.leaflet.polyline(positions, {
                    ...style, color: this.colors.get(driverId), weight: 5, className: "dispatch-proposed-route"
                }).addTo(this.previewLayers);
            }
        }
    }

    clearPreview() {
        this.previewLayers?.clearLayers();
    }

    locate(driverId) {
        const entry = this.markers.get(driverId);
        if (!entry) return;
        this.base.map.panTo(entry.marker.getLatLng());
        entry.marker.openPopup();
    }
}

function point(location) {
    return [location.latitude, location.longitude];
}

function observeMapSize(element, map) {
    let frame;
    const observer = new ResizeObserver(() => {
        frame ??= requestAnimationFrame(() => {
            frame = undefined;
            const {clientWidth, clientHeight} = element;
            const {x, y} = map.getSize();
            if (clientWidth && clientHeight && (clientWidth !== x || clientHeight !== y)) {
                // Leaflet offsets its map pane by the change in pixel center without refitting routes.
                map.invalidateSize({animate: false, pan: true, debounceMoveend: true});
            }
        });
    });
    function pause() {
        observer.disconnect();
        if (frame !== undefined) cancelAnimationFrame(frame);
        frame = undefined;
    }
    function restore(event) {
        if (event.persisted) observer.observe(element);
    }
    function hide(event) {
        if (event.persisted) pause();
        else dispose();
    }
    function dispose() {
        pause();
        window.removeEventListener("pagehide", hide);
        window.removeEventListener("pageshow", restore);
        map.off("unload", dispose);
    }
    observer.observe(element);
    window.addEventListener("pagehide", hide);
    window.addEventListener("pageshow", restore);
    map.on("unload", dispose);
}
