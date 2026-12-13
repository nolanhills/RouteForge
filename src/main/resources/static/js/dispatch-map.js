import {incidentNames} from "./dispatch-incidents.js";
import {PlannerMap} from "./planner-map.js";
import {colorOf, icon, node} from "./workspace-ui.js";

export class DispatchMap {
    constructor(element, onUnavailable) {
        this.base = new PlannerMap(element, {
            onDriver: driverId => this.locate(driverId),
            onStop: () => {},
            onUnavailable
        });
        this.markers = new Map();
        if (this.base.ready) this.layers = this.base.leaflet.layerGroup().addTo(this.base.map);
    }

    get ready() {
        return this.base.ready;
    }

    load(scenario, attribution) {
        if (!this.ready) return;
        this.layers.clearLayers();
        this.markers.clear();
        this.base.attribution(attribution);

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

    update(drivers, stateLabels) {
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

    fit() {
        this.base.fit();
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
